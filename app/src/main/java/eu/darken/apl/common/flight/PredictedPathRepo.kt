package eu.darken.apl.common.flight

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.coroutine.AppScope
import eu.darken.apl.common.debug.logging.Logging.Priority.DEBUG
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.geo.Spherical
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.aircraft.Callsign
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.api.PredictedPathResponse
import eu.darken.apl.server.api.RouteLookupRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Asks the server for an aircraft's predicted path. Answers are kept for [ANSWER_TTL_MS], errors are not.
 * Hold deadlines only ever grow: a later, shorter retry hint never shortens a hold.
 */
@Singleton
class PredictedPathRepo @Inject constructor(
    private val endpoint: ServerEndpoint,
    private val sessionManager: SessionManager,
    private val accessRepo: AccessRepo,
    private val clock: MonotonicClock,
    @param:AppScope private val appScope: CoroutineScope,
) {

    private data class Key(val hex: String, val callsign: String) {
        fun label() = "predictedPath(hex=$hex, callsign=$callsign)"
    }

    /** One request shared by the [fetch] calls of a key. [waiters] counts the calls still waiting, under [inFlight]. */
    private class Flight {
        var waiters = 0
        lateinit var deferred: Deferred<PredictedPathResult>
    }

    private val inFlight = mutableMapOf<Key, Flight>()

    private val lock = Any()
    private var appHoldUntil: Long? = null
    private val keyHolds = mutableMapOf<Key, Long>()
    private val rejected = mutableSetOf<Key>()

    /** Insertion ordered, the first entry is the oldest. Holds only [PredictedPathResult.Found] and answered None. */
    private val answers = LinkedHashMap<Key, Answer>()

    private data class Answer(val result: PredictedPathResult, val fetchedAtElapsed: Long)

    suspend fun fetch(hex: AircraftHex, callsign: Callsign?): PredictedPathResult {
        val normalizedHex = hex.lowercase()
        val normalizedCallsign = callsign?.trim()?.uppercase()
        if (normalizedCallsign == null
            || !HEX_PATTERN.matches(normalizedHex)
            || !CALLSIGN_PATTERN.matches(normalizedCallsign)
        ) {
            log(TAG, DEBUG) { "fetch(hex=$hex, callsign=$callsign) -> skipped, not a valid hex and callsign" }
            return PredictedPathResult.None(null)
        }
        if (!AIRLINE_CALLSIGN_PATTERN.matches(normalizedCallsign)) {
            log(TAG, DEBUG) { "fetch(hex=$hex, callsign=$callsign) -> skipped, not an airline callsign" }
            return PredictedPathResult.None(null)
        }
        val key = Key(normalizedHex, normalizedCallsign)
        return try {
            // Shared in the app scope, so one caller leaving does not cancel the request for the others
            val flight = synchronized(inFlight) {
                val flight = inFlight[key] ?: Flight().also { f ->
                    f.deferred = appScope.async(start = CoroutineStart.LAZY) { resolve(key, f) }
                    inFlight[key] = f
                    f.deferred.invokeOnCompletion {
                        synchronized(inFlight) { if (inFlight[key] === f) inFlight.remove(key) }
                    }
                }
                flight.waiters++
                flight
            }
            try {
                flight.deferred.start()
                flight.deferred.await()
            } finally {
                synchronized(inFlight) { flight.waiters-- }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "${key.label()} -> error: ${e.asLog()}" }
            PredictedPathResult.Unavailable(clock.elapsed() + ERROR_RETRY_MS)
        }
    }

    private suspend fun resolve(key: Key, flight: Flight): PredictedPathResult = try {
        request(key, flight)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ServerApiException) {
        log(TAG, WARN) { "${key.label()} -> error ${e.code} (HTTP ${e.status})" }
        PredictedPathResult.Unavailable(clock.elapsed() + ERROR_RETRY_MS)
    } catch (e: Exception) {
        log(TAG, WARN) { "${key.label()} -> error ${e.javaClass.simpleName}: ${e.asLog()}" }
        PredictedPathResult.Unavailable(clock.elapsed() + ERROR_RETRY_MS)
    }

    private suspend fun request(key: Key, flight: Flight): PredictedPathResult {
        if (isRejected(key)) {
            log(TAG, DEBUG) { "${key.label()} -> skipped, the server rejected it before" }
            return PredictedPathResult.None(null)
        }
        rememberedAnswer(key)?.let {
            log(TAG, DEBUG) { "${key.label()} -> answered recently" }
            return it
        }

        accessRepo.awaitLoaded()
        val access = accessRepo.state.value
        if (access == null || !access.offersPredictedPath) {
            log(TAG, DEBUG) { "${key.label()} -> skipped, not offered by the access policy" }
            return PredictedPathResult.None(null)
        }

        activeHold(key)?.let { until ->
            log(TAG) { "${key.label()} -> held until $until" }
            return PredictedPathResult.Unavailable(until)
        }

        val attempt = sessionManager.authed<Attempt> { token ->
            // Acquiring the session can take a while, another request may have set a hold meanwhile
            val until = activeHold(key)
            if (until != null) return@authed Attempt.Held(until)
            // Also before a retry with a refreshed token
            if (!mayDispatch(key, flight)) return@authed Attempt.Skipped
            try {
                Attempt.Answered(endpoint.predictedPath(token, RouteLookupRequest(key.hex, key.callsign)))
            } catch (e: ServerApiException) {
                // Left to authed, which refreshes the token or ends the session
                if (e.code in SESSION_CODES) throw e
                Attempt.Rejected(e)
            }
        }

        return when (attempt) {
            is Attempt.Held -> {
                log(TAG) { "${key.label()} -> held until ${attempt.until}" }
                PredictedPathResult.Unavailable(attempt.until)
            }

            Attempt.Skipped -> {
                log(TAG, DEBUG) { "${key.label()} -> skipped, no longer wanted or offered" }
                PredictedPathResult.None(null)
            }

            is Attempt.Rejected -> onRejected(key, attempt.error)
            is Attempt.Answered -> onAnswer(key, attempt.response)
        }
    }

    /**
     * Whether a caller still waits for [flight] and the access policy still offers the operation. If not, [flight] is
     * dropped in the same step, so a caller attaching later starts a request of its own.
     */
    private fun mayDispatch(key: Key, flight: Flight): Boolean = synchronized(inFlight) {
        if (flight.waiters > 0 && accessRepo.state.value?.offersPredictedPath == true) return@synchronized true
        if (inFlight[key] === flight) inFlight.remove(key)
        false
    }

    private fun onRejected(key: Key, e: ServerApiException): PredictedPathResult {
        log(TAG, INFO) { "${key.label()} -> error ${e.code} (HTTP ${e.status}, retryAfter=${e.retryAfterSeconds})" }
        return when {
            e.status == 429 || e.code in APP_HOLD_CODES -> PredictedPathResult.Unavailable(holdApp(e.retryAfterSeconds))

            e.code == ServerCodes.TIER_RESTRICTED -> {
                appScope.launch {
                    try {
                        accessRepo.refreshThrottled("predicted-path-restricted")
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (re: Exception) {
                        log(TAG, WARN) { "Access refresh failed: ${re.asLog()}" }
                    }
                }
                // Asked again once an answer would be renewed, the refresh may leave the offer as it is
                PredictedPathResult.None(clock.elapsed())
            }

            e.code == ServerCodes.INVALID_REQUEST -> {
                synchronized(lock) { rejected.add(key) }
                PredictedPathResult.None(null)
            }

            e.status == 503 -> PredictedPathResult.Unavailable(holdKey(key, e.retryAfterSeconds))
            else -> PredictedPathResult.Unavailable(clock.elapsed() + ERROR_RETRY_MS)
        }
    }

    private fun onAnswer(key: Key, response: PredictedPathResponse): PredictedPathResult {
        val now = clock.elapsed()
        val dto = response.path
        val path = if (response.status == PredictedPathResponse.STATUS_FOUND && dto != null) {
            val segments = dto.segments
                .map { segment -> dedupe(segment.mapNotNull { it.toPathPoint() }) }
                // The first segment may be just the point where the aircraft's line joins
                .filterIndexed { index, segment -> segment.size >= if (index == 0) 1 else 2 }
            if (segments.sumOf { it.size } >= 2) {
                PredictedPath(
                    segments = thin(segments),
                    flownAt = Instant.ofEpochMilli(dto.flownAt),
                    destinationIcao = dto.destination.trim().uppercase(),
                )
            } else {
                null
            }
        } else {
            null
        }
        val result = if (path != null) {
            log(TAG) {
                val points = path.segments.sumOf { it.size }
                "${key.label()} -> found $points points in ${path.segments.size} segments to ${path.destinationIcao}"
            }
            PredictedPathResult.Found(path, now)
        } else {
            log(TAG) { "${key.label()} -> none (status=${response.status}, segments=${dto?.segments?.size})" }
            PredictedPathResult.None(now)
        }
        remember(key, result, now)
        return result
    }

    private fun List<Double>.toPathPoint(): PathPoint? {
        if (size != 2) return null
        val (lat, lon) = this
        return if (Spherical.isValid(lat, lon)) PathPoint(lat, lon) else null
    }

    private fun dedupe(points: List<PathPoint>): List<PathPoint> =
        points.filterIndexed { index, point -> index == 0 || point != points[index - 1] }

    /**
     * Caps the total at [MAX_POINTS]. Beyond [MAX_SEGMENTS] segments the shortest after the first are dropped, as each
     * keeps at least its ends. The points beyond those ends are shared out in proportion to what each segment has
     * beyond them.
     */
    private fun thin(segments: List<List<PathPoint>>): List<List<PathPoint>> {
        val kept = if (segments.size > MAX_SEGMENTS) {
            val longest = (1 until segments.size)
                .sortedByDescending { segments[it].size }
                .take(MAX_SEGMENTS - 1)
                .toSet()
            segments.filterIndexed { index, _ -> index == 0 || index in longest }
        } else {
            segments
        }
        val total = kept.sumOf { it.size }
        if (total <= MAX_POINTS) return kept

        val ends = kept.map { minOf(it.size, 2) }
        val spare = kept.map { maxOf(0, it.size - 2).toLong() }
        val spareTotal = spare.sum()
        val budget = MAX_POINTS - ends.sum().toLong()
        val extra = spare.map { it * budget / spareTotal }.toMutableList()
        // Largest remainders first, until the whole budget is handed out
        val remaining = (budget - extra.sum()).toInt()
        kept.indices
            .sortedByDescending { spare[it] * budget % spareTotal }
            .take(remaining)
            .forEach { extra[it]++ }

        return kept.mapIndexed { index, segment -> thin(segment, ends[index] + extra[index].toInt()) }
    }

    /** Keeps the first, the last and evenly spaced points between them. */
    private fun thin(points: List<PathPoint>, count: Int): List<PathPoint> {
        if (points.size <= count) return points
        val last = points.size - 1L
        return List(count) { i -> points[(i * last / (count - 1)).toInt()] }
    }

    private fun isRejected(key: Key): Boolean = synchronized(lock) { key in rejected }

    private fun rememberedAnswer(key: Key): PredictedPathResult? = synchronized(lock) {
        val now = clock.elapsed()
        answers.entries.removeAll { now - it.value.fetchedAtElapsed >= ANSWER_TTL_MS }
        answers[key]?.result
    }

    private fun remember(key: Key, result: PredictedPathResult, fetchedAtElapsed: Long) = synchronized(lock) {
        answers.remove(key)
        answers[key] = Answer(result, fetchedAtElapsed)
        while (answers.size > MAX_ANSWERS) answers.remove(answers.keys.first())
    }

    /** The deadline of the app-wide hold or this key's hold, whichever ends later, while one is active. */
    private fun activeHold(key: Key): Long? = synchronized(lock) {
        val now = clock.elapsed()
        keyHolds.entries.removeAll { it.value <= now }
        listOfNotNull(appHoldUntil, keyHolds[key]).filter { it > now }.maxOrNull()
    }

    private fun holdApp(retryAfterSeconds: Long?): Long = synchronized(lock) {
        val until = deadline(retryAfterSeconds)
        maxOf(appHoldUntil ?: until, until).also { appHoldUntil = it }
    }

    private fun holdKey(key: Key, retryAfterSeconds: Long?): Long = synchronized(lock) {
        val until = deadline(retryAfterSeconds)
        maxOf(keyHolds[key] ?: until, until).also { keyHolds[key] = it }
    }

    private fun deadline(retryAfterSeconds: Long?): Long {
        val seconds = retryAfterSeconds?.takeIf { it >= 1 } ?: FALLBACK_HOLD_SECONDS
        return clock.elapsed() + seconds * 1000
    }

    private sealed interface Attempt {
        data class Answered(val response: PredictedPathResponse) : Attempt
        data class Rejected(val error: ServerApiException) : Attempt
        data class Held(val until: Long) : Attempt
        data object Skipped : Attempt
    }

    companion object {
        private val TAG = logTag("Flight", "PredictedPath", "Repo")
        const val ANSWER_TTL_MS = 5 * 60_000L
        const val MAX_ANSWERS = 32
        const val MAX_POINTS = 256
        const val MAX_SEGMENTS = MAX_POINTS / 2
        const val FALLBACK_HOLD_SECONDS = 60L
        private const val ERROR_RETRY_MS = FALLBACK_HOLD_SECONDS * 1000
        private val HEX_PATTERN = Regex("~?[0-9a-f]{6}")
        private val CALLSIGN_PATTERN = Regex("[A-Z0-9]{1,8}")

        /** Only these can get a path, e.g. DLH920. */
        private val AIRLINE_CALLSIGN_PATTERN = Regex("[A-Z]{3}[0-9][A-Z0-9]{0,4}")

        private val SESSION_CODES = setOf(
            ServerCodes.EXPIRED,
            ServerCodes.INVALID_TOKEN,
            ServerCodes.INSTALLATION_REVOKED,
        )

        /** Installation- or address-wide, every request would get the same answer until the hint passes. */
        private val APP_HOLD_CODES = setOf(
            ServerCodes.INSTALLATION_RATE_EXCEEDED,
            ServerCodes.QUOTA_EXCEEDED,
            ServerCodes.REQUEST_TIMEOUT,
            ServerCodes.UPSTREAM_UNAVAILABLE,
            ServerCodes.DATABASE_UNAVAILABLE,
            ServerCodes.UPSTREAM_ERROR,
        )
    }
}

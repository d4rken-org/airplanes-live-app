package eu.darken.apl.legs.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.coroutine.AppScope
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.main.core.request.AllowanceHeldException
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryLegCountRequest
import eu.darken.apl.server.api.HistoryLegCountResponse
import eu.darken.apl.server.api.HistoryLegsRequest
import eu.darken.apl.server.api.HistoryLegsResponse
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.retryAfter
import eu.darken.apl.server.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** An aircraft's flights of the last 7 days. Only [Ready] says anything about how many there were. */
sealed interface LegsResult {
    /** The server doesn't list the operation, or can't for this aircraft. */
    data object NotOffered : LegsResult

    /** The operation exists, but not for this tier. */
    data object NotEntitled : LegsResult

    data object AllowanceExhausted : LegsResult

    /** The server can't tell yet; unknown, not zero flights. */
    data object NotReady : LegsResult

    /** [retryAtElapsed] is a [MonotonicClock] reading, null when asking again won't help. */
    data class Failed(val retryAtElapsed: Long?) : LegsResult

    /** [legs] is empty when the aircraft didn't fly since [cutoff]. Equal [revision]s mean equal [legs]. */
    data class Ready(
        val serverTime: Long,
        val cutoff: Long,
        val revision: String,
        val legs: List<FlightLeg>,
        val receivedAtElapsed: Long,
    ) : LegsResult
}

sealed interface LegCountResult {
    data object NotOffered : LegCountResult

    /** Unknown, not zero flights. */
    data object NotReady : LegCountResult

    /** [retryAtElapsed] is a [MonotonicClock] reading, null when asking again won't help. */
    data class Failed(val retryAtElapsed: Long?) : LegCountResult

    data class Ready(val endedFlights: Int, val ongoing: Boolean, val cutoff: Long) : LegCountResult
}

/**
 * Asks the server for an aircraft's past flights ([legs], a viewing request) and their count ([count], free).
 * Concurrent calls for one aircraft share a request. A ready answer is reused for [LIST_REUSE_MS]; holds and reuse
 * run on the [MonotonicClock]. The list's rejections are held here and not in the [RequestCoordinator], so they
 * don't slow live map polling.
 */
@Singleton
class FlightLegsRepo @Inject constructor(
    private val endpoint: ServerEndpoint,
    private val sessionManager: SessionManager,
    private val requestCoordinator: RequestCoordinator,
    private val accessRepo: AccessRepo,
    private val serverClock: ServerClock,
    private val clock: MonotonicClock,
    @param:AppScope private val appScope: CoroutineScope,
) {

    /** One request shared by the calls for a hex. [waiters] counts the calls still waiting, under [lock]. */
    private class Flight<T> {
        var waiters = 0
        lateinit var deferred: Deferred<T>
    }

    private val lock = Any()
    private val listFlights = mutableMapOf<String, Flight<LegsResult>>()
    private val countFlights = mutableMapOf<String, Flight<LegCountResult>>()

    /** [refreshedRevision]: [ready] has already been asked again after a mismatch for this revision. */
    private class ListEntry(val ready: LegsResult.Ready, var refreshedRevision: String? = null)

    private class CountEntry(val ready: LegCountResult.Ready, val receivedAtElapsed: Long)

    /** Access ordered, the first entry is the least recently used. */
    private val lists = LinkedHashMap<String, ListEntry>(16, 0.75f, true)
    private val counts = LinkedHashMap<String, CountEntry>(16, 0.75f, true)
    private val readyLists = MutableStateFlow<Map<String, LegsResult.Ready>>(emptyMap())

    /** Lists the server refused for the tier since their last ready answer, whatever the access state says. */
    private val listRefusals = LinkedHashSet<String>()
    private val refusedLists = MutableStateFlow<Set<String>>(emptySet())

    /** [entitlement] is the one whose allowance ran out; another one is not bound by it. */
    private class AllowanceHold(val until: Long, val entitlement: String?)

    private var allowanceHold: AllowanceHold? = null
    private var listRateHoldUntil = 0L
    private var countRateHoldUntil = 0L
    private val listNotReadyUntil = mutableMapOf<String, Long>()

    /** Lists a server error came with a Retry-After for, until then. */
    private val listErrorHoldUntil = mutableMapOf<String, Long>()
    private val countNotReadyUntil = mutableMapOf<String, Long>()
    private val listRejected = LinkedHashSet<String>()
    private val countRejected = LinkedHashSet<String>()

    suspend fun legs(hex: AircraftHex): LegsResult {
        val key = wireId(hex) ?: return LegsResult.NotOffered.also { log(TAG) { "legs($hex) -> not an aircraft id" } }
        accessRepo.awaitLoaded()
        // Before the cache, so a downgraded installation never gets rows it can't ask for anymore
        listOffer()?.let { return it }
        freshList(key)?.let {
            log(TAG) { "legs($key) -> reused revision ${it.revision}" }
            return it
        }
        return shared(listFlights, key) { resolveList(key) }
    }

    /**
     * For a flight row whose replay didn't match the answer it came from. A cached answer of another revision than
     * [revision] is returned as it is; otherwise the list is asked once more, and only once per [revision].
     */
    suspend fun refreshAfterMismatch(hex: AircraftHex, revision: String): LegsResult {
        val key = wireId(hex) ?: return LegsResult.NotOffered
        accessRepo.awaitLoaded()
        listOffer()?.let { return it }
        synchronized(lock) {
            val entry = lists[key]
            if (entry != null && (entry.ready.revision != revision || entry.refreshedRevision == revision)) {
                log(TAG) { "refreshAfterMismatch($key, $revision) -> cached revision ${entry.ready.revision}" }
                return entry.ready
            }
        }
        val result = shared(listFlights, key) { resolveList(key) }
        if (result is LegsResult.Ready) synchronized(lock) { lists[key]?.refreshedRevision = revision }
        return result
    }

    /** The newest ready list for [hex], null while there is none or the list is not offered. */
    fun cachedLegs(hex: AircraftHex): Flow<LegsResult.Ready?> {
        val key = wireId(hex) ?: return flowOf(null)
        return combine(readyLists, accessRepo.state) { ready, access ->
            if (access?.offersHistoryLegs == true) ready[key] else null
        }.distinctUntilChanged()
    }

    /** True while the server's last word on [hex]'s list was a tier refusal. */
    fun listRefused(hex: AircraftHex): Flow<Boolean> {
        val key = wireId(hex) ?: return flowOf(false)
        return refusedLists.map { key in it }.distinctUntilChanged()
    }

    suspend fun count(hex: AircraftHex): LegCountResult {
        val key = wireId(hex) ?: return LegCountResult.NotOffered
        accessRepo.awaitLoaded()
        if (accessRepo.state.value?.offersHistoryLegCount != true) return LegCountResult.NotOffered
        freshCount(key)?.let { return it }
        return shared(countFlights, key) { resolveCount(key) }
    }

    /** Shared in the app scope, so one caller leaving doesn't cancel the request for the others; the last one does. */
    private suspend fun <T> shared(flights: MutableMap<String, Flight<T>>, key: String, block: suspend () -> T): T {
        val flight = synchronized(lock) {
            val flight = flights[key] ?: Flight<T>().also { f ->
                f.deferred = appScope.async(start = CoroutineStart.LAZY) { block() }
                flights[key] = f
                f.deferred.invokeOnCompletion {
                    synchronized(lock) { if (flights[key] === f) flights.remove(key) }
                }
            }
            flight.waiters++
            flight
        }
        try {
            flight.deferred.start()
            return flight.deferred.await()
        } finally {
            val abandoned = synchronized(lock) {
                flight.waiters--
                val unwanted = flight.waiters == 0 && !flight.deferred.isCompleted
                if (unwanted && flights[key] === flight) flights.remove(key)
                unwanted
            }
            if (abandoned) flight.deferred.cancel()
        }
    }

    private suspend fun resolveList(key: String): LegsResult = try {
        requestList(key)
    } catch (e: CancellationException) {
        throw e
    } catch (e: AllowanceHeldException) {
        log(TAG, INFO) { "legs($key) -> viewing allowance used up" }
        LegsResult.AllowanceExhausted
    } catch (e: ServerApiException) {
        log(TAG, WARN) { "legs($key) -> error ${e.code} (HTTP ${e.status})" }
        LegsResult.Failed(errorRetryAt(e))
    } catch (e: Exception) {
        log(TAG, WARN) { "legs($key) -> error: ${e.asLog()}" }
        LegsResult.Failed(clock.elapsed() + ERROR_RETRY_MS)
    }

    private suspend fun requestList(key: String): LegsResult {
        listHold(key)?.let { return it }

        val attempt = requestCoordinator.execute(
            bucket = Bucket.VIEWING,
            recordRejections = false,
            failOnAllowanceHold = true,
        ) {
            sessionManager.authed<ListAttempt> { token ->
                // Also checked when authed runs this again after a token refresh, or after waiting for admission
                listOffer()?.let { return@authed ListAttempt.Skipped(it) }
                listHold(key)?.let { return@authed ListAttempt.Skipped(it) }
                val entitlement = entitlementId()
                try {
                    ListAttempt.Answered(endpoint.historyLegs(token, HistoryLegsRequest(key)))
                } catch (e: ServerApiException) {
                    // Left to authed, which refreshes the token or ends the session
                    if (e.code in SESSION_CODES) throw e
                    ListAttempt.Rejected(e, entitlement)
                }
            }
        }

        return when (attempt) {
            is ListAttempt.Skipped -> attempt.result.also { log(TAG) { "legs($key) -> skipped: $it" } }
            is ListAttempt.Rejected -> onListRejected(key, attempt.error, attempt.entitlement)
            is ListAttempt.Answered -> onListAnswer(key, attempt.response)
        }
    }

    private fun onListAnswer(key: String, response: HistoryLegsResponse): LegsResult {
        serverClock.noteServerTime(response.serverTime)
        val now = clock.elapsed()
        val ready = response.status == HistoryLegsResponse.STATUS_READY
        // A ready list was charged whatever happens to it here
        if (ready) accessRepo.applyUsage(response.usage)

        listOffer()?.let {
            log(TAG, INFO) { "legs($key) -> answer dropped, no longer offered" }
            return it
        }
        if (!response.aircraftId.equals(key, ignoreCase = true)) {
            log(TAG, WARN) { "legs($key) -> answer for ${response.aircraftId}" }
            return LegsResult.Failed(now + ERROR_RETRY_MS)
        }
        if (!ready) {
            log(TAG) { "legs($key) -> ${response.status}" }
            synchronized(lock) { listNotReadyUntil[key] = now + NOT_READY_WAIT_MS }
            return LegsResult.NotReady
        }
        val cutoff = response.cutoff
        val revision = response.revision
        val legs = response.legs
        if (cutoff == null || revision == null || legs == null) {
            log(TAG, WARN) { "legs($key) -> ready without cutoff, revision or legs" }
            return LegsResult.Failed(now + ERROR_RETRY_MS)
        }
        val result = LegsResult.Ready(
            serverTime = response.serverTime,
            cutoff = cutoff,
            revision = revision,
            legs = legs.toFlightLegs(),
            receivedAtElapsed = now,
        )
        log(TAG) { "legs($key) -> ${result.legs.size} legs, revision $revision" }
        synchronized(lock) {
            listNotReadyUntil.remove(key)
            listErrorHoldUntil.remove(key)
            val previous = lists.remove(key)
            lists[key] = ListEntry(result, previous?.refreshedRevision?.takeIf { it == revision })
            while (lists.size > MAX_CACHED) lists.remove(lists.keys.first())
            readyLists.value = lists.mapValues { it.value.ready }
            if (listRefusals.remove(key)) refusedLists.value = listRefusals.toSet()
        }
        return result
    }

    private fun onListRejected(key: String, e: ServerApiException, entitlement: String?): LegsResult {
        log(TAG, INFO) { "legs($key) -> error ${e.code} (HTTP ${e.status}, retryAfter=${e.retryAfterSeconds})" }
        val now = clock.elapsed()
        return when {
            e.code == ServerCodes.DAILY_ALLOWANCE_EXHAUSTED -> {
                holdAllowance(e, entitlement)
                LegsResult.AllowanceExhausted
            }

            e.code == ServerCodes.TIER_RESTRICTED -> {
                // Until the access state catches up, the cached rows would still be offered
                synchronized(lock) {
                    if (lists.remove(key) != null) readyLists.value = lists.mapValues { it.value.ready }
                    listRefusals.addBounded(key)
                    refusedLists.value = listRefusals.toSet()
                }
                appScope.launch {
                    try {
                        accessRepo.refreshThrottled("history-legs-restricted")
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (re: Exception) {
                        log(TAG, WARN) { "Access refresh failed: ${re.asLog()}" }
                    }
                }
                LegsResult.NotEntitled
            }

            e.status == 429 -> {
                val until = now + e.retryAfter.toMillis()
                synchronized(lock) { listRateHoldUntil = maxOf(listRateHoldUntil, until) }
                LegsResult.Failed(until)
            }

            e.code == ServerCodes.INVALID_REQUEST -> {
                synchronized(lock) { listRejected.addBounded(key) }
                LegsResult.Failed(null)
            }

            else -> {
                val retryAt = errorRetryAt(e)
                // Also a Retry waits for the time the server named
                if ((e.retryAfterSeconds ?: 0L) > 0L) synchronized(lock) { listErrorHoldUntil[key] = retryAt }
                LegsResult.Failed(retryAt)
            }
        }
    }

    /** Until the bucket resets, as the server tells it in the rejection or the policy. */
    private fun holdAllowance(e: ServerApiException, entitlement: String?) {
        val now = clock.elapsed()
        val untilReset = accessRepo.state.value?.usage?.resetsAt
            ?.let { it - serverClock.now().toEpochMilli() }
            ?.takeIf { it > 0 }
        val wait = e.retryAfterSeconds?.takeIf { it > 0 }?.let { it * 1000 } ?: untilReset ?: ALLOWANCE_FALLBACK_MS
        synchronized(lock) {
            // A link may have landed while the request ran; the allowance that ran out is not the current one then
            if (entitlement != entitlementId()) return
            allowanceHold = AllowanceHold(now + wait, entitlement)
        }
    }

    /** Why [key]'s list may not be asked for now, null if it may. */
    private fun listHold(key: String): LegsResult? {
        synchronized(lock) {
            val now = clock.elapsed()
            if (key in listRejected) return LegsResult.Failed(null)
            allowanceHold?.let { hold ->
                if (hold.until <= now || hold.entitlement != entitlementId()) {
                    allowanceHold = null
                } else {
                    return LegsResult.AllowanceExhausted
                }
            }
            if (listRateHoldUntil > now) return LegsResult.Failed(listRateHoldUntil)
            listErrorHoldUntil.entries.removeAll { it.value <= now }
            listErrorHoldUntil[key]?.let { return LegsResult.Failed(it) }
            listNotReadyUntil.entries.removeAll { it.value <= now }
            if (key in listNotReadyUntil) return LegsResult.NotReady
            return null
        }
    }

    private fun freshList(key: String): LegsResult.Ready? = synchronized(lock) {
        lists[key]?.ready?.takeIf { clock.elapsed() - it.receivedAtElapsed < LIST_REUSE_MS }
    }

    private suspend fun resolveCount(key: String): LegCountResult = try {
        requestCount(key)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ServerApiException) {
        log(TAG, WARN) { "count($key) -> error ${e.code} (HTTP ${e.status})" }
        LegCountResult.Failed(errorRetryAt(e))
    } catch (e: Exception) {
        log(TAG, WARN) { "count($key) -> error: ${e.asLog()}" }
        LegCountResult.Failed(clock.elapsed() + ERROR_RETRY_MS)
    }

    private suspend fun requestCount(key: String): LegCountResult {
        countHold(key)?.let { return it }

        val attempt = sessionManager.authed<CountAttempt> { token ->
            if (accessRepo.state.value?.offersHistoryLegCount != true) {
                return@authed CountAttempt.Skipped(LegCountResult.NotOffered)
            }
            countHold(key)?.let { return@authed CountAttempt.Skipped(it) }
            try {
                CountAttempt.Answered(endpoint.historyLegCount(token, HistoryLegCountRequest(key)))
            } catch (e: ServerApiException) {
                if (e.code in SESSION_CODES) throw e
                CountAttempt.Rejected(e)
            }
        }

        return when (attempt) {
            is CountAttempt.Skipped -> attempt.result.also { log(TAG) { "count($key) -> skipped: $it" } }
            is CountAttempt.Rejected -> onCountRejected(key, attempt.error)
            is CountAttempt.Answered -> onCountAnswer(key, attempt.response)
        }
    }

    private fun onCountAnswer(key: String, response: HistoryLegCountResponse): LegCountResult {
        serverClock.noteServerTime(response.serverTime)
        val now = clock.elapsed()
        if (accessRepo.state.value?.offersHistoryLegCount != true) {
            log(TAG, INFO) { "count($key) -> answer dropped, no longer offered" }
            return LegCountResult.NotOffered
        }
        if (!response.aircraftId.equals(key, ignoreCase = true)) {
            log(TAG, WARN) { "count($key) -> answer for ${response.aircraftId}" }
            return LegCountResult.Failed(now + ERROR_RETRY_MS)
        }
        if (response.status != HistoryLegCountResponse.STATUS_READY) {
            log(TAG) { "count($key) -> ${response.status}" }
            synchronized(lock) { countNotReadyUntil[key] = now + NOT_READY_WAIT_MS }
            return LegCountResult.NotReady
        }
        val endedFlights = response.endedFlights
        val ongoing = response.ongoing
        val cutoff = response.cutoff
        if (endedFlights == null || ongoing == null || cutoff == null) {
            log(TAG, WARN) { "count($key) -> ready without cutoff, endedFlights or ongoing" }
            return LegCountResult.Failed(now + ERROR_RETRY_MS)
        }
        val result = LegCountResult.Ready(endedFlights = endedFlights, ongoing = ongoing, cutoff = cutoff)
        log(TAG) { "count($key) -> $result" }
        synchronized(lock) {
            countNotReadyUntil.remove(key)
            counts.remove(key)
            counts[key] = CountEntry(result, now)
            while (counts.size > MAX_CACHED) counts.remove(counts.keys.first())
        }
        return result
    }

    private fun onCountRejected(key: String, e: ServerApiException): LegCountResult {
        log(TAG, INFO) { "count($key) -> error ${e.code} (HTTP ${e.status}, retryAfter=${e.retryAfterSeconds})" }
        return when {
            // The count's own rate, the same for every aircraft
            e.status == 429 -> {
                val until = clock.elapsed() + e.retryAfter.toMillis()
                synchronized(lock) { countRateHoldUntil = maxOf(countRateHoldUntil, until) }
                LegCountResult.Failed(until)
            }

            e.code == ServerCodes.INVALID_REQUEST -> {
                synchronized(lock) { countRejected.addBounded(key) }
                LegCountResult.Failed(null)
            }

            else -> LegCountResult.Failed(errorRetryAt(e))
        }
    }

    private fun countHold(key: String): LegCountResult? {
        synchronized(lock) {
            val now = clock.elapsed()
            if (key in countRejected) return LegCountResult.Failed(null)
            if (countRateHoldUntil > now) return LegCountResult.Failed(countRateHoldUntil)
            countNotReadyUntil.entries.removeAll { it.value <= now }
            if (key in countNotReadyUntil) return LegCountResult.NotReady
            return null
        }
    }

    private fun freshCount(key: String): LegCountResult.Ready? = synchronized(lock) {
        counts[key]?.takeIf { clock.elapsed() - it.receivedAtElapsed < LIST_REUSE_MS }?.ready
    }

    private fun listOffer(): LegsResult? {
        val access = accessRepo.state.value
        return when {
            access == null || !access.hasHistoryLegs -> LegsResult.NotOffered
            !access.offersHistoryLegs -> LegsResult.NotEntitled
            else -> null
        }
    }

    private fun entitlementId(): String? = accessRepo.state.value?.let { entitlementOf(it) }

    private fun entitlementOf(access: AccessState) = "${access.tier}/${access.allowanceScope}"

    private fun errorRetryAt(e: ServerApiException): Long {
        val hinted = e.retryAfterSeconds?.let { it * 1000 } ?: 0L
        return clock.elapsed() + maxOf(ERROR_RETRY_MS, hinted)
    }

    private fun LinkedHashSet<String>.addBounded(key: String) {
        remove(key)
        add(key)
        while (size > MAX_CACHED) remove(first())
    }

    /** The aircraft id as the server takes it (`3C6444` gives `3c6444`, `~3C6444` gives `~3c6444`), null otherwise. */
    private fun wireId(hex: AircraftHex): String? = hex.trim().lowercase().takeIf { HEX_PATTERN.matches(it) }

    private sealed interface ListAttempt {
        data class Answered(val response: HistoryLegsResponse) : ListAttempt
        data class Rejected(val error: ServerApiException, val entitlement: String?) : ListAttempt
        data class Skipped(val result: LegsResult) : ListAttempt
    }

    private sealed interface CountAttempt {
        data class Answered(val response: HistoryLegCountResponse) : CountAttempt
        data class Rejected(val error: ServerApiException) : CountAttempt
        data class Skipped(val result: LegCountResult) : CountAttempt
    }

    companion object {
        /** How long a ready answer is used instead of asking again. */
        const val LIST_REUSE_MS = 2 * 60_000L
        const val NOT_READY_WAIT_MS = 30_000L
        const val ERROR_RETRY_MS = 30_000L
        const val MAX_CACHED = 32

        /** When neither the rejection nor the policy says when the allowance resets. */
        const val ALLOWANCE_FALLBACK_MS = 15 * 60_000L

        private val HEX_PATTERN = Regex("~?[0-9a-f]{6}")

        private val SESSION_CODES = setOf(
            ServerCodes.EXPIRED,
            ServerCodes.INVALID_TOKEN,
            ServerCodes.INSTALLATION_REVOKED,
        )

        private val TAG = logTag("Legs", "Repo")
    }
}

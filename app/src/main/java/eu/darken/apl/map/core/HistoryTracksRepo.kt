package eu.darken.apl.map.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksResponse
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.isRetryableSameRequest
import eu.darken.apl.server.api.retryAfter
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.history.WatchServerIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/** An area page was made for another installation than the session now holds. */
class HistoryTracksInstallationChangedException(expected: String, actual: String) :
    Exception("Area page of $expected, the session is now $actual")

/** Access stopped offering the page's operation before it went out; nothing was sent. */
class HistoryTracksNotOfferedException(operation: String) : Exception("$operation is not offered")

/**
 * Sends track pages, one viewing request each. The caller holds the [HistoryTracksOperation]s, follows `next` with
 * [HistoryTracksOperation.following] and decides what a thrown error means; nothing here remembers a page.
 */
@Singleton
class HistoryTracksRepo @Inject constructor(
    private val endpoint: ServerEndpoint,
    private val sessionManager: SessionManager,
    private val requestCoordinator: RequestCoordinator,
    private val accessRepo: AccessRepo,
    private val serverClock: ServerClock,
    private val clock: MonotonicClock,
) {

    /** [aircraftIds] in any case, see [HistoryTrackPlanning.batches]; whole UTC hours, see [HistoryTrackPlanning.ranges]. */
    fun newPage(
        aircraftIds: Collection<String>,
        from: Long,
        until: Long,
        cursor: HistoryTracksCursor? = null,
    ): HistoryTracksOperation {
        val ids = HistoryTrackPlanning.wireIds(aircraftIds)
        require(ids.size in 1..HistoryTrackPlanning.MAX_AIRCRAFT) { "${ids.size} aircraft" }
        require(isWholeHour(from) && isWholeHour(until)) { "Not whole hours: $from..$until" }
        require(from < until && until - from <= HistoryTrackPlanning.MAX_RANGE_MS) { "Bad range $from..$until" }
        return HistoryTracksOperation.byAircraft(ids, from, until, cursor)
    }

    /** [hour] is the epoch ms a UTC hour starts at, [after] the previous page's `next.afterAircraftId`. */
    fun newAreaPage(identity: WatchServerIdentity, hour: Long, after: String? = null): HistoryTracksOperation {
        require(isWholeHour(hour)) { "Not a whole hour: $hour" }
        return HistoryTracksOperation.area(identity, hour, after)
    }

    /**
     * The answer to [operation]'s page. A lost answer, a busy server or throttling resend the same operation after
     * the wait the server asked for, a few times; an operation the server no longer holds goes out once more as a
     * new one. Anything else is thrown, [HistoryTracksInstallationChangedException] and
     * [HistoryTracksNotOfferedException] too.
     */
    suspend fun send(operation: HistoryTracksOperation): HistoryTracksResponse {
        operation.sentUnder = null
        var current = operation.attempt
        var renewed = false
        var tries = 0
        while (true) {
            current.notBeforeElapsed?.let { notBefore ->
                val now = clock.elapsed()
                if (notBefore > now) {
                    log(TAG) { "$current waits until $notBefore" }
                    delay(notBefore - now)
                }
            }
            tries++
            val error: Exception? = try {
                val response = attempt(current, operation)
                if (response != null) {
                    serverClock.noteServerTime(response.serverTime)
                    accessRepo.applyUsage(response.usage)
                    return response
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }

            if (error == null) {
                log(TAG) { "$current passed its replay window unsent, sending the page as a new operation" }
                current = operation.renew()
                tries = 0
                continue
            }

            when {
                error is IOException || (error is ServerApiException && error.isRetryableSameRequest) -> {
                    val wait = (error as? ServerApiException)?.retryAfter ?: NETWORK_RETRY_WAIT
                    if (tries >= MAX_TRIES || wait > MAX_WAIT) throw error
                    log(TAG, WARN) { "$current failed (try $tries), resending in $wait: ${error.asLog()}" }
                    current.notBeforeElapsed = clock.elapsed() + wait.toMillis().coerceAtLeast(0)
                }

                error is ServerApiException && error.status == 409 && error.code in RENEW_CODES -> {
                    if (renewed) throw error
                    log(TAG, WARN) { "$current answered ${error.code}, sending the page as a new operation" }
                    renewed = true
                    current = operation.renew()
                    tries = 0
                }

                else -> throw error
            }
        }
    }

    /**
     * Null when the operation's replay window had passed by the time it could go out. A transmission is noted on
     * [sent], the page [send] was called for.
     */
    private suspend fun attempt(operation: HistoryTracksOperation, sent: HistoryTracksOperation): HistoryTracksResponse? =
        requestCoordinator.execute(Bucket.VIEWING) {
            when (val page = operation.page) {
                is HistoryTracksOperation.Page.ByAircraft -> sessionManager.authed { token ->
                    // Also checked when authed runs this again after a token refresh, or after waiting for admission
                    requireOffered(AccessState.OPERATION_HISTORY_TRACKS) { it.offersHistoryTracks }
                    if (operation.claimSend(clock.elapsed())) {
                        log(TAG, VERBOSE) { "Sending $operation" }
                        sent.sentUnder = accessRepo.state.value
                        endpoint.historyTracks(token, page.request)
                    } else {
                        null
                    }
                }

                is HistoryTracksOperation.Page.Area -> sessionManager.authedAs { installationId, token ->
                    if (installationId != page.identity.installationId) {
                        throw HistoryTracksInstallationChangedException(page.identity.installationId, installationId)
                    }
                    requireOffered(AccessState.OPERATION_HISTORY_AREA_TRACKS) { it.offersHistoryAreaTracks }
                    if (operation.claimSend(clock.elapsed())) {
                        log(TAG, VERBOSE) { "Sending $operation" }
                        sent.sentUnder = accessRepo.state.value
                        endpoint.historyAreaTracks(token, page.request)
                    } else {
                        null
                    }
                }
            }
        }

    private fun requireOffered(operation: String, offers: (AccessState) -> Boolean) {
        if (accessRepo.state.value?.let(offers) != true) throw HistoryTracksNotOfferedException(operation)
    }

    private fun isWholeHour(time: Long) = Math.floorMod(time, HistoryTrackPlanning.HOUR_MS) == 0L

    companion object {
        private const val MAX_TRIES = 3
        private val MAX_WAIT: Duration = Duration.ofSeconds(30)
        private val NETWORK_RETRY_WAIT: Duration = Duration.ofSeconds(2)
        private val RENEW_CODES = setOf(
            ServerCodes.ACCESS_CHANGED,
            ServerCodes.OPERATION_EXPIRED,
            ServerCodes.OPERATION_RESULT_UNAVAILABLE,
        )
        private val TAG = logTag("Map", "History", "Tracks")
    }
}

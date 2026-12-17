package eu.darken.apl.map.core

import eu.darken.apl.main.core.request.OperationStore
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryAreaTracksRequest
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.identity.newOperationId
import eu.darken.apl.watch.core.history.WatchServerIdentity

/**
 * One track page. Sending it again resends the identical request under the same id, which the server answers from
 * its replay store until [deadline]; after it, or once the server has dropped the operation, the same page goes out
 * as a new operation ([attempt]). Made by [HistoryTracksRepo.newPage] and [HistoryTracksRepo.newAreaPage].
 */
class HistoryTracksOperation private constructor(val page: Page) {

    sealed interface Page {
        val operationId: String

        data class ByAircraft(val request: HistoryTracksRequest) : Page {
            override val operationId: String get() = request.operationId
        }

        /** [identity] is who may send it: an area page is only valid for the installation that holds the watch. */
        data class Area(val identity: WatchServerIdentity, val request: HistoryAreaTracksRequest) : Page {
            override val operationId: String get() = request.operationId
        }
    }

    val operationId: String get() = page.operationId

    /** Monotonic, set at the first transmission and never again. */
    @Volatile
    var firstSentAt: Long? = null
        private set

    /** Monotonic, the server's Retry-After for this operation: it must not go out again before then. */
    @Volatile
    var notBeforeElapsed: Long? = null
        internal set

    /**
     * The access in force when [HistoryTracksRepo.send] last transmitted this page, whichever [attempt] went out; null
     * while the current send transmitted nothing.
     */
    @Volatile
    internal var sentUnder: AccessState? = null

    val deadline: Long?
        get() = firstSentAt?.plus(OperationStore.REPLAY_WINDOW.toMillis())

    /** Called right before a transmission; false means the replay window has passed and it must not go out. */
    @Synchronized
    internal fun claimSend(now: Long): Boolean {
        if (firstSentAt == null) firstSentAt = now
        return !isExpired(now)
    }

    fun isExpired(now: Long): Boolean = deadline?.let { now >= it } ?: false

    /**
     * What this page goes out as: itself, or the operation [HistoryTracksRepo.send] renewed it to last. A later send
     * resumes that attempt with its id, body and timing.
     */
    @Volatile
    var attempt: HistoryTracksOperation = this
        private set

    /** The same page under a new id, from now on its [attempt]. */
    internal fun renew(): HistoryTracksOperation = HistoryTracksOperation(
        when (page) {
            is Page.ByAircraft -> page.copy(request = page.request.copy(operationId = newOperationId()))
            is Page.Area -> page.copy(request = page.request.copy(operationId = newOperationId()))
        }
    ).also { attempt = it }

    /**
     * The page [next] points to, a new operation: by aircraft with [next] as the cursor, for an area with its
     * aircraft as `after`.
     */
    fun following(next: HistoryTracksCursor): HistoryTracksOperation = HistoryTracksOperation(
        when (page) {
            is Page.ByAircraft -> page.copy(request = page.request.copy(operationId = newOperationId(), cursor = next))
            is Page.Area -> {
                require(next.hour == page.request.hour) { "An area page stays in hour ${page.request.hour}, not ${next.hour}" }
                page.copy(request = page.request.copy(operationId = newOperationId(), after = next.afterAircraftId))
            }
        }
    )

    override fun toString(): String = "HistoryTracksOperation($operationId, $page, firstSentAt=$firstSentAt)"

    companion object {
        internal fun byAircraft(aircraftIds: List<String>, from: Long, until: Long, cursor: HistoryTracksCursor?) =
            HistoryTracksOperation(
                Page.ByAircraft(
                    HistoryTracksRequest(
                        operationId = newOperationId(),
                        aircraftIds = aircraftIds,
                        from = from,
                        until = until,
                        cursor = cursor,
                    )
                )
            )

        internal fun area(identity: WatchServerIdentity, hour: Long, after: String?) = HistoryTracksOperation(
            Page.Area(
                identity = identity,
                request = HistoryAreaTracksRequest(
                    operationId = newOperationId(),
                    localId = identity.localId,
                    watchId = identity.serverWatchId,
                    revision = Math.toIntExact(identity.revision),
                    hour = hour,
                    after = after,
                ),
            )
        )
    }
}

package eu.darken.apl.watch.core.history

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.server.BackfillFollowUpPeriod
import eu.darken.apl.watch.core.server.WatchBackfillFollowUp
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.Watch
import java.time.Instant

/**
 * Whether the history shown for a watch's current definition is still being filled. A finished backfill
 * keeps the state while the follow-up period still holds its key, because the app has not read its rows yet.
 *
 * Examples for a held watch, period open unless noted:
 * - new watch, backfill pending at revision 1 = LOADING
 * - definition edited, not yet acked by the server = RECALCULATING
 * - backfill done at revision 2, its key in the period = RECALCULATING
 * - backfill done at revision 2, its key no longer in the period = null
 * - backfill pending at revision 2, its key in a closed period = null, the follow-ups gave up
 */
enum class HistoryFill {
    LOADING,
    RECALCULATING,
    ;

    companion object {
        fun of(
            watch: Watch,
            mode: WatchServerMode.State,
            period: BackfillFollowUpPeriod?,
            now: Instant,
        ): HistoryFill? {
            if (!mode.isActive) return null
            // The server's backfill of a filter this build can't read fills no history shown here
            if (watch.decodedFilter == null) return null
            val row = mode.states[watch.id] ?: return null
            // Never acknowledged while the server holds a revision this build can't compare
            if (row.uploadState == WatchServerStateEntity.UPLOAD_NOT_COMPARABLE) return null
            val serverWatchId = row.serverWatchId ?: return null
            if (row.uploadState in WatchServerStateEntity.UPLOAD_REFUSED) return null

            if (row.ackedDefinitionRevision != watch.definitionRevision) return RECALCULATING

            val serverRevision = row.serverRevision ?: return null
            val inPeriod = period != null && PendingBackfill(watch.id, serverWatchId, serverRevision) in period.keys
            val open = period != null && WatchBackfillFollowUp.isOpen(period, now)
            val filling = when (row.backfill) {
                WatchServerStateEntity.BACKFILL_PENDING -> !inPeriod || open
                else -> inPeriod && open
            }
            if (!filling) return null
            return if (serverRevision == 1L) LOADING else RECALCULATING
        }
    }
}

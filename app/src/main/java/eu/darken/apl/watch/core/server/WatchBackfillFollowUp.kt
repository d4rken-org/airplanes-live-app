package eu.darken.apl.watch.core.server

import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.watch.core.WatchSettings
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class BackfillFollowUpPeriod(
    @SerialName("keys") val keys: Set<PendingBackfill>,
    @Contextual @SerialName("since") val since: Instant,
)

/**
 * Plans the extra syncs while held watches wait for their backfill, on fixed slots counted from when
 * the pending set last gained a key. Times are server time.
 *
 * Example with a period starting at 12:00:00:
 * - wakeAt({A}, null, 12:00:10) = 12:00:30
 * - wakeAt({A}, null, 12:00:30) = 12:01:30
 * - wakeAt({A}, null, 12:13:30) = null, the period is used up for {A}
 * - wakeAt({A, B}, null, 12:14:00) = 12:14:30, B starts a new period
 * - wakeAt({A}, 12:05:00, 12:00:40) = 12:05:00
 * - wakeAt({}, null, 12:00:40, rollupsOwed = true) = 12:01:30, the period stays until a run read the rollups
 * - after {A, B}: wakeAt({B}, null, 12:00:40, rollupsOwed = true) = 12:01:30, A stays until a run read the rollups
 */
@Singleton
class WatchBackfillFollowUp @Inject constructor(
    private val settings: WatchSettings,
) {

    val period: Flow<BackfillFollowUpPeriod?> = settings.backfillFollowUp.flow

    suspend fun wakeAt(
        pending: Set<PendingBackfill>,
        notBefore: Instant?,
        now: Instant,
        rollupsOwed: Boolean = false,
    ): Instant? {
        val updated = settings.backfillFollowUp.update { stored ->
            when {
                pending.isEmpty() && rollupsOwed -> stored
                pending.isEmpty() -> null
                stored == null || !stored.keys.containsAll(pending) -> BackfillFollowUpPeriod(
                    keys = if (rollupsOwed && stored != null) stored.keys + pending else pending,
                    since = now,
                )

                else -> stored.copy(keys = if (rollupsOwed) stored.keys + pending else pending)
            }
        }
        val period = updated.new ?: return null
        if (period.since != updated.old?.since) {
            log(TAG, VERBOSE) { "New period since ${period.since} for ${period.keys.size} watches" }
        }

        val slot = SLOT_OFFSETS.map { period.since.plus(it) }.firstOrNull { it.isAfter(now) } ?: return null
        val wake = if (notBefore != null && notBefore.isAfter(slot)) notBefore else slot
        return wake.takeUnless { it.isAfter(period.since.plus(SLOT_OFFSETS.last())) }
    }

    suspend fun isOpen(now: Instant): Boolean {
        val period = settings.backfillFollowUp.value() ?: return false
        return isOpen(period, now)
    }

    companion object {
        val SLOT_OFFSETS: List<Duration> = listOf(30L, 90L, 210L, 510L, 810L).map { Duration.ofSeconds(it) }

        /** Lets the run started by the last slot still count as inside the period. */
        val LAST_RUN_GRACE: Duration = Duration.ofSeconds(60)

        private val TAG = logTag("Watch", "Backfill", "FollowUp")

        fun isOpen(period: BackfillFollowUpPeriod, now: Instant): Boolean =
            !now.isAfter(period.since.plus(SLOT_OFFSETS.last()).plus(LAST_RUN_GRACE))
    }
}

package eu.darken.apl.watch.core.alerts

import eu.darken.apl.common.MonotonicClock
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The time one sync run may spend on alert photos, shared by every alert it posts. [deadlineElapsed] is the
 * [MonotonicClock] reading by which the run must be done, null when it has none.
 *
 * With 20 s left and a deadline 12 s away, a lookup gets 7 s; with 1 s left, none.
 */
class WatchAlertPhotoBudget(
    private val clock: MonotonicClock,
    private val deadlineElapsed: Long? = null,
) {
    private val spentMs = AtomicLong(0L)

    /** The timeout for the next lookup, null when too little time is left for one. */
    fun grant(): Duration? {
        val left = TOTAL - spentMs.get().milliseconds
        val beforeDeadline = deadlineElapsed?.let { (it - clock.elapsed()).milliseconds - DEADLINE_MARGIN }
        val timeout = listOfNotNull(LOOKUP_TIMEOUT, left, beforeDeadline).min()
        return timeout.takeIf { it >= MIN_LOOKUP }
    }

    /** Runs [block] and counts its time as spent. */
    suspend fun <T> spend(block: suspend () -> T): T {
        val start = clock.elapsed()
        try {
            return block()
        } finally {
            spentMs.addAndGet(clock.elapsed() - start)
        }
    }

    companion object {
        internal val TOTAL = 20.seconds
        internal val LOOKUP_TIMEOUT = 10.seconds
        internal val MIN_LOOKUP = 2.seconds
        internal val DEADLINE_MARGIN = 5.seconds
    }
}

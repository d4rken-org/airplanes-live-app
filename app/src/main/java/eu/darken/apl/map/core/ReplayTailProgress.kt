package eu.darken.apl.map.core

import java.time.LocalDate

/**
 * How the tail's layers follow the cursor over the [ReplayTail.Drawing] written last. [Update.Settle] shows what
 * [ReplayTail.shows] allows at the cursor and starts a new epoch, moving on from there only reports the features whose
 * visibility changed, to be marked in that epoch. Going back, another drawing or day, or more than [maxMarks] changes
 * in one step settle instead.
 *
 * Keep one per map, like [HistoryProgress]: the marks stay on the map's source.
 */
class ReplayTailProgress(private val maxMarks: Int = MAX_MARKS) {

    sealed interface Update {
        data object None : Update

        /** No tail, its layers show nothing. */
        data object Clear : Update

        /** [at] in ms from the drawing's day start. */
        data class Settle(val epoch: Int, val at: Long) : Update

        /** By feature id: what shows now and what no longer does. */
        data class Mark(val epoch: Int, val shown: List<String>, val hidden: List<String>) : Update
    }

    private var drawing: ReplayTail.Drawing? = null
    private var epoch = 0
    private var settled: ReplayTail.Drawing? = null
    private var settledAt: Long? = null
    private var drawn: Long? = null
    private var cleared = false

    /** The tail's source now holds [drawing], nothing of it is shown yet. */
    fun written(drawing: ReplayTail.Drawing?) {
        this.drawing = drawing
        settled = null
        settledAt = null
        drawn = null
        cleared = false
    }

    /** [settle] shows the tail at [cursor] at once instead of marking up to it. [date] is the day the cursor is on. */
    fun next(date: LocalDate?, cursor: Long?, settle: Boolean): Update {
        val drawing = drawing
        if (drawing == null || date == null || cursor == null || drawing.date != date) {
            if (cleared) return Update.None
            settled = null
            settledAt = null
            drawn = null
            cleared = true
            return Update.Clear
        }
        cleared = false
        val at = cursor - drawing.dayStart
        val last = drawn
        val update = when {
            drawing !== settled || last == null || at < last || (settle && at != settledAt) -> settleAt(drawing, at)
            at == last -> return Update.None
            else -> changes(drawing.timing, last, at) ?: settleAt(drawing, at)
        }
        drawn = at
        return update
    }

    private fun settleAt(drawing: ReplayTail.Drawing, at: Long): Update.Settle {
        epoch++
        settled = drawing
        settledAt = at
        return Update.Settle(epoch, at)
    }

    /** What changes moving on from [from] to [to], null when that is more than [maxMarks]. */
    private fun changes(timing: ReplayTail.Timing, from: Long, to: Long): Update.Mark? {
        val shown = ArrayList<String>()
        val hidden = ArrayList<String>()
        fun check(index: Int): Boolean {
            val start = timing.starts[index]
            val end = timing.ends[index]
            val before = ReplayTail.shows(start, end, from)
            val after = ReplayTail.shows(start, end, to)
            if (before == after) return true
            (if (after) shown else hidden).add(timing.ids[index])
            return shown.size + hidden.size <= maxMarks
        }
        // Only an end the cursor passed can show, only a start falling behind the tail can hide
        for (position in timing.endingIn(from + 1, to + 1)) {
            if (!check(timing.byEnd[position])) return null
        }
        for (position in timing.startingIn(from - ReplayTail.TAIL_MS, to - ReplayTail.TAIL_MS)) {
            val index = timing.byStart[position]
            // Already looked at as one whose end was passed
            if (timing.ends[index] in (from + 1)..to) continue
            if (!check(index)) return null
        }
        return Update.Mark(epoch, shown, hidden)
    }

    companion object {
        /** Every mark is a call on the main thread, see MAX_FADES_PER_FRAME. */
        const val MAX_MARKS = 200
    }
}

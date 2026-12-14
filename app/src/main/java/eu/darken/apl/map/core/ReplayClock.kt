package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryTimeline.Step
import java.time.LocalDate
import java.time.ZoneId

/** A replay session's local day, 23 or 25 hours long on clock changes. Epoch ms, [end] exclusive. */
data class ReplayDay(val date: LocalDate, val start: Long, val end: Long) {

    /** The part of the day a session over `[from, until)` covers, [end] exclusive. */
    data class Shown(val start: Long, val end: Long)

    /** Null where the session covers none of the day: another date, or a skipped date with `start == end`. */
    fun shown(from: Long, until: Long): Shown? {
        val start = maxOf(start, from)
        val end = minOf(end, until)
        return if (start < end) Shown(start, end) else null
    }

    companion object {
        fun of(date: LocalDate, zone: ZoneId) = ReplayDay(
            date = date,
            start = date.atStartOfDay(zone).toInstant().toEpochMilli(),
            end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }
}

/**
 * Plays the days of several [timelines] together: time passes over the positions of any of them, and
 * only time that is loaded and empty in all of them is skipped. Where [load] has not loaded an hour yet,
 * playback waits at its start.
 */
class ReplayClock(timelines: Collection<HistoryTimeline>, val load: ReplayLoad) {

    private val timelines = timelines.toList()
    private val layouts = HashMap<ReplayDay, Layout>()

    /**
     * Plays [day] on by [deltaMs] from [cursor], see [HistoryTimeline.advance]. A single sighting is rested
     * on only while no other aircraft moves then. Ends only when all after [cursor] is loaded and empty.
     */
    fun advance(day: ReplayDay, cursor: Long, deltaMs: Long): Step = layout(day).advance(cursor, deltaMs)

    /** Whether playback rests on a single sighting at [time]: one is there, loaded, and no aircraft moves then. */
    fun restsOn(day: ReplayDay, time: Long): Boolean = layout(day).restsOn(time)

    /** Where Play starts: [cursor] while anything or anything not loaded is ahead, else the day's start over. */
    fun playFrom(day: ReplayDay, cursor: Long): Long = layout(day).playFrom(cursor)

    @Synchronized
    private fun layout(day: ReplayDay): Layout = layouts.getOrPut(day) {
        Layout(timelines.map { it.day(day.date) }, day.start, day.end, load)
    }

    /** The positions of [days] of one date joined, `[start, end)` being the day. */
    internal class Layout(days: List<HistoryTimeline.Day>, private val start: Long, private val end: Long, private val load: ReplayLoad) {
        private val starts: LongArray
        private val ends: LongArray
        private val sightings: LongArray = days.flatMap { day -> day.sightings.map { it.observedAt } }.sorted().toLongArray()

        init {
            val merged = mutableListOf<LongArray>()
            days.flatMap { it.stretches }.sortedBy { it.start }.forEach { stretch ->
                val last = merged.lastOrNull()
                if (last != null && stretch.start <= last[1]) {
                    last[1] = maxOf(last[1], stretch.end)
                } else {
                    merged.add(longArrayOf(stretch.start, stretch.end))
                }
            }
            starts = LongArray(merged.size) { merged[it][0] }
            ends = LongArray(merged.size) { merged[it][1] }
        }

        fun advance(cursor: Long, deltaMs: Long): Step {
            var time = cursor
            var remaining = deltaMs
            while (true) {
                if (time >= end) return Step(end - 1, playing = false)
                val stretch = containing(time)
                if (stretch >= 0) {
                    val target = time + remaining
                    blocked(time, minOf(target, ends[stretch]))?.let { return it }
                    if (target < ends[stretch]) return Step(target, playing = true)
                    remaining -= ends[stretch] - time
                    time = ends[stretch]
                    continue
                }
                val nextStretch = starts.getOrNull(firstAfter(starts, time))
                val nextSighting = sightings.getOrNull(firstAfter(sightings, time))
                blocked(time, minOfOrNull(nextStretch, nextSighting) ?: end)?.let { return it }
                when {
                    nextSighting != null && (nextStretch == null || nextSighting < nextStretch) ->
                        return Step(nextSighting, playing = true, holdMs = HistoryTimeline.SIGHTING_HOLD_MS)

                    nextStretch != null -> time = nextStretch
                    // A stretch into the next day ends at its midnight, which already belongs to that day
                    else -> return Step(minOf(time, end - 1), playing = false)
                }
            }
        }

        fun playFrom(cursor: Long): Long {
            val ahead = ends.any { minOf(it, end - 1) > cursor } ||
                    sightings.any { it > cursor } ||
                    load.firstNotLoaded(cursor, end) != null
            if (ahead) return cursor
            val first = minOfOrNull(starts.firstOrNull(), sightings.firstOrNull())
            return minOfOrNull(first, load.firstNotLoaded(start, end)) ?: cursor
        }

        fun restsOn(time: Long): Boolean =
            sightings.binarySearch(time) >= 0 && containing(time) < 0 && load.firstNotLoaded(time, time + 1) == null

        /** Waiting at the first instant of `[from, to)` that is not loaded, [from] itself always checked. */
        private fun blocked(from: Long, to: Long): Step? {
            val at = load.firstNotLoaded(from, maxOf(to, from + 1)) ?: return null
            return Step(at, playing = true, buffering = true, blockingHour = ReplayLoad.hourOf(at))
        }

        /** Index of the stretch with `start <= time < end`, -1 without one. */
        private fun containing(time: Long): Int {
            val index = firstAfter(starts, time) - 1
            return if (index >= 0 && time < ends[index]) index else -1
        }

        /** Index of the first value of ascending [values] greater than [time]. */
        private fun firstAfter(values: LongArray, time: Long): Int {
            var low = 0
            var high = values.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (values[mid] <= time) low = mid + 1 else high = mid
            }
            return low
        }

        private fun minOfOrNull(a: Long?, b: Long?): Long? = if (a == null) b else if (b == null) a else minOf(a, b)
    }
}

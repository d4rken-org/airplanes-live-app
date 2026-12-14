package eu.darken.apl.map.core

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.api.TrailPoint
import java.time.LocalDate

/**
 * The recent tail of every aircraft of a replay session: each edge, reception gap and sighting of a [Window]'s hours
 * as a feature of its own, timed in ms from the shown day's start, so the layers can show only what [shows] allows
 * at the cursor. Nothing is merged, a line's colour is its own band. Each aircraft's hours are kept while they stay in
 * the window and what they hold stays. Not thread safe, except [written].
 */
class ReplayTail(private val edgeLimit: Int = ReplayOthers.EDGE_LIMIT) {

    /** The UTC hours from [from] until [until], see [window]. */
    data class Window(val from: Long, val until: Long) {
        val hours: List<Long> get() = generateSequence(from) { it + ReplayLoad.HOUR_MS }.takeWhile { it < until }.toList()

        /** Whether [time] falls in one of the hours. */
        operator fun contains(time: Long): Boolean = time >= from && time < until
    }

    /** An edge, or with [gap] a reception gap, from [start] to [end] ms after the day's start. */
    class Line(
        val hex: AircraftHex,
        /** The middle of the altitude band it is coloured by, null for a gap and where the altitude is unknown. */
        val bandFeet: Double?,
        val gap: Boolean,
        val start: Long,
        val end: Long,
        val latitudes: DoubleArray,
        val longitudes: DoubleArray,
    )

    /** A single sighting [at] ms after the day's start. */
    class Dot(val hex: AircraftHex, val latitude: Double, val longitude: Double, val altitudeFeet: Double?, val at: Long)

    /** What [hex] adds to the UTC [hour] starting then; the same instance as long as that hour's data and step stay. */
    class HourPart internal constructor(
        val hex: AircraftHex,
        val hour: Long,
        internal val key: HourKey,
        val lines: List<Line>,
        val dots: List<Dot>,
    )

    /** With [reducedDetail] each stretch and gap keeps only every [step]-th point, and no sightings are drawn. */
    class Drawing internal constructor(
        val date: LocalDate,
        val dayStart: Long,
        val window: Window,
        val step: Int,
        /** Per aircraft, one for each hour of [window], ascending. */
        val parts: List<HourPart>,
        /** Those of [parts] with lines or dots, by hex, then hour: their lines, then dots, are the features written. */
        val drawn: List<HourPart>,
        /** What its feature ids start with, see [Timing]. */
        internal val prefix: String,
    ) {
        val reducedDetail: Boolean get() = step > 1

        /** Every feature's id and times, for [ReplayTailProgress]; worked out where the drawing is built. */
        internal val timing = Timing(drawn, prefix)

        /** Whether [other] draws exactly what this one does, whatever its ids. */
        fun sameAs(other: Drawing): Boolean = date == other.date && dayStart == other.dayStart && window == other.window &&
            step == other.step && drawn.size == other.drawn.size && drawn.indices.all { drawn[it] === other.drawn[it] }
    }

    /**
     * Every feature of [Drawing.drawn] by index, with the indices ordered by start and by end. A feature's id is its
     * index after [prefix], "a0", "a1", … or "b0", "b1", …: the prefix the drawing written before did not use. So a
     * drawing never shares an id with the one it replaces on screen, and the ids a map has seen never outnumber twice
     * the features of the largest drawing written.
     */
    internal class Timing(parts: List<HourPart>, prefix: String) {
        val ids: Array<String>
        val starts: LongArray
        val ends: LongArray
        val byStart: IntArray
        val byEnd: IntArray

        init {
            val count = parts.sumOf { it.lines.size + it.dots.size }
            ids = Array(count) { "$prefix$it" }
            starts = LongArray(count)
            ends = LongArray(count)
            var i = 0
            parts.forEach { part ->
                part.lines.forEach {
                    starts[i] = it.start
                    ends[i] = it.end
                    i++
                }
                part.dots.forEach {
                    starts[i] = it.at
                    ends[i] = it.at
                    i++
                }
            }
            byStart = (0 until count).sortedBy { starts[it] }.toIntArray()
            byEnd = (0 until count).sortedBy { ends[it] }.toIntArray()
        }

        /** Positions in [byStart] whose start is in `[from, until)`. */
        fun startingIn(from: Long, until: Long): IntRange = rangeIn(byStart, starts, from, until)

        /** Positions in [byEnd] whose end is in `[from, until)`. */
        fun endingIn(from: Long, until: Long): IntRange = rangeIn(byEnd, ends, from, until)

        private fun rangeIn(order: IntArray, times: LongArray, from: Long, until: Long): IntRange =
            firstAtLeast(order, times, from) until firstAtLeast(order, times, until)

        private fun firstAtLeast(order: IntArray, times: LongArray, time: Long): Int {
            var low = 0
            var high = order.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (times[order[mid]] < time) low = mid + 1 else high = mid
            }
            return low
        }
    }

    /** What an hour's lines and dots are made of: [edges] are the day's edges at step 1, else thinned [Piece]s. */
    internal data class HourKey(
        val step: Int,
        val dayStart: Long,
        val edges: List<Any>,
        val gaps: List<TrailGap>,
        val sightings: List<TrailPoint>,
    )

    /** An edge of a thinned stretch, from one kept point to the next. */
    private data class Piece(val from: TrailPoint, val to: TrailPoint, val start: Long, val end: Long, val bandFeet: Double?)

    private class Part(val timeline: HistoryTimeline, val date: LocalDate, val step: Int, val hours: Map<Long, HourPart>)

    private val parts = HashMap<AircraftHex, Part>()

    // Set where a drawing is written, read where the next one is built
    @Volatile
    private var writtenPrefix: String? = null

    fun build(tracks: Map<AircraftHex, HistoryTimeline>, day: ReplayDay, window: Window): Drawing {
        val date = day.date
        val step = ReplayOthers.step(tracks.values, date, edgeLimit, window)
        parts.keys.retainAll(tracks.keys)
        val built = ArrayList<HourPart>()
        tracks.forEach { (hex, timeline) ->
            val previous = parts[hex]?.takeIf { it.date == date }
            val unchanged = previous != null && previous.timeline === timeline && previous.step == step
            val timelineDay = timeline.day(date)
            val hours = window.hours.associateWith { hour ->
                previous?.hours?.get(hour)?.takeIf { unchanged }
                    ?: hourKeyOf(timelineDay, hour, step).let { key ->
                        previous?.hours?.get(hour)?.takeIf { it.key == key } ?: hourPartOf(hex, hour, key)
                    }
            }
            parts[hex] = Part(timeline, date, step, hours)
            built.addAll(hours.values)
        }
        val drawn = built.filter { it.lines.isNotEmpty() || it.dots.isNotEmpty() }
            .sortedWith(compareBy<HourPart> { it.hex }.thenBy { it.hour })
        val prefix = if (writtenPrefix == PREFIX_A) PREFIX_B else PREFIX_A
        return Drawing(date, day.start, window, step, built, drawn, prefix)
    }

    /** [drawing] is what the map shows now, the next drawing built takes the other prefix, see [Timing]. */
    fun written(drawing: Drawing) {
        writtenPrefix = drawing.prefix
    }

    /** Drops every kept part. */
    fun clear() = parts.clear()

    private fun hourKeyOf(day: HistoryTimeline.Day, hour: Long, step: Int): HourKey {
        val until = hour + ReplayLoad.HOUR_MS
        val edges = day.edges.between(firstAtOrAfter(day.edges, hour) { it.start }, firstAtOrAfter(day.edges, until) { it.start })
        // A gap from the day before belongs to the day's first hour
        val gaps = day.gaps.between(
            firstAtOrAfter(day.gaps, hour) { maxOf(it.from.observedAt, day.start) },
            firstAtOrAfter(day.gaps, until) { maxOf(it.from.observedAt, day.start) },
        )
        val sightings = if (step == 1) {
            day.sightings.between(firstAtOrAfter(day.sightings, hour) { it.observedAt }, firstAtOrAfter(day.sightings, until) { it.observedAt })
        } else {
            emptyList()
        }
        return HourKey(step, day.start, if (step == 1) edges else piecesOf(edges, step), gaps, sightings)
    }

    private fun hourPartOf(hex: AircraftHex, hour: Long, key: HourKey): HourPart {
        val dayStart = key.dayStart
        val lines = ArrayList<Line>(key.edges.size + key.gaps.size)
        key.edges.forEach { item ->
            val piece = when (item) {
                is HistoryTimeline.Edge -> Piece(item.startPoint, item.endPoint, item.start, item.end, item.bandFeet)
                is Piece -> item
                else -> error("Not an edge: $item")
            }
            lines.add(
                Line(
                    hex = hex,
                    bandFeet = piece.bandFeet,
                    gap = false,
                    start = piece.start - dayStart,
                    end = piece.end - dayStart,
                    latitudes = doubleArrayOf(piece.from.latitude, piece.to.latitude),
                    longitudes = doubleArrayOf(piece.from.longitude, piece.to.longitude),
                )
            )
        }
        key.gaps.forEach { gap ->
            val path = ReplayOthers.thinned(gap.path(), key.step)
            lines.add(
                Line(
                    hex = hex,
                    bandFeet = null,
                    gap = true,
                    start = gap.from.observedAt - dayStart,
                    end = gap.to.observedAt - dayStart,
                    latitudes = DoubleArray(path.size) { path[it].first },
                    longitudes = DoubleArray(path.size) { path[it].second },
                )
            )
        }
        val dots = key.sightings.map { point ->
            Dot(hex, point.latitude, point.longitude, point.altitudeFeet, point.observedAt - dayStart)
        }
        return HourPart(hex, hour, key, lines, dots)
    }

    /**
     * Every [step]-th point of each run of [edges] that start where the one before ended, its ends always. Runs end
     * with the hour, so an hour's pieces never depend on another's.
     */
    private fun piecesOf(edges: List<HistoryTimeline.Edge>, step: Int): List<Piece> =
        ReplayOthers.stretchesOf(edges).flatMap { stretch ->
            val n = stretch.size
            val pieces = ArrayList<Piece>()
            var kept = 0
            while (kept < n) {
                val next = minOf(kept + step, n)
                pieces.add(
                    Piece(
                        from = stretch[kept].startPoint,
                        to = stretch[next - 1].endPoint,
                        start = stretch[kept].start,
                        end = stretch[next - 1].end,
                        bandFeet = stretch[next - 1].bandFeet,
                    )
                )
                kept = next
            }
            pieces
        }

    companion object {
        private const val PREFIX_A = "a"
        private const val PREFIX_B = "b"

        /** How far back from the cursor the others are drawn. */
        const val TAIL_MS = 20 * 60_000L

        /**
         * Whether a feature from [start] to [end] shows at [at], all in the same time base: only when it lies wholly
         * within the [TAIL_MS] up to [at]. A sighting starts and ends at its time.
         */
        fun shows(start: Long, end: Long, at: Long): Boolean = start >= at - TAIL_MS && end <= at

        /** The UTC hour of [cursor], the one before and the one after, as far as they overlap [day]. */
        fun window(cursor: Long, day: ReplayDay): Window {
            val hour = ReplayLoad.hourOf(cursor)
            return Window(
                from = maxOf(hour - ReplayLoad.HOUR_MS, ReplayLoad.hourOf(day.start)),
                until = minOf(hour + 2 * ReplayLoad.HOUR_MS, ReplayLoad.hourOf(day.end - 1) + ReplayLoad.HOUR_MS),
            )
        }

        /** Index of the first of [items], ascending by [time], at or after [at]. */
        private inline fun <T> firstAtOrAfter(items: List<T>, at: Long, time: (T) -> Long): Int {
            var low = 0
            var high = items.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (time(items[mid]) < at) low = mid + 1 else high = mid
            }
            return low
        }

        private fun <T> List<T>.between(from: Int, until: Int): List<T> = if (from >= until) emptyList() else subList(from, until).toList()
    }
}

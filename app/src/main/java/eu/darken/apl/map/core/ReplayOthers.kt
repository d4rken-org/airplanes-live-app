package eu.darken.apl.map.core

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.api.TrailPoint
import java.time.LocalDate
import kotlin.math.ceil

/**
 * The trails of every aircraft of a replay session on one local day, as lines and dots for the map's layers that
 * draw the aircraft besides the highlighted one: no cursor, no past and future. Each aircraft's part is kept until
 * its timeline or the day changes, and within it each UTC hour's lines and dots until what the hour holds changes, so
 * a page that adds an hour only builds that hour. Not thread safe.
 */
class ReplayOthers(private val edgeLimit: Int = EDGE_LIMIT) {

    /** An edge, or a reception gap when [gap]; [id] is stable per aircraft, UTC hour of its start and index in that hour. */
    class Line(
        val id: String,
        val hex: AircraftHex,
        /** The middle of the altitude band it is coloured by, null for a gap and where the altitude is unknown. */
        val bandFeet: Double?,
        val gap: Boolean,
        val latitudes: DoubleArray,
        val longitudes: DoubleArray,
    )

    class Dot(val id: String, val hex: AircraftHex, val latitude: Double, val longitude: Double, val altitudeFeet: Double?)

    /** What [hex] adds to the UTC [hour] starting then; the same instance as long as that hour's data and the step stay. */
    class HourPart internal constructor(
        val hex: AircraftHex,
        val hour: Long,
        internal val key: HourKey,
        val lines: List<Line>,
        val dots: List<Dot>,
    )

    /** What [hex] adds to a day; the same instance as long as the aircraft's data and [step] stay. */
    class Part internal constructor(
        val hex: AircraftHex,
        internal val timeline: HistoryTimeline,
        internal val date: LocalDate,
        internal val step: Int,
        /** Ascending by hour. */
        val hours: List<HourPart>,
    ) {
        val lines: List<Line> = hours.flatMap { it.lines }
        val dots: List<Dot> = hours.flatMap { it.dots }
    }

    /** With [reducedDetail] each stretch and gap keeps only some of its points, and no sightings are drawn. */
    class Drawing(val date: LocalDate, val parts: List<Part>, val reducedDetail: Boolean)

    /** What an hour's lines and dots are made of: [edges] are the day's edges at step 1, else thinned [Piece]s. */
    internal data class HourKey(
        val step: Int,
        val edges: List<Any>,
        val gaps: List<TrailGap>,
        val sightings: List<TrailPoint>,
    )

    /** An edge of a thinned stretch, from one kept point to the next. */
    private data class Piece(val from: TrailPoint, val to: TrailPoint, val start: Long, val bandFeet: Double?)

    private val parts = HashMap<AircraftHex, Part>()

    fun build(tracks: Map<AircraftHex, HistoryTimeline>, date: LocalDate): Drawing {
        val step = step(tracks.values, date, edgeLimit)
        parts.keys.retainAll(tracks.keys)
        val built = tracks.map { (hex, timeline) ->
            val previous = parts[hex]
            previous?.takeIf { it.timeline === timeline && it.date == date && it.step == step }
                ?: partOf(hex, timeline, date, step, previous?.takeIf { it.date == date }).also { parts[hex] = it }
        }
        return Drawing(date, built, reducedDetail = step > 1)
    }

    /** Drops every kept part. */
    fun clear() = parts.clear()

    private fun partOf(hex: AircraftHex, timeline: HistoryTimeline, date: LocalDate, step: Int, previous: Part?): Part {
        val day = timeline.day(date)
        val edges = LinkedHashMap<Long, MutableList<Any>>()
        if (step == 1) {
            day.edges.forEach { edges.getOrPut(ReplayLoad.hourOf(it.start)) { ArrayList() }.add(it) }
        } else {
            stretchesOf(day.edges).forEach { stretch ->
                // Points 0..n of a stretch of n edges, point i ends edge i - 1; its ends are always kept
                val n = stretch.size
                var kept = 0
                while (kept < n) {
                    val next = minOf(kept + step, n)
                    val piece = Piece(stretch[kept].startPoint, stretch[next - 1].endPoint, stretch[kept].start, stretch[next - 1].bandFeet)
                    edges.getOrPut(ReplayLoad.hourOf(piece.start)) { ArrayList() }.add(piece)
                    kept = next
                }
            }
        }
        val gaps = day.gaps.groupBy { ReplayLoad.hourOf(it.from.observedAt) }
        val sightings = if (step == 1) day.sightings.groupBy { ReplayLoad.hourOf(it.observedAt) } else emptyMap()
        val kept = previous?.hours?.associateBy { it.hour }.orEmpty()
        val hours = (edges.keys + gaps.keys + sightings.keys).sorted().map { hour ->
            val key = HourKey(step, edges[hour].orEmpty(), gaps[hour].orEmpty(), sightings[hour].orEmpty())
            kept[hour]?.takeIf { it.key == key } ?: hourPartOf(hex, hour, key)
        }
        return Part(hex, timeline, date, step, hours)
    }

    private fun hourPartOf(hex: AircraftHex, hour: Long, key: HourKey): HourPart {
        val ids = Ids(hex, hour)
        val lines = ArrayList<Line>(key.edges.size + key.gaps.size)
        fun edge(from: TrailPoint, to: TrailPoint, bandFeet: Double?) {
            lines.add(
                Line(
                    id = ids.next(KIND_EDGE),
                    hex = hex,
                    bandFeet = bandFeet,
                    gap = false,
                    latitudes = doubleArrayOf(from.latitude, to.latitude),
                    longitudes = doubleArrayOf(from.longitude, to.longitude),
                )
            )
        }
        key.edges.forEach { item ->
            when (item) {
                is HistoryTimeline.Edge -> edge(item.startPoint, item.endPoint, item.bandFeet)
                is Piece -> edge(item.from, item.to, item.bandFeet)
            }
        }
        key.gaps.forEach { gap ->
            val path = thinned(gap.path(), key.step)
            lines.add(
                Line(
                    id = ids.next(KIND_GAP),
                    hex = hex,
                    bandFeet = null,
                    gap = true,
                    latitudes = DoubleArray(path.size) { path[it].first },
                    longitudes = DoubleArray(path.size) { path[it].second },
                )
            )
        }
        val dots = key.sightings.map { Dot(ids.next(KIND_DOT), hex, it.latitude, it.longitude, it.altitudeFeet) }
        return HourPart(hex, hour, key, lines, dots)
    }

    /** Numbers each kind within one UTC hour, in the order the day lists them. */
    private class Ids(private val hex: AircraftHex, private val hour: Long) {
        private val counts = HashMap<String, Int>()

        fun next(kind: String): String {
            val index = counts[kind] ?: 0
            counts[kind] = index + 1
            return "$hex/$kind/$hour/$index"
        }
    }

    companion object {
        /** Features of a day (edges, sightings and gap points) above which the others are thinned; tuned on devices. */
        const val EDGE_LIMIT = 60_000

        private const val KIND_EDGE = "e"
        private const val KIND_GAP = "g"
        private const val KIND_DOT = "d"

        /**
         * Every how many points of a stretch or gap are drawn: 1 while the edges, sightings and gap points of all
         * [timelines] on [date] stay within [limit], else enough fewer to come close to it. Counted before anything
         * is built.
         */
        fun step(timelines: Collection<HistoryTimeline>, date: LocalDate, limit: Int = EDGE_LIMIT): Int {
            val features = timelines.sumOf { timeline ->
                val day = timeline.day(date)
                day.edges.size.toLong() + day.sightings.size + day.gaps.sumOf { it.pathSize().toLong() }
            }
            return if (features <= limit) 1 else ceil(features.toDouble() / limit).toInt()
        }

        /** Every [step]-th of [path], its ends always. */
        private fun <T> thinned(path: List<T>, step: Int): List<T> {
            if (step <= 1 || path.size <= 2) return path
            return path.filterIndexed { index, _ -> index % step == 0 || index == path.lastIndex }
        }

        /** Runs of edges that each start where the one before ended. */
        private fun stretchesOf(edges: List<HistoryTimeline.Edge>): List<List<HistoryTimeline.Edge>> {
            val stretches = mutableListOf<List<HistoryTimeline.Edge>>()
            var start = 0
            for (i in 1..edges.size) {
                if (i == edges.size || edges[i].start != edges[i - 1].end) {
                    if (i > start) stretches.add(edges.subList(start, i))
                    start = i
                }
            }
            return stretches
        }
    }
}

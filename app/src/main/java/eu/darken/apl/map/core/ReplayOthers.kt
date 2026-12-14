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
class ReplayOthers(private val edgeLimit: Int = EDGE_LIMIT, private val lineLimit: Int = LINE_LIMIT) {

    /**
     * Edges of one UTC hour that each start where the one before ended, in one band unless [Policy.oneColour], or a
     * reception gap when [gap]; [id] is stable per aircraft, UTC hour of its start and index in that hour.
     */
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

    /** What [hex] adds to the UTC [hour] starting then; the same instance as long as that hour's data and the policy stay. */
    class HourPart internal constructor(
        val hex: AircraftHex,
        val hour: Long,
        internal val key: HourKey,
        val lines: List<Line>,
        val dots: List<Dot>,
    )

    /** What [hex] adds to a day; the same instance as long as the aircraft's data and [policy] stay. */
    class Part internal constructor(
        val hex: AircraftHex,
        internal val timeline: HistoryTimeline,
        internal val date: LocalDate,
        internal val policy: Policy,
        /** Ascending by hour. */
        val hours: List<HourPart>,
    ) {
        val lines: List<Line> = hours.flatMap { it.lines }
        val dots: List<Dot> = hours.flatMap { it.dots }
    }

    /**
     * How a day's aircraft are drawn: every [step]-th point of each stretch and gap, and no sightings above 1. With
     * [oneColour] a line runs on across band changes, coloured by the band most of its edges or pieces carry.
     */
    data class Policy(val step: Int, val oneColour: Boolean)

    /** With [reducedDetail] each stretch and gap keeps only some of its points, and no sightings are drawn. */
    class Drawing(val date: LocalDate, val parts: List<Part>, val policy: Policy) {
        val reducedDetail: Boolean get() = policy.step > 1
    }

    /** What an hour's lines and dots are made of: [edges] are the day's edges at step 1, else thinned [Piece]s. */
    internal data class HourKey(
        val policy: Policy,
        val edges: List<Any>,
        val gaps: List<TrailGap>,
        val sightings: List<TrailPoint>,
    )

    /** An edge of a thinned stretch, from one kept point to the next. */
    private data class Piece(val from: TrailPoint, val to: TrailPoint, val start: Long, val end: Long, val bandFeet: Double?)

    private val parts = HashMap<AircraftHex, Part>()

    fun build(tracks: Map<AircraftHex, HistoryTimeline>, date: LocalDate): Drawing {
        val policy = policy(tracks.values, date, edgeLimit, lineLimit)
        parts.keys.retainAll(tracks.keys)
        val built = tracks.map { (hex, timeline) ->
            val previous = parts[hex]
            previous?.takeIf { it.timeline === timeline && it.date == date && it.policy == policy }
                ?: partOf(hex, timeline, date, policy, previous?.takeIf { it.date == date }).also { parts[hex] = it }
        }
        return Drawing(date, built, policy)
    }

    /** Drops every kept part. */
    fun clear() = parts.clear()

    private fun partOf(hex: AircraftHex, timeline: HistoryTimeline, date: LocalDate, policy: Policy, previous: Part?): Part {
        val step = policy.step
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
                    val piece = Piece(
                        from = stretch[kept].startPoint,
                        to = stretch[next - 1].endPoint,
                        start = stretch[kept].start,
                        end = stretch[next - 1].end,
                        bandFeet = stretch[next - 1].bandFeet,
                    )
                    edges.getOrPut(ReplayLoad.hourOf(piece.start)) { ArrayList() }.add(piece)
                    kept = next
                }
            }
        }
        val gaps = day.gaps.groupBy { ReplayLoad.hourOf(it.from.observedAt) }
        val sightings = if (step == 1) day.sightings.groupBy { ReplayLoad.hourOf(it.observedAt) } else emptyMap()
        val kept = previous?.hours?.associateBy { it.hour }.orEmpty()
        val hours = (edges.keys + gaps.keys + sightings.keys).sorted().map { hour ->
            val key = HourKey(policy, edges[hour].orEmpty(), gaps[hour].orEmpty(), sightings[hour].orEmpty())
            kept[hour]?.takeIf { it.key == key } ?: hourPartOf(hex, hour, key)
        }
        return Part(hex, timeline, date, policy, hours)
    }

    private fun hourPartOf(hex: AircraftHex, hour: Long, key: HourKey): HourPart {
        val ids = Ids(hex, hour)
        val oneColour = key.policy.oneColour
        val lines = ArrayList<Line>()
        val items = ArrayList<Any>()
        fun flush() {
            if (items.isEmpty()) return
            val latitudes = DoubleArray(items.size + 1)
            val longitudes = DoubleArray(items.size + 1)
            val first = fromOf(items[0])
            latitudes[0] = first.latitude
            longitudes[0] = first.longitude
            items.forEachIndexed { index, item ->
                val to = toOf(item)
                latitudes[index + 1] = to.latitude
                longitudes[index + 1] = to.longitude
            }
            lines.add(
                Line(
                    id = ids.next(KIND_EDGE),
                    hex = hex,
                    bandFeet = if (oneColour) mostCommonBand(items) else bandOf(items[0]),
                    gap = false,
                    latitudes = latitudes,
                    longitudes = longitudes,
                )
            )
            items.clear()
        }
        key.edges.forEach { item ->
            val last = items.lastOrNull()
            if (last != null && !continues(endOf(last), bandOf(last), startOf(item), bandOf(item), oneColour)) flush()
            items.add(item)
        }
        flush()
        key.gaps.forEach { gap ->
            val path = thinned(gap.path(), key.policy.step)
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

        /** Lines of a day at full detail above which each line keeps one colour, see [Policy.oneColour]. */
        const val LINE_LIMIT = 6_000

        private const val KIND_EDGE = "e"
        private const val KIND_GAP = "g"
        private const val KIND_DOT = "d"

        /**
         * How the others of [timelines] are drawn on [date], see [step] and [lineCount]. Counted before anything is
         * built. With a [window] for [ReplayTail], which never draws in one colour.
         */
        fun policy(
            timelines: Collection<HistoryTimeline>,
            date: LocalDate,
            edgeLimit: Int = EDGE_LIMIT,
            lineLimit: Int = LINE_LIMIT,
            window: ReplayTail.Window? = null,
        ): Policy = if (window == null) {
            Policy(step = step(timelines, date, edgeLimit), oneColour = lineCount(timelines, date, lineLimit) > lineLimit)
        } else {
            Policy(step = step(timelines, date, edgeLimit, window), oneColour = false)
        }

        /**
         * Every how many points of a stretch or gap are drawn: 1 while the edges, sightings and gap points of all
         * [timelines] on [date] stay within [limit], else enough fewer to come close to it. With a [window] only
         * those starting in its hours count. Counted before anything is built.
         */
        fun step(timelines: Collection<HistoryTimeline>, date: LocalDate, limit: Int = EDGE_LIMIT, window: ReplayTail.Window? = null): Int {
            val features = timelines.sumOf { timeline ->
                val day = timeline.day(date)
                if (window == null) {
                    day.edges.size.toLong() + day.sightings.size + day.gaps.sumOf { it.pathSize().toLong() }
                } else {
                    day.edges.count { it.start in window }.toLong() +
                        day.sightings.count { it.observedAt in window } +
                        day.gaps.sumOf { if (maxOf(it.from.observedAt, day.start) in window) it.pathSize().toLong() else 0L }
                }
            }
            return if (features <= limit) 1 else ceil(features.toDouble() / limit).toInt()
        }

        /**
         * The lines [build] makes of [timelines] on [date] at step 1 and without [Policy.oneColour]. Counting stops
         * once it is above [limit], so a larger count only means more than [limit].
         */
        internal fun lineCount(timelines: Collection<HistoryTimeline>, date: LocalDate, limit: Int = Int.MAX_VALUE): Int {
            var count = 0
            for (timeline in timelines) {
                val day = timeline.day(date)
                count += day.gaps.size
                var last: HistoryTimeline.Edge? = null
                var lastBand: Double? = null
                for (edge in day.edges) {
                    if (count > limit) return count
                    val band = edge.bandFeet
                    val joins = last != null &&
                        ReplayLoad.hourOf(last.start) == ReplayLoad.hourOf(edge.start) &&
                        continues(last.end, lastBand, edge.start, band, oneColour = false)
                    if (!joins) count++
                    last = edge
                    lastBand = band
                }
                if (count > limit) return count
            }
            return count
        }

        /** Whether an edge or piece from [start] in [band] runs on from one that ended at [end] in [lastBand]. */
        private fun continues(end: Long, lastBand: Double?, start: Long, band: Double?, oneColour: Boolean) =
            start == end && (oneColour || band == lastBand)

        /** Of a run's edges or pieces, the band most of them carry; on a tie the one that came first. */
        private fun mostCommonBand(items: List<Any>): Double? {
            val counts = LinkedHashMap<Double?, Int>()
            items.forEach { item ->
                val band = bandOf(item)
                counts[band] = (counts[band] ?: 0) + 1
            }
            var best: Double? = null
            var bestCount = 0
            for ((band, count) in counts) {
                if (count > bestCount) {
                    best = band
                    bestCount = count
                }
            }
            return best
        }

        private fun startOf(item: Any): Long = when (item) {
            is HistoryTimeline.Edge -> item.start
            is Piece -> item.start
            else -> error("Not an edge: $item")
        }

        private fun endOf(item: Any): Long = when (item) {
            is HistoryTimeline.Edge -> item.end
            is Piece -> item.end
            else -> error("Not an edge: $item")
        }

        private fun bandOf(item: Any): Double? = when (item) {
            is HistoryTimeline.Edge -> item.bandFeet
            is Piece -> item.bandFeet
            else -> error("Not an edge: $item")
        }

        private fun fromOf(item: Any): TrailPoint = when (item) {
            is HistoryTimeline.Edge -> item.startPoint
            is Piece -> item.from
            else -> error("Not an edge: $item")
        }

        private fun toOf(item: Any): TrailPoint = when (item) {
            is HistoryTimeline.Edge -> item.endPoint
            is Piece -> item.to
            else -> error("Not an edge: $item")
        }

        /** Every [step]-th of [path], its ends always. */
        internal fun <T> thinned(path: List<T>, step: Int): List<T> {
            if (step <= 1 || path.size <= 2) return path
            return path.filterIndexed { index, _ -> index % step == 0 || index == path.lastIndex }
        }

        /** Runs of edges that each start where the one before ended. */
        internal fun stretchesOf(edges: List<HistoryTimeline.Edge>): List<List<HistoryTimeline.Edge>> {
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

package eu.darken.apl.map.core

import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One aircraft's [track] laid out in [zone]'s local days. Times are epoch ms; only `[from, until)`
 * of the track and the bounds of each of its segments count, its neighbours outside them just shape the
 * edges that cross a bound.
 */
class HistoryTimeline(
    val track: AircraftHistoryTracks.Track,
    val zone: ZoneId,
) {

    /**
     * The straight line between two consecutive kept points [a] and [b], cut to [start]..[end]. Its
     * colour comes from [b], like the live trail's.
     */
    /** [aSynthetic] and [bSynthetic] where that end is a computed circle crossing, not an observed position. */
    data class Edge(
        val a: TrailPoint,
        val b: TrailPoint,
        val start: Long,
        val end: Long,
        val aSynthetic: Boolean = false,
        val bSynthetic: Boolean = false,
    ) {
        val startPoint: TrailPoint get() = pointAt(start)
        val endPoint: TrailPoint get() = pointAt(end)

        /** The middle of [b]'s altitude band, null where its altitude is unknown. */
        val bandFeet: Double? get() = b.altitudeFeet?.let { (floor(it / ALTITUDE_BAND_FEET) + 0.5) * ALTITUDE_BAND_FEET }

        fun pointAt(time: Long): TrailPoint {
            if (time == a.observedAt) return a
            if (time == b.observedAt) return b
            val f = ((time - a.observedAt).toDouble() / (b.observedAt - a.observedAt)).coerceIn(0.0, 1.0)
            val dLon = normalize(b.longitude - a.longitude)
            val altitude = if (a.altitudeFeet != null && b.altitudeFeet != null) {
                a.altitudeFeet + (b.altitudeFeet - a.altitudeFeet) * f
            } else {
                null
            }
            return TrailPoint(
                latitude = a.latitude + (b.latitude - a.latitude) * f,
                longitude = normalize(a.longitude + dLon * f),
                altitudeFeet = altitude,
                observedAt = time,
                onGround = a.onGround?.takeIf { it == b.onGround },
            )
        }
    }

    /** Positions without a gap from [start] to [end], labelled with the callsign it mostly carried. */
    data class Stretch(val start: Long, val end: Long, val callsign: String?)

    data class Span(val start: Long, val end: Long, val kind: SpanKind)

    /** Drawn in this order, later kinds over earlier ones. */
    enum class SpanKind {
        /** Some minutes of the hour were not recorded. */
        PARTIAL,

        /** Nothing of the hour was recorded. */
        NOT_RECORDED,

        /** The hour is not loaded yet, see [Day.spansWith]. */
        NOT_LOADED,

        /** Recorded, but dropped on this device to stay within the point cap. */
        OMITTED,

        /** Before the kept days or after the time loaded. */
        OUTSIDE,
    }

    /** A local [day], or a [slice] of the timeline, whose [date] is the local day it starts on. */
    data class Day(
        val date: LocalDate,
        /** The whole local day, 23 or 25 hours long on clock changes; a [slice]'s range. */
        val start: Long,
        val end: Long,
        val edges: List<Edge>,
        /** Single sightings, nothing joins them to a line. */
        val sightings: List<TrailPoint>,
        val stretches: List<Stretch>,
        val spans: List<Span>,
        /** Uncut and with their own times, they are only drawn: playback and positions skip them. */
        val gaps: List<TrailGap> = emptyList(),
    ) {
        val isEmpty: Boolean get() = stretches.isEmpty() && sightings.isEmpty()

        /** The start of the first stretch or sighting, null without any. */
        val firstStart: Long? get() = listOfNotNull(stretches.firstOrNull()?.start, sightings.firstOrNull()?.observedAt).minOrNull()

        /** [spans] and the hours [load] has not loaded yet, in drawing order. */
        fun spansWith(load: ReplayLoad): List<Span> {
            val notLoaded = load.notLoaded(start, end).map { (s, e) -> Span(s, e, SpanKind.NOT_LOADED) }
            return if (notLoaded.isEmpty()) spans else (spans + notLoaded).sortedBy { it.kind }
        }

        /** The edge under [cursor] in two pieces, the flown one first. Empty where no edge is cut by it. */
        fun cursorPieces(cursor: Long): List<CursorPiece> {
            val edge = edges.getOrNull(firstEndingAfter(cursor))?.takeIf { it.start < cursor } ?: return emptyList()
            val split = edge.pointAt(cursor)
            return listOf(
                CursorPiece(edge.startPoint, split, edge.bandFeet, done = true),
                CursorPiece(split, edge.endPoint, edge.bandFeet, done = false),
            )
        }

        /** By index into [edges], [sightings] and [gaps]: what moving the cursor from [from] on to [to] went past. */
        fun passed(from: Long, to: Long): Passed = Passed(
            edgesDone = (firstEndingAfter(from) until firstEndingAfter(to)).toList(),
            edgeEntered = firstEndingAfter(to).takeIf { index ->
                edges.getOrNull(index)?.let { it.start >= from && it.start < to } == true
            },
            sightings = sightings.indices.filter { sightings[it].observedAt in (from + 1)..to },
            gaps = gaps.indices.filter { gaps[it].to.observedAt in (from + 1)..to },
        )

        private fun firstEndingAfter(time: Long): Int = -edges.binarySearch { if (it.end <= time) -1 else 1 } - 1
    }

    data class CursorPiece(val from: TrailPoint, val to: TrailPoint, val bandFeet: Double?, val done: Boolean)

    /** [edgeEntered] is cut by the new cursor, [edgesDone] ended by it. */
    data class Passed(val edgesDone: List<Int>, val edgeEntered: Int?, val sightings: List<Int>, val gaps: List<Int>)

    data class Position(
        val point: TrailPoint,
        /** Null for a single sighting, which has no direction. */
        val trackDegrees: Float?,
        /** Estimated from the two kept points around it. */
        val speedKnots: Int?,
    )

    /**
     * Where playback is after a step; [holdMs] of real time to rest on a single sighting. While [buffering]
     * it waits at [cursor] for [blockingHour] to load.
     */
    data class Step(
        val cursor: Long,
        val playing: Boolean,
        val holdMs: Long = 0,
        val buffering: Boolean = false,
        val blockingHour: Long? = null,
    )

    private val from = track.from
    private val until = track.until

    /** A sighting and when it shows. */
    private class Shown(val point: TrailPoint, val from: Long, val until: Long)

    private val edges: List<Edge>
    private val sightings: List<TrailPoint>
    private val shown: List<Shown>
    private val stretches: List<Stretch>
    private val gaps: List<TrailGap>

    init {
        val edges = mutableListOf<Edge>()
        val shown = mutableListOf<Shown>()
        val stretches = mutableListOf<Stretch>()
        val gaps = mutableListOf<TrailGap>()
        // Nothing joins one segment to the next: no edge, stretch or gap crosses between them
        track.segments.forEach { segment ->
            val bounds = segment.bounds
            val lo = maxOf(from, bounds?.start ?: Long.MIN_VALUE)
            val hi = minOf(until, bounds?.end ?: Long.MAX_VALUE)
            var component = mutableListOf<AircraftHistoryTracks.HistoryPoint>()
            fun flush() {
                if (component.size == 1) {
                    val single = component.single()
                    val time = single.observedAt
                    val inside = time in from until until && (bounds == null || time in bounds.start..bounds.end)
                    if (single.provenance == AircraftHistoryTracks.Provenance.OBSERVED && inside) {
                        shown += if (bounds == null) {
                            Shown(single.point, time - SIGHTING_SHOW_MS, time + SIGHTING_SHOW_MS)
                        } else {
                            Shown(single.point, maxOf(time - SIGHTING_SHOW_MS, bounds.start), minOf(time + SIGHTING_SHOW_MS, bounds.end))
                        }
                    }
                } else if (component.size > 1) {
                    val start = component.first().observedAt.coerceAtLeast(lo)
                    val end = component.last().observedAt.coerceAtMost(hi)
                    if (end > start) stretches.add(Stretch(start, end, callsignOver(start, end)))
                }
                component = mutableListOf()
            }
            segment.points.forEach { current ->
                val point = current.point
                val last = component.lastOrNull()
                val previous = last?.point
                if (previous != null && point.observedAt - previous.observedAt > track.maxGapMs) flush()
                if (previous != null && point.observedAt > previous.observedAt && point.observedAt - previous.observedAt <= track.maxGapMs) {
                    val start = previous.observedAt.coerceAtLeast(lo)
                    val end = point.observedAt.coerceAtMost(hi)
                    if (end > start) {
                        edges.add(
                            Edge(
                                a = previous,
                                b = point,
                                start = start,
                                end = end,
                                aSynthetic = last?.synthetic == true,
                                bSynthetic = current.synthetic,
                            )
                        )
                    }
                }
                if (previous == null || point.observedAt != previous.observedAt) component.add(current)
            }
            flush()
            gaps += TrailGaps.find(firstPerTime(segment.points), track.maxGapMs) { gap ->
                callsignsAgreeAcross(gap.from.observedAt, gap.to.observedAt)
            }.filter { it.to.observedAt > lo && it.from.observedAt < hi }
        }
        if (track.segments.size > 1) {
            edges.sortBy { it.start }
            shown.sortBy { it.point.observedAt }
            stretches.sortBy { it.start }
            gaps.sortBy { it.from.observedAt }
        }
        this.edges = edges
        this.shown = shown
        this.sightings = shown.map { it.point }
        this.stretches = stretches
        this.gaps = gaps
    }

    /** Every local day `[from, until)` touches, oldest first. */
    val days: List<LocalDate> = if (until <= from) {
        emptyList()
    } else {
        val first = localDate(from)
        val last = localDate(until - 1)
        generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    }

    private val dayCache = mutableMapOf<LocalDate, Day>()

    @Synchronized
    fun day(date: LocalDate): Day = dayCache.getOrPut(date) {
        build(date, date.atStartOfDay(zone).toInstant().toEpochMilli(), date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }

    // By access, the least recently used goes first
    private val sliceCache = object : LinkedHashMap<Pair<Long, Long>, Day>(SLICE_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Long, Long>, Day>?): Boolean = size > SLICE_CACHE_SIZE
    }

    /** `[start, end)` laid out like a [day], also across midnight. The same object again for the same range while kept. */
    @Synchronized
    fun slice(start: Long, end: Long): Day = sliceCache.getOrPut(start to end) { build(localDate(start), start, end) }

    private fun build(date: LocalDate, start: Long, end: Long): Day {
        val dayEdges = edges.mapNotNull { edge ->
            val s = maxOf(edge.start, start)
            val e = minOf(edge.end, end)
            if (e > s) edge.copy(start = s, end = e) else null
        }
        val daySightings = sightings.filter { it.observedAt in start until end }
        val dayStretches = stretches.mapNotNull { stretch ->
            val s = maxOf(stretch.start, start)
            val e = minOf(stretch.end, end)
            if (e > s) stretch.copy(start = s, end = e) else null
        }
        val dayGaps = gaps.filter { it.to.observedAt > start && it.from.observedAt < end }
        return Day(date, start, end, dayEdges, daySightings, dayStretches, spans(start, end), dayGaps)
    }

    /** What of `[start, end)` was not recorded, dropped or lies outside the track, in drawing order. */
    internal fun spans(start: Long, end: Long): List<Span> = buildList {
        fun add(s: Long, e: Long, kind: SpanKind) {
            val cs = maxOf(s, start)
            val ce = minOf(e, end)
            if (ce > cs) add(Span(cs, ce, kind))
        }
        track.hours.forEach { hour ->
            val kind = when (hour.coverage) {
                HistoryHourStatus.COVERAGE_NONE -> SpanKind.NOT_RECORDED
                HistoryHourStatus.COVERAGE_PARTIAL -> SpanKind.PARTIAL
                else -> return@forEach
            }
            add(maxOf(hour.hour, from), minOf(hour.hour + HOUR_MS, until), kind)
        }
        track.omittedUntil?.let { add(from, it, SpanKind.OMITTED) }
        add(start, from, SpanKind.OUTSIDE)
        add(until, end, SpanKind.OUTSIDE)
    }.sortedBy { it.kind }

    fun localDate(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

    /** The start of the newest stretch or sighting, null without any. */
    fun latestStart(): Long? = maxOfOrNull(stretches.lastOrNull()?.start, sightings.lastOrNull()?.observedAt)

    /**
     * The first time in `[from, until)` with a position, else the edge end or sighting closest to the window, the
     * earlier of two as close. Null without any. Never the track's `until`, where its last edge can end: that can be
     * a midnight, the start of a day not in [days].
     */
    fun replayTimeFor(from: Long, until: Long): Long? {
        val inWindow = minOfOrNull(
            edges.firstOrNull { it.start < until && it.end >= from }?.let { maxOf(it.start, from) },
            sightings.firstOrNull { it.observedAt in from until until }?.observedAt,
        )
        val time = inWindow ?: (edges.flatMap { listOf(it.start, it.end) } + sightings.map { it.observedAt })
            .sorted()
            .minByOrNull { if (it < from) from - it else it - (until - 1) }
        return time?.coerceAtMost(this.until - 1)
    }

    fun callsignAt(time: Long): String? = track.runs
        .lastOrNull { it.kind == HistoryRunSpan.KIND_CALLSIGN && time in it.startAt..it.lastSeenAt }
        ?.value?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Null where the aircraft was not seen; a sighting shows for [SIGHTING_SHOW_MS] around its time, within
     * its segment's bounds.
     */
    fun positionAt(time: Long): Position? {
        edgeAt(time)?.let { edge ->
            val seconds = (edge.b.observedAt - edge.a.observedAt) / 1000.0
            return Position(
                point = edge.pointAt(time),
                trackDegrees = bearing(edge.a, edge.b),
                speedKnots = (distanceNm(edge.a, edge.b) / seconds * 3600).roundToInt().takeIf { seconds > 0 },
            )
        }
        val sighting = shown.filter { time in it.from..it.until }
            .minByOrNull { abs(it.point.observedAt - time) }
            ?.point
            ?: return null
        return Position(point = sighting, trackDegrees = null, speedKnots = null)
    }

    /**
     * [positionAt] as far as observed positions tell it, for the aircraft's details: null between two computed circle
     * crossings, without track and speed where one end of the edge is one.
     */
    fun detailsPositionAt(time: Long): Position? {
        edgeAt(time)?.let { edge ->
            if (edge.aSynthetic && edge.bSynthetic) return null
            if (edge.aSynthetic || edge.bSynthetic) return Position(edge.pointAt(time), trackDegrees = null, speedKnots = null)
        }
        return positionAt(time)
    }

    /** [hex] drawn where [positionAt] places it, null where it was not seen. */
    fun planeAt(hex: String, time: Long): MapPlane? = positionAt(time)?.let { position ->
        MapPlane(
            hex = hex,
            latitude = position.point.latitude,
            longitude = position.point.longitude,
            trackDegrees = position.trackDegrees,
            altitudeFt = position.point.altitudeFeet?.roundToInt(),
            groundSpeedKnots = position.speedKnots,
            onGround = false,
            callsign = callsignAt(time),
            squawk = null,
            aircraftType = track.aircraftType,
            category = track.category,
            military = false,
            opacity = 1f,
            kind = track.kind ?: AircraftKind.UNKNOWN,
            bearingDegrees = position.trackDegrees,
            registration = track.registration,
        )
    }

    private fun edgeAt(time: Long): Edge? {
        var low = 0
        var high = edges.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val edge = edges[mid]
            when {
                time < edge.start -> high = mid - 1
                time > edge.end -> low = mid + 1
                else -> return edge
            }
        }
        return null
    }

    /**
     * Plays [day] on by [deltaMs] from [cursor]: gaps take no time, a single sighting on the way is
     * stopped at for [SIGHTING_HOLD_MS], and playback ends where the day's last positions end.
     */
    fun advance(day: Day, cursor: Long, deltaMs: Long): Step = layout(day).advance(cursor, deltaMs)

    /** Where Play starts: [cursor], or the day's first positions when nothing is left after it. */
    fun playFrom(day: Day, cursor: Long): Long = layout(day).playFrom(cursor)

    private fun layout(day: Day) = ReplayClock.Layout(listOf(day), day.start, day.end, ReplayLoad.COMPLETE)

    /** False where the known callsigns before [gapFrom] and after [gapTo] differ: two flights, not one dropping out of reception. */
    internal fun callsignsAgreeAcross(gapFrom: Long, gapTo: Long): Boolean {
        val before = callsignAt(gapFrom) ?: callsignOver(gapFrom - track.maxGapMs, gapFrom)
        val after = callsignAt(gapTo) ?: callsignOver(gapTo, gapTo + track.maxGapMs)
        return before == null || after == null || before == after
    }

    /** Of the callsign runs overlapping `[start, end]`, the one overlapping most. */
    internal fun callsignOver(start: Long, end: Long): String? = track.runs
        .filter { it.kind == HistoryRunSpan.KIND_CALLSIGN }
        .map { run -> run to (minOf(run.lastSeenAt, end) - maxOf(run.startAt, start)) }
        .filter { (_, overlap) -> overlap >= 0 }
        .maxByOrNull { (_, overlap) -> overlap }
        ?.first?.value?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val ALTITUDE_BAND_FEET = 2_000.0
        const val SIGHTING_SHOW_MS = 60_000L
        const val SIGHTING_HOLD_MS = 1_000L
        private const val SLICE_CACHE_SIZE = 4
        private const val HOUR_MS = 3_600_000L
        private const val EARTH_RADIUS_NM = 3_440.065

        /** Of points sharing a time only the first, like the edges keep. */
        private fun firstPerTime(points: List<AircraftHistoryTracks.HistoryPoint>): List<TrailPoint> =
            points.filterIndexed { i, point -> i == 0 || point.observedAt != points[i - 1].observedAt }.map { it.point }

        private fun maxOfOrNull(a: Long?, b: Long?): Long? = if (a == null) b else if (b == null) a else maxOf(a, b)
        private fun minOfOrNull(a: Long?, b: Long?): Long? = if (a == null) b else if (b == null) a else minOf(a, b)

        /** Into -180..180, so lines across the antimeridian take the short way. */
        internal fun normalize(longitude: Double): Double {
            var value = longitude
            while (value > 180.0) value -= 360.0
            while (value < -180.0) value += 360.0
            return value
        }

        private fun bearing(a: TrailPoint, b: TrailPoint): Float {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val dLon = Math.toRadians(normalize(b.longitude - a.longitude))
            val y = sin(dLon) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
            return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
        }

        internal fun distanceNm(a: TrailPoint, b: TrailPoint): Double {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val dLat = lat2 - lat1
            val dLon = Math.toRadians(normalize(b.longitude - a.longitude))
            val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
            return 2 * EARTH_RADIUS_NM * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}

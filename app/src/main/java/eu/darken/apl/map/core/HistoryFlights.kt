package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.server.api.TrailPoint

/**
 * A server flight leg's figures and graphs in its aircraft's [HistoryTimeline]. Times are epoch ms. Only owned observed
 * points count: observed, within `[from, until)` of the track and within their segment's bounds. Other points only
 * shape a graph's ends where the range cuts an edge.
 */
internal object HistoryFlights {

    const val SPEED_WINDOW_MS = 30_000L
    const val PAD_MS = 5 * 60_000L

    private const val METERS_PER_NM = 1_852.0
    private const val HOUR_MS = 3_600_000.0

    data class SpeedPiece(val from: Long, val to: Long, val knots: Double)

    sealed interface AltitudePiece {
        val from: Long
        val to: Long

        /** On the ground at 0. */
        data class Known(override val from: Long, override val to: Long, val fromFeet: Double, val toFeet: Double) : AltitudePiece

        data class Unknown(override val from: Long, override val to: Long) : AltitudePiece

        /** Between points more than maxGapMs apart. */
        data class Gap(override val from: Long, override val to: Long) : AltitudePiece
    }

    /** Ordered; nothing where no segment has points. */
    data class FlightSeries(
        val altitude: List<AltitudePiece>,
        val speed: List<SpeedPiece>,
        val maxAltitudeFeet: Double?,
        val minAltitudeFeet: Double?,
        val maxKnots: Double?,
    )

    /** A server flight leg's times, epoch ms; its [pointCount] observed points not reported on the ground. */
    data class LegBounds(val firstAt: Long, val lastAt: Long, val pointCount: Int, val ongoing: Boolean)

    /**
     * A leg's flight, drawn over `[rangeStart, rangeEnd]`: padded and within the session. Its figures come from its
     * members alone: the owned points from firstAt to lastAt not reported on the ground, one per time.
     */
    data class LegFlight(
        /** lastAt, or for an ongoing leg the newest owned point after it before the session's end. */
        val drawnEnd: Long,
        val rangeStart: Long,
        val rangeEnd: Long,
        val distanceMeters: Double?,
        val highestFeet: Double?,
        val fastestKnots: Double?,
        /** Per edge between members, none where no window qualifies. */
        val speeds: List<SpeedPiece>,
        val series: FlightSeries,
        val memberCount: Int,
        val firstMemberAt: Long?,
        val lastMemberAt: Long?,
        /** Points the cap dropped reach into the leg: omittedUntil at or after firstAt. */
        val capped: Boolean,
    )

    /**
     * A segment's points, of those sharing a time the first. It owns its observed ones within `[from, until)` and
     * within [bounds].
     */
    private class SegmentPoints(
        val points: List<HistoryPoint>,
        val bounds: AircraftHistoryTracks.Bounds?,
        private val from: Long,
        private val until: Long,
    ) {
        val lo = maxOf(from, bounds?.start ?: Long.MIN_VALUE)
        val hi = minOf(until, bounds?.end ?: Long.MAX_VALUE)

        fun owns(point: HistoryPoint): Boolean {
            val time = point.observedAt
            return point.provenance == Provenance.OBSERVED &&
                time >= from && time < until &&
                (bounds == null || time in bounds.start..bounds.end)
        }
    }

    /**
     * [leg]'s flight in [timeline] for a session `[from, until)`. Its graph also draws the points around the
     * members: a ground report at 0, a touch-and-go inside the leg too, any other point at its altitude.
     */
    fun legFlight(timeline: HistoryTimeline, leg: LegBounds, from: Long, until: Long): LegFlight {
        val track = timeline.track
        val maxGapMs = track.maxGapMs
        val segments = segmentPoints(track)
        val owned = segments.flatMap { segment -> segment.points.filter(segment::owns) }
            .map { it.point }
            .sortedBy { it.observedAt }
            .distinctBy { it.observedAt }
        val members = owned.filter { it.observedAt in leg.firstAt..leg.lastAt && it.onGround != true }

        // The server's answer can trail an ongoing flight's newest points
        val newest = if (leg.ongoing) owned.lastOrNull { it.observedAt < until }?.observedAt else null
        val drawnEnd = maxOf(leg.lastAt, newest ?: leg.lastAt)
        val rangeStart = maxOf(leg.firstAt - PAD_MS, from)
        val rangeEnd = minOf(drawnEnd + PAD_MS, until)

        val n = members.size
        val times = LongArray(n) { members[it].observedAt }
        val distances = cumulative(members)
        // A displaced position's jump there and back is not distance flown
        val flown = cumulative(members, skipFasterThan = TrailGaps.MAX_SPEED_KNOTS)
        val speeds = (0 until n - 1).mapNotNull { edge ->
            windowKnots(times, distances, 0, n, edge, maxGapMs)?.let { SpeedPiece(times[edge], times[edge + 1], it) }
        }
        val altitude = altitudePieces(segments, rangeStart, rangeEnd, maxGapMs) { s, i -> reportedFeet(segments[s].points[i].point) }
        val omittedUntil = track.omittedUntil
        return LegFlight(
            drawnEnd = drawnEnd,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            distanceMeters = if (n == 0) null else flown[n - 1] * METERS_PER_NM,
            highestFeet = members.mapNotNull { it.altitudeFeet }.maxOrNull(),
            fastestKnots = speeds.maxOfOrNull { it.knots },
            speeds = speeds,
            series = seriesOf(altitude, speeds, rangeStart, rangeEnd),
            memberCount = n,
            firstMemberAt = members.firstOrNull()?.observedAt,
            lastMemberAt = members.lastOrNull()?.observedAt,
            capped = omittedUntil != null && omittedUntil >= leg.firstAt,
        )
    }

    private fun segmentPoints(track: AircraftHistoryTracks.Track): List<SegmentPoints> = track.segments.map { segment ->
        val points = segment.points.filterIndexed { i, point -> i == 0 || point.observedAt != segment.points[i - 1].observedAt }
        SegmentPoints(points, segment.bounds, track.from, track.until)
    }

    private fun reportedFeet(point: TrailPoint): Double? = if (point.onGround == true) 0.0 else point.altitudeFeet

    /** Over `[start, end]`, each segment's point at [feet] of the segment's and the point's index. */
    private fun altitudePieces(
        segments: List<SegmentPoints>,
        start: Long,
        end: Long,
        maxGapMs: Long,
        feet: (segment: Int, index: Int) -> Double?,
    ): List<AltitudePiece> {
        val altitude = mutableListOf<AltitudePiece>()
        segments.forEachIndexed { segmentIndex, segment ->
            val lo = maxOf(segment.lo, start)
            val hi = minOf(segment.hi, end)
            val points = segment.points
            if (hi <= lo || points.size < 2) return@forEachIndexed
            var i = (points.binarySearch { if (it.observedAt <= lo) -1 else 1 }.let { -it - 1 } - 1).coerceAtLeast(0)
            while (i < points.lastIndex && points[i].observedAt < hi) {
                val a = points[i].observedAt
                val b = points[i + 1].observedAt
                val s = maxOf(a, lo)
                val e = minOf(b, hi)
                if (e > s) {
                    val fa = feet(segmentIndex, i)
                    val fb = feet(segmentIndex, i + 1)
                    val last = altitude.lastOrNull()
                    when {
                        b - a > maxGapMs -> altitude += AltitudePiece.Gap(s, e)
                        fa != null && fb != null -> altitude += AltitudePiece.Known(s, e, lerp(fa, fb, a, b, s), lerp(fa, fb, a, b, e))
                        last is AltitudePiece.Unknown && last.to == s -> altitude[altitude.lastIndex] = last.copy(to = e)
                        else -> altitude += AltitudePiece.Unknown(s, e)
                    }
                }
                i++
            }
        }
        return altitude
    }

    /** [altitude] with [speeds] clipped to `[start, end]`. */
    private fun seriesOf(altitude: List<AltitudePiece>, speeds: List<SpeedPiece>, start: Long, end: Long): FlightSeries {
        val speed = speeds.mapNotNull { piece ->
            val s = maxOf(piece.from, start)
            val e = minOf(piece.to, end)
            if (e > s) piece.copy(from = s, to = e) else null
        }
        val feet = altitude.filterIsInstance<AltitudePiece.Known>().flatMap { listOf(it.fromFeet, it.toFeet) }
        return FlightSeries(
            altitude = altitude,
            speed = speed,
            maxAltitudeFeet = feet.maxOrNull(),
            minAltitudeFeet = feet.minOrNull(),
            maxKnots = speed.maxOfOrNull { it.knots },
        )
    }

    /**
     * Knots over the shortest window of points in `[lo, hi)` around the edge from [edge] to the next that spans
     * [SPEED_WINDOW_MS], the earlier on a tie. A window never crosses more than [maxGapMs]; null where none fits
     * or the speed is above [TrailGaps.MAX_SPEED_KNOTS].
     *
     * Points at 0, 9, 19 and 39 s: the edge 9..19 takes 9..39 (30 s), not 0..39.
     */
    private fun windowKnots(times: LongArray, distances: DoubleArray, lo: Int, hi: Int, edge: Int, maxGapMs: Long): Double? {
        if (times[edge + 1] - times[edge] > maxGapMs) return null
        // The earliest end reaching the window from the edge's start, else the last point joined to it
        var r = edge + 1
        while (times[r] - times[edge] < SPEED_WINDOW_MS && r + 1 < hi && times[r + 1] - times[r] <= maxGapMs) r++
        var bestL = -1
        var bestR = -1
        var l = edge
        while (true) {
            while (r - 1 > edge && times[r - 1] - times[l] >= SPEED_WINDOW_MS) r--
            if (times[r] - times[l] >= SPEED_WINDOW_MS) {
                if (bestL < 0 || times[r] - times[l] <= times[bestR] - times[bestL]) {
                    bestL = l
                    bestR = r
                }
                // Starting earlier only makes it longer
                if (r == edge + 1) break
            }
            if (l == lo || times[l] - times[l - 1] > maxGapMs) break
            l--
        }
        if (bestL < 0) return null
        val knots = (distances[bestR] - distances[bestL]) / ((times[bestR] - times[bestL]) / HOUR_MS)
        return knots.takeIf { it <= TrailGaps.MAX_SPEED_KNOTS }
    }

    /**
     * Nautical miles from the first point to each, along them. An edge faster than [skipFasterThan] knots adds
     * nothing, nor does one without duration then.
     */
    private fun cumulative(points: List<TrailPoint>, skipFasterThan: Double? = null): DoubleArray {
        val sums = DoubleArray(points.size)
        for (i in 1 until points.size) {
            val nm = HistoryTimeline.distanceNm(points[i - 1], points[i])
            val ms = points[i].observedAt - points[i - 1].observedAt
            val skipped = skipFasterThan != null && (ms <= 0 || nm / (ms / HOUR_MS) > skipFasterThan)
            sums[i] = sums[i - 1] + if (skipped) 0.0 else nm
        }
        return sums
    }

    private fun lerp(fa: Double, fb: Double, a: Long, b: Long, time: Long): Double = when (time) {
        a -> fa
        b -> fb
        else -> fa + (fb - fa) * (time - a).toDouble() / (b - a)
    }
}

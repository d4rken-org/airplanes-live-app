package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.server.api.TrailPoint

/**
 * The flights of [timeline]'s aircraft and their figures. Times are epoch ms. Only owned observed points decide
 * anything: observed, within `[from, until)` of the track and within their segment's bounds. Other points only shape
 * a graph's ends where the range cuts an edge.
 */
internal class HistoryFlights(private val timeline: HistoryTimeline) {

    enum class PointClass { GROUND, AIRBORNE, UNKNOWN }

    sealed interface FlightEnd {
        /** The take-off's first airborne point, the landing's last. */
        data class Seen(val time: Long) : FlightEnd

        data object NotSeen : FlightEnd

        /** The flight runs into [hour], which is not loaded. */
        data class Cut(val hour: Long) : FlightEnd

        /** Points before the flight were dropped to stay within the point cap. */
        data object Capped : FlightEnd
    }

    data class SpeedPiece(val from: Long, val to: Long, val knots: Double)

    /**
     * From its first point, [start], to its last, [end]: its airborne points and the unknown ones between, before and
     * after them. Only the airborne ones give its distance and its seen take-off and landing.
     */
    data class Flight(
        val start: Long,
        val end: Long,
        val takeOff: FlightEnd,
        val landing: FlightEnd,
        val airborneMs: Long?,
        val distanceMeters: Double?,
        val highestFeet: Double?,
        val fastestKnots: Double?,
        /** Per edge inside the flight, none where no window qualifies. */
        val speeds: List<SpeedPiece>,
    ) {
        val complete: Boolean
            get() = listOf(takeOff, landing).none { it is FlightEnd.Cut || it is FlightEnd.Capped }

        /** The hours to load for the whole flight. */
        val cutHours: List<Long>
            get() = listOf(takeOff, landing).filterIsInstance<FlightEnd.Cut>().map { it.hour }
    }

    /** [flight] for a cursor, drawn over `[rangeStart, rangeEnd]`: padded and within the day. */
    data class FlightAt(val flight: Flight, val rangeStart: Long, val rangeEnd: Long, val cursorInRange: Boolean)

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

    private val track = timeline.track
    private val maxGapMs = track.maxGapMs

    /** A segment's points, of those sharing a time the first, with the class of each owned one. */
    private class SegmentPoints(
        val points: List<HistoryPoint>,
        val classes: Array<PointClass?>,
        val lo: Long,
        val hi: Long,
    ) {
        /** A ground report not taken as ground has no altitude to draw: its altitude is geometric, if any. */
        fun feet(index: Int): Double? {
            val point = points[index].point
            return when (classes[index]) {
                null -> if (point.onGround == true) 0.0 else point.altitudeFeet
                PointClass.GROUND -> 0.0
                else -> if (point.onGround == true) null else point.altitudeFeet
            }
        }
    }

    private val segments: List<SegmentPoints>

    /** Ascending, none overlapping. */
    val flights: List<Flight>

    init {
        val flights = mutableListOf<Flight>()
        segments = track.segments.mapIndexed { segmentIndex, segment ->
            val bounds = segment.bounds
            val points = segment.points.filterIndexed { i, point -> i == 0 || point.observedAt != segment.points[i - 1].observedAt }
            val classes = arrayOfNulls<PointClass>(points.size)
            val owned = points.indices.filter { i ->
                val point = points[i]
                val time = point.observedAt
                point.provenance == Provenance.OBSERVED &&
                    time >= track.from && time < track.until &&
                    (bounds == null || time in bounds.start..bounds.end)
            }
            var first = 0
            for (k in 1..owned.size) {
                if (k < owned.size && !resets(points[owned[k - 1]].point, points[owned[k]].point)) continue
                val indices = owned.subList(first, k)
                val stretch = Stretch(
                    points = indices.map { points[it].point },
                    bounds = bounds,
                    fromSegmentStart = first == 0,
                    toSegmentEnd = k == owned.size,
                    adjoinsOmitted = segmentIndex == 0 && first == 0,
                )
                flights += stretch.flights
                indices.forEachIndexed { i, index -> classes[index] = stretch.classes[i] }
                first = k
            }
            SegmentPoints(
                points = points,
                classes = classes,
                lo = maxOf(track.from, bounds?.start ?: Long.MIN_VALUE),
                hi = minOf(track.until, bounds?.end ?: Long.MAX_VALUE),
            )
        }
        this.flights = flights.sortedBy { it.start }
    }

    /** Of an owned point, null for any other time. */
    fun classAt(time: Long): PointClass? = segments.firstNotNullOfOrNull { segment ->
        val index = segment.points.binarySearch { it.observedAt.compareTo(time) }
        if (index >= 0) segment.classes[index] else null
    }

    fun around(day: HistoryTimeline.Day, cursor: Long): FlightAt? = around(day.start, day.end, cursor)

    /**
     * Of the flights whose range overlaps the day `[dayStart, dayEnd)`, the one nearest to [cursor]; the earlier of two
     * as near. A cursor inside a padded range is nearer to it than to any other's. Its range is padded by [PAD_MS]
     * within the day: a landing at 23:58 is not a flight of the next day.
     */
    fun around(dayStart: Long, dayEnd: Long, cursor: Long): FlightAt? {
        val lo = firstFlight { it.end >= dayStart }
        val hi = firstFlight { it.start >= dayEnd }
        if (lo >= hi) return null
        val next = firstFlight { it.end >= cursor }.coerceIn(lo, hi - 1)
        val flight = listOfNotNull(flights.getOrNull(next - 1)?.takeIf { next - 1 >= lo }, flights[next])
            .minBy { distance(it, cursor) }
        val start = maxOf(flight.start - PAD_MS, dayStart)
        val end = minOf(flight.end + PAD_MS, dayEnd)
        return FlightAt(flight, start, end, cursorInRange = cursor in start..end)
    }

    fun series(at: FlightAt): FlightSeries = series(at.flight, at.rangeStart, at.rangeEnd)

    /** [flight]'s graph over `[start, end]`, with whatever the aircraft did around it in that range. */
    fun series(flight: Flight, start: Long, end: Long): FlightSeries {
        val altitude = mutableListOf<AltitudePiece>()
        segments.forEach { segment ->
            val lo = maxOf(segment.lo, start)
            val hi = minOf(segment.hi, end)
            val points = segment.points
            if (hi <= lo || points.size < 2) return@forEach
            var i = (points.binarySearch { if (it.observedAt <= lo) -1 else 1 }.let { -it - 1 } - 1).coerceAtLeast(0)
            while (i < points.lastIndex && points[i].observedAt < hi) {
                val a = points[i].observedAt
                val b = points[i + 1].observedAt
                val s = maxOf(a, lo)
                val e = minOf(b, hi)
                if (e > s) {
                    val fa = segment.feet(i)
                    val fb = segment.feet(i + 1)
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
        val speed = flight.speeds.mapNotNull { piece ->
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

    /** Index of the first flight [after] holds for, flights ordered so that it holds for a suffix. */
    private fun firstFlight(after: (Flight) -> Boolean): Int {
        var low = 0
        var high = flights.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (after(flights[mid])) high = mid else low = mid + 1
        }
        return low
    }

    /**
     * Knots over the shortest window of points in `[lo, hi)` around the edge from [edge] to the next that spans
     * [SPEED_WINDOW_MS], the earlier on a tie. A window never crosses more than maxGapMs; null where none fits or
     * the speed is above [TrailGaps.MAX_SPEED_KNOTS].
     *
     * Points at 0, 9, 19 and 39 s: the edge 9..19 takes 9..39 (30 s), not 0..39.
     */
    private fun windowKnots(times: LongArray, distances: DoubleArray, lo: Int, hi: Int, edge: Int): Double? {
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

    private fun distance(flight: Flight, time: Long): Long = when {
        time < flight.start -> flight.start - time
        time > flight.end -> time - flight.end
        else -> 0
    }

    private fun resets(a: TrailPoint, b: TrailPoint): Boolean {
        val gap = b.observedAt - a.observedAt
        return gap >= FLIGHT_GAP_MS || (gap > maxGapMs && !timeline.callsignsAgreeAcross(a.observedAt, b.observedAt))
    }

    private enum class Mode { START, GROUND, FLIGHT }

    /** Owned points of one segment with no reset between them, ascending. */
    private inner class Stretch(
        private val points: List<TrailPoint>,
        private val bounds: AircraftHistoryTracks.Bounds?,
        private val fromSegmentStart: Boolean,
        private val toSegmentEnd: Boolean,
        /** The first stretch of the segment whose older points the cap dropped. */
        private val adjoinsOmitted: Boolean,
    ) {
        private val n = points.size
        private val times = LongArray(n) { points[it].observedAt }
        private val base = Array(n) {
            when (points[it].onGround) {
                true -> PointClass.GROUND
                false -> PointClass.AIRBORNE
                null -> PointClass.UNKNOWN
            }
        }
        val classes: Array<PointClass> = base.copyOf()

        /** Index of the first ground point at or after each index, [n] where none. */
        private val nextGround = IntArray(n + 1).also { next ->
            next[n] = n
            for (i in n - 1 downTo 0) next[i] = if (base[i] == PointClass.GROUND) i else next[i + 1]
        }
        private val distances = cumulative(points)

        // A displaced position's jump there and back is not distance flown
        private val flownDistances = cumulative(points, skipFasterThan = TrailGaps.MAX_SPEED_KNOTS)

        // The airborne points alone, where flight evidence is looked for
        private val air = (0 until n).filter { base[it] == PointClass.AIRBORNE }.toIntArray()
        private val airTimes = LongArray(air.size) { times[air[it]] }
        private val airDistances = cumulative(air.map { points[it] })

        /** Position in [air] of the first airborne point at or after each index. */
        private val airFrom = IntArray(n + 1).also { from ->
            var position = air.size
            for (i in n downTo 0) {
                if (i < n && base[i] == PointClass.AIRBORNE) position--
                from[i] = position
            }
        }

        /**
         * The hour before the segment's, not loaded, when it starts at an hour inside the window; null where it starts
         * within its first hour, e.g. where the server keeps no older points, or at the window's start.
         */
        private val hourBefore: Long? = bounds?.start
            ?.takeIf { fromSegmentStart && it > track.from && it == ReplayLoad.hourOf(it) }
            ?.let { it - ReplayLoad.HOUR_MS }

        /** As [hourBefore], the hour after the segment's. */
        private val hourAfter: Long? = bounds?.end
            ?.takeIf { toSegmentEnd && it < track.until && it == ReplayLoad.hourOf(it) }

        val flights = mutableListOf<Flight>()

        // After every property classify() reads
        init {
            classify()
        }

        private fun classify() {
            var mode = Mode.START
            val pending = mutableListOf<Int>()
            var lastKnown = -1
            var flightStart = -1
            var takeOff: FlightEnd? = null
            var lastAirborne = -1

            // The flight's first and last point, unknown ones included
            var first = -1
            var last = -1

            fun begin(index: Int, seen: FlightEnd?) {
                // Unknown points the stretch starts with lead up to it
                first = if (mode == Mode.START) pending.firstOrNull() ?: index else index
                takeOff = seen ?: startEnd(first, fromStart = mode == Mode.START)
                flightStart = index
                lastAirborne = index
                last = index
                mode = Mode.FLIGHT
            }

            fun finish(landing: FlightEnd) {
                flights += flight(first, last, flightStart, lastAirborne, takeOff!!, landing)
                mode = Mode.GROUND
            }

            for (i in 0 until n) {
                when (mode) {
                    Mode.START -> when (base[i]) {
                        PointClass.UNKNOWN -> pending += i
                        PointClass.GROUND -> {
                            pending.forEach { classes[it] = PointClass.GROUND }
                            mode = Mode.GROUND
                        }
                        PointClass.AIRBORNE -> if (evidence(i, times[i])) {
                            begin(i, seen = null)
                        } else {
                            pending.forEach { classes[it] = PointClass.GROUND }
                            classes[i] = PointClass.GROUND
                            mode = Mode.GROUND
                        }
                    }
                    Mode.GROUND -> when (base[i]) {
                        PointClass.GROUND -> Unit
                        PointClass.UNKNOWN -> classes[i] = PointClass.GROUND
                        PointClass.AIRBORNE -> {
                            val change = lastKnown >= 0 && base[lastKnown] == PointClass.GROUND && times[i] - times[lastKnown] <= maxGapMs
                            when {
                                change && climbs(i) -> begin(i, FlightEnd.Seen(times[i]))
                                evidence(i, times[i]) -> begin(i, seen = null)
                                else -> classes[i] = PointClass.GROUND
                            }
                        }
                    }
                    Mode.FLIGHT -> when (base[i]) {
                        PointClass.AIRBORNE -> {
                            lastAirborne = i
                            last = i
                        }

                        PointClass.UNKNOWN -> last = i
                        PointClass.GROUND -> {
                            val change = base[lastKnown] == PointClass.AIRBORNE && times[i] - times[lastKnown] <= maxGapMs
                            when {
                                change && descends(lastKnown, flightStart) -> finish(FlightEnd.Seen(times[lastAirborne]))
                                evidence(i + 1, times[i]) || undecided(i) -> {
                                    classes[i] = PointClass.UNKNOWN
                                    last = i
                                }

                                else -> finish(FlightEnd.NotSeen)
                            }
                        }
                    }
                }
                if (base[i] != PointClass.UNKNOWN) lastKnown = i
            }
            when (mode) {
                Mode.START -> pending.forEach { classes[it] = PointClass.GROUND }
                Mode.FLIGHT -> finish(stretchEnd(last))
                Mode.GROUND -> Unit
            }
        }

        /**
         * Among the airborne points from [from] on, before the next ground point and at most [CONFIRM_WINDOW_MS]
         * after [since]: an altitude change of [CONFIRM_FEET], or [FLYING_KNOTS] over a speed window.
         */
        private fun evidence(from: Int, since: Long): Boolean {
            if (from >= n) return false
            val stop = nextGround[from]
            val first = airFrom[from]
            var end = first
            while (end < air.size && air[end] < stop && airTimes[end] - since <= CONFIRM_WINDOW_MS) end++
            val altitudes = (first until end).mapNotNull { points[air[it]].altitudeFeet }
            if (altitudes.isNotEmpty() && altitudes.max() - altitudes.min() >= CONFIRM_FEET) return true
            return (first until end - 1).any { edge ->
                val knots = windowKnots(airTimes, airDistances, first, end, edge)
                knots != null && knots >= FLYING_KNOTS
            }
        }

        /** [CONFIRM_FEET] above the first airborne point [index] within [CONFIRM_WINDOW_MS], before any ground point. */
        private fun climbs(index: Int): Boolean {
            val from = points[index].altitudeFeet ?: return false
            var j = index + 1
            while (j < n && base[j] != PointClass.GROUND && times[j] - times[index] <= CONFIRM_WINDOW_MS) {
                val feet = points[j].altitudeFeet
                if (base[j] == PointClass.AIRBORNE && feet != null && feet >= from + CONFIRM_FEET) return true
                j++
            }
            return false
        }

        /** [CONFIRM_FEET] above the last airborne point [index] within [CONFIRM_WINDOW_MS] before it, in the flight. */
        private fun descends(index: Int, flightStart: Int): Boolean {
            val to = points[index].altitudeFeet ?: return false
            var j = index - 1
            while (j >= flightStart && times[index] - times[j] <= CONFIRM_WINDOW_MS) {
                val feet = points[j].altitudeFeet
                if (base[j] == PointClass.AIRBORNE && feet != null && feet >= to + CONFIRM_FEET) return true
                j--
            }
            return false
        }

        /** A ground report at [index] whose evidence window runs into [hourAfter] with no ground point after it. */
        private fun undecided(index: Int): Boolean {
            val after = hourAfter ?: return false
            return nextGround[index + 1] == n && times[index] + CONFIRM_WINDOW_MS >= after
        }

        /** Of a flight starting at [index] without a confirmed take-off; [fromStart] where no ground point precedes it. */
        private fun startEnd(index: Int, fromStart: Boolean): FlightEnd {
            if (!fromStart) return FlightEnd.NotSeen
            val time = times[index]
            val omittedUntil = track.omittedUntil
            if (adjoinsOmitted && omittedUntil != null && time >= omittedUntil && time - omittedUntil < FLIGHT_GAP_MS) {
                return FlightEnd.Capped
            }
            val hour = hourBefore
            if (hour != null && time - (hour + ReplayLoad.HOUR_MS) < FLIGHT_GAP_MS) return FlightEnd.Cut(hour)
            return FlightEnd.NotSeen
        }

        private fun stretchEnd(index: Int): FlightEnd {
            val hour = hourAfter
            if (hour != null && hour - times[index] < FLIGHT_GAP_MS) return FlightEnd.Cut(hour)
            return FlightEnd.NotSeen
        }

        /** Over `[first, last]`, airborne from [firstAirborne] to [lastAirborne]. */
        private fun flight(first: Int, last: Int, firstAirborne: Int, lastAirborne: Int, takeOff: FlightEnd, landing: FlightEnd): Flight {
            val complete = listOf(takeOff, landing).none { it is FlightEnd.Cut || it is FlightEnd.Capped }
            // Windows within the flight: taxiing next to it is not its speed
            val speeds = (first until last).mapNotNull { edge ->
                windowKnots(times, distances, first, last + 1, edge)?.let { SpeedPiece(times[edge], times[edge + 1], it) }
            }
            return Flight(
                start = times[first],
                end = times[last],
                takeOff = takeOff,
                landing = landing,
                airborneMs = if (takeOff is FlightEnd.Seen && landing is FlightEnd.Seen) landing.time - takeOff.time else null,
                distanceMeters = if (complete) (flownDistances[lastAirborne] - flownDistances[firstAirborne]) * METERS_PER_NM else null,
                highestFeet = (first..last).filter { classes[it] == PointClass.AIRBORNE }.mapNotNull { points[it].altitudeFeet }.maxOrNull(),
                fastestKnots = speeds.maxOfOrNull { it.knots },
                speeds = speeds,
            )
        }
    }

    companion object {
        const val CONFIRM_FEET = 300.0
        const val CONFIRM_WINDOW_MS = 10 * 60_000L

        /** As long or longer without a point ends a flight. */
        const val FLIGHT_GAP_MS = 30 * 60_000L
        const val SPEED_WINDOW_MS = 30_000L
        const val FLYING_KNOTS = TrailGaps.MIN_SPEED_KNOTS
        const val PAD_MS = 5 * 60_000L

        private const val METERS_PER_NM = 1_852.0
        private const val HOUR_MS = 3_600_000.0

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
}

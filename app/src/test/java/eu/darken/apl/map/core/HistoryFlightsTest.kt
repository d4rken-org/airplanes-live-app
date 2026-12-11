package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryFlights.AltitudePiece
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
import eu.darken.apl.map.core.HistoryFlights.PointClass
import eu.darken.apl.map.core.HistoryTrackAssembly.Clip
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class HistoryFlightsTest : BaseTest() {

    /** An aircraft's points from [time] on, heading north along a meridian. */
    private class Path(var time: Long, var lat: Double = 50.0) {
        val points = mutableListOf<TrailPoint>()

        fun at(onGround: Boolean?, altitude: Double? = null) = apply {
            points += TrailPoint(lat, LON, altitude, time, onGround)
        }

        /** A point every [stepMs] up to [durationMs] from now, [altitude] by the fraction of the way. */
        fun move(
            durationMs: Long,
            knots: Double,
            onGround: Boolean?,
            stepMs: Long = 30_000L,
            altitude: (Double) -> Double? = { null },
        ) = apply {
            val start = time
            var t = stepMs
            while (t <= durationMs) {
                time = start + t
                lat += knots * stepMs / HOUR * NM_DEG
                points += TrailPoint(lat, LON, altitude(t.toDouble() / durationMs), time, onGround)
                t += stepMs
            }
        }

        fun skip(durationMs: Long, knots: Double = 0.0) = apply {
            time += durationMs
            lat += knots * durationMs / HOUR * NM_DEG
        }

        fun taxi(durationMs: Long, feet: Double? = null) = move(durationMs, 10.0, true) { feet }

        fun climb(durationMs: Long, from: Double, to: Double, knots: Double = 250.0) =
            move(durationMs, knots, false) { from + (to - from) * it }

        fun level(durationMs: Long, feet: Double, knots: Double = 450.0) = move(durationMs, knots, false) { feet }

        /** First airborne point at 817 ft, 35,000 ft at 450 kt in cruise, last airborne point at 1,000 ft. */
        fun airliner() = climb(15 * MIN, 500.0, 10_000.0)
            .climb(15 * MIN, 10_000.0, 35_000.0, 300.0)
            .level(30 * MIN, 35_000.0)
            .climb(25 * MIN, 35_000.0, 1_000.0, 280.0)

        /** First airborne point at 725 ft, last at 1,000 ft. */
        fun hop() = climb(10 * MIN, 500.0, 5_000.0)
            .level(10 * MIN, 5_000.0, 250.0)
            .climb(10 * MIN, 5_000.0, 1_000.0)

        /** Parked, reporting ground and airborne in turn every [stepMs]: airborne at [feet], ground a little above. */
        fun flap(durationMs: Long, stepMs: Long = 5_000L, feet: Double = 300.0, airborneFirst: Boolean = true) = apply {
            val start = time
            var k = 1
            while (k * stepMs <= durationMs) {
                time = start + k * stepMs
                val airborne = (k % 2 == 1) == airborneFirst
                points += TrailPoint(lat, LON, if (airborne) feet else feet + 50, time, !airborne)
                k++
            }
        }
    }

    /** Ground, taxi 20 min, take off 20.5 min after [start], land 105 min after it, taxi 10 min. */
    private fun airlinerFlight(start: Long) = Path(start).at(true).taxi(20 * MIN).airliner().taxi(10 * MIN)

    private fun legacy(
        points: List<TrailPoint>,
        from: Long = points.first().observedAt - HOUR,
        until: Long = points.last().observedAt + HOUR,
        runs: List<HistoryRunSpan> = emptyList(),
        omittedUntil: Long? = null,
    ) = AircraftHistoryTracks.Track(points, GAP, from, until, omittedUntil, runs)

    private fun timeline(track: AircraftHistoryTracks.Track, zone: ZoneId = ZoneOffset.UTC) = HistoryTimeline(track, zone)

    private fun flightsOf(track: AircraftHistoryTracks.Track) = timeline(track).flights

    private fun firstAirborne(points: List<TrailPoint>) = points.first { it.onGround == false }
    private fun lastAirborne(points: List<TrailPoint>) = points.last { it.onGround == false }

    private fun meridianMeters(a: TrailPoint, b: TrailPoint) = Math.toRadians(b.latitude - a.latitude) * EARTH_RADIUS_NM * 1_852.0

    private fun callsign(value: String, start: Long, end: Long) = HistoryRunSpan(HistoryRunSpan.KIND_CALLSIGN, value, start, end)

    /** As the server picks an hour's points: those in it plus a neighbour beyond each bound it joins to. */
    private fun serverPoints(all: List<TrailPoint>, from: Long, until: Long): List<TrailPoint> {
        val first = all.indexOfFirst { it.observedAt >= from }.takeIf { it >= 0 } ?: all.size
        val end = all.indexOfFirst { it.observedAt >= until }.takeIf { it >= 0 } ?: all.size
        fun joined(a: TrailPoint, b: TrailPoint) = b.observedAt - a.observedAt <= GAP
        val start = if (first in 1 until all.size && joined(all[first - 1], all[first])) first - 1 else first
        val stop = if (end in 1 until all.size && joined(all[end - 1], all[end])) end + 1 else end
        return all.subList(start, stop).toList()
    }

    private fun chunk(hour: Long, all: List<TrailPoint>): AircraftHourChunk {
        val dto = HistoryTrackHour(hour, hour, hour + HOUR, HistoryHourStatus.COVERAGE_FULL, true, emptyList())
        val points = serverPoints(all, hour, hour + HOUR)
        if (points.isEmpty()) return AircraftHourChunk.empty(HEX, dto)
        return AircraftHourChunk.of(
            dto,
            HistoryTrackAircraft(aircraftId = HEX.lowercase(), runs = emptyList(), segments = listOf(HistoryTrackSegment(points))),
        )
    }

    /** By aircraft, from hour chunks of the window `[from, until)`. */
    private fun paged(
        all: List<TrailPoint>,
        from: Long,
        until: Long,
        load: ReplayLoad = ReplayLoad.loaded(from, until),
    ) = HistoryTrackAssembly.track(
        from = from,
        until = until,
        maxGapMs = GAP,
        load = load,
        chunks = (ReplayLoad.hourOf(from) until until step HOUR).map { chunk(it, all) },
        clip = Clip.AIRCRAFT,
    )

    @Test
    fun `ground at both ends gives a seen take-off and landing with every figure`() {
        val path = airlinerFlight(BASE)
        val flights = flightsOf(legacy(path.points))
        val first = firstAirborne(path.points)
        val last = lastAirborne(path.points)

        val flight = flights.flights.single()
        flight.start shouldBe first.observedAt
        flight.end shouldBe last.observedAt
        flight.takeOff shouldBe FlightEnd.Seen(BASE + 20 * MIN + 30_000)
        flight.landing shouldBe FlightEnd.Seen(BASE + 105 * MIN)
        flight.airborneMs shouldBe 84 * MIN + 30_000
        flight.distanceMeters!! shouldBe (meridianMeters(first, last) plusOrMinus 1.0)
        flight.highestFeet shouldBe 35_000.0
        flight.fastestKnots!! shouldBe (450.0 plusOrMinus 0.01)
        flight.complete shouldBe true
        flight.cutHours.shouldBeEmpty()
        flights.classAt(BASE) shouldBe PointClass.GROUND
        flights.classAt(first.observedAt) shouldBe PointClass.AIRBORNE
    }

    @Test
    fun `flapping reports at the gate are ground, with one take-off and one landing`() {
        val path = Path(BASE).at(true).flap(3 * MIN).taxi(20 * MIN).airliner().taxi(5 * MIN).flap(3 * MIN)
        val flights = flightsOf(legacy(path.points))
        val flaps = path.points.filter { it.onGround == false && it.altitudeFeet == 300.0 }
        val first = path.points.first { it.onGround == false && it.altitudeFeet != 300.0 }
        val last = path.points.last { it.onGround == false && it.altitudeFeet != 300.0 }

        val flight = flights.flights.single()
        flight.takeOff shouldBe FlightEnd.Seen(first.observedAt)
        flight.landing shouldBe FlightEnd.Seen(last.observedAt)
        flaps.size shouldBe 36
        flaps.forEach { flights.classAt(it.observedAt) shouldBe PointClass.GROUND }
    }

    @Test
    fun `a climb after a 7 min reception gap on the ground is a flight whose take-off was not seen`() {
        val path = Path(BASE).at(true).taxi(10 * MIN)
            .skip(7 * MIN, 150.0).at(false, 2_500.0).climb(10 * MIN, 2_500.0, 7_500.0)
            .level(20 * MIN, 7_500.0, 300.0).climb(15 * MIN, 7_500.0, 1_000.0)
            .taxi(5 * MIN)
        val flights = flightsOf(legacy(path.points))

        val flight = flights.flights.single()
        flight.start shouldBe BASE + 17 * MIN
        flight.takeOff shouldBe FlightEnd.NotSeen
        flight.landing shouldBe FlightEnd.Seen(lastAirborne(path.points).observedAt)
        flight.airborneMs shouldBe null
        flights.classAt(BASE + 17 * MIN) shouldBe PointClass.AIRBORNE
        flights.classAt(BASE + 10 * MIN) shouldBe PointClass.GROUND
    }

    @Test
    fun `ground 8 min after the last airborne point ends the flight unseen there, the parking is ground`() {
        val path = Path(BASE).at(false, 10_000.0).level(10 * MIN, 10_000.0, 300.0)
            .climb(10 * MIN, 10_000.0, 1_500.0, 200.0)
            .skip(8 * MIN, 20.0).at(true).move(3 * HOUR, 0.0, true, stepMs = MIN)
        val flights = flightsOf(legacy(path.points))

        val flight = flights.flights.single()
        flight.end shouldBe BASE + 20 * MIN
        flight.takeOff shouldBe FlightEnd.NotSeen
        flight.landing shouldBe FlightEnd.NotSeen
        flights.classAt(BASE + 28 * MIN) shouldBe PointClass.GROUND
        flights.classAt(BASE + 28 * MIN + 3 * HOUR) shouldBe PointClass.GROUND
    }

    @Test
    fun `a landing without a received descent is not seen, the parking is ground`() {
        val path = Path(BASE).at(false, 2_000.0).level(15 * MIN, 2_000.0, 150.0).taxi(10 * MIN)
        val flights = flightsOf(legacy(path.points))

        val flight = flights.flights.single()
        flight.end shouldBe BASE + 15 * MIN
        flight.landing shouldBe FlightEnd.NotSeen
        flights.classAt(BASE + 15 * MIN + 30_000) shouldBe PointClass.GROUND
        flights.classAt(BASE + 25 * MIN) shouldBe PointClass.GROUND
    }

    @Test
    fun `a paged hour of flapping reports at field elevation is no flight`() {
        val path = Path(BASE + HOUR).at(false, 300.0).flap(HOUR - 10_000, stepMs = 10_000, airborneFirst = false)
        val track = paged(path.points, BASE, BASE + 3 * HOUR)
        val flights = flightsOf(track)

        track.segments.single().bounds shouldBe AircraftHistoryTracks.Bounds(BASE, BASE + 3 * HOUR)
        flights.flights.shouldBeEmpty()
        path.points.forEach { flights.classAt(it.observedAt) shouldBe PointClass.GROUND }
    }

    @Test
    fun `unknown points starting a stretch before ground are ground`() {
        val path = Path(BASE).at(null, 1_200.0).move(2 * MIN, 0.0, null) { 1_200.0 }.taxi(10 * MIN, feet = 1_150.0)
        val flights = flightsOf(legacy(path.points))

        flights.flights.shouldBeEmpty()
        path.points.forEach { flights.classAt(it.observedAt) shouldBe PointClass.GROUND }
    }

    @Test
    fun `first seen in level cruise and lost there, neither end seen, no airborne time, a distance`() {
        val path = Path(BASE).at(false, 35_000.0).level(30 * MIN, 35_000.0)
        val flights = flightsOf(legacy(path.points))

        val flight = flights.flights.single()
        flight.takeOff shouldBe FlightEnd.NotSeen
        flight.landing shouldBe FlightEnd.NotSeen
        flight.airborneMs shouldBe null
        flight.distanceMeters!! shouldBe (meridianMeters(path.points.first(), path.points.last()) plusOrMinus 1.0)
        flight.complete shouldBe true
    }

    @Test
    fun `ground, then a parked aircraft dropping its altitude report, then ground is no flight`() {
        val path = Path(BASE).at(true).move(10 * MIN, 0.0, true).move(20 * MIN, 0.0, null).move(10 * MIN, 0.0, true)
        val flights = flightsOf(legacy(path.points))

        flights.flights.shouldBeEmpty()
        flights.classAt(BASE + 20 * MIN) shouldBe PointClass.GROUND
    }

    @Test
    fun `a single ground report in cruise is unknown and the flight goes on`() {
        val path = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0)
            .move(30_000, 450.0, true) { 35_000.0 }
            .level(20 * MIN, 35_000.0)
        val flights = flightsOf(legacy(path.points))

        val flight = flights.flights.single()
        flight.start shouldBe BASE
        flight.end shouldBe path.points.last().observedAt
        flights.classAt(BASE + 20 * MIN + 30_000) shouldBe PointClass.UNKNOWN
        flight.distanceMeters!! shouldBe (meridianMeters(path.points.first(), path.points.last()) plusOrMinus 1.0)
    }

    private fun cruiseWithGap(gapMs: Long) = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0)
        .skip(gapMs, 450.0).at(false, 35_000.0).level(20 * MIN, 35_000.0)

    @Test
    fun `a gap under 30 min stays inside the flight, one of 30 min or more ends it`() {
        listOf(29 * MIN, 30 * MIN - 1).forEach { gap ->
            val path = cruiseWithGap(gap)
            val flight = flightsOf(legacy(path.points)).flights.single()
            flight.distanceMeters!! shouldBe (meridianMeters(path.points.first(), path.points.last()) plusOrMinus 1.0)
        }

        val flights = flightsOf(legacy(cruiseWithGap(30 * MIN).points)).flights
        flights shouldHaveSize 2
        flights[0].end shouldBe BASE + 20 * MIN
        flights[0].landing shouldBe FlightEnd.NotSeen
        flights[1].start shouldBe BASE + 50 * MIN
        flights[1].takeOff shouldBe FlightEnd.NotSeen
    }

    @Test
    fun `a reception gap between different known callsigns is two flights`() {
        val path = cruiseWithGap(10 * MIN)
        val gapFrom = BASE + 20 * MIN
        val gapTo = BASE + 30 * MIN
        val end = path.points.last().observedAt
        fun flightsWith(vararg runs: HistoryRunSpan) = flightsOf(legacy(path.points, runs = runs.toList())).flights

        flightsWith(callsign("DLH1", BASE, gapFrom), callsign("DLH2", gapTo, end)) shouldHaveSize 2
        flightsWith(callsign("DLH1", BASE, gapFrom), callsign("DLH1", gapTo, end)) shouldHaveSize 1
        flightsWith(callsign("DLH1", BASE, gapFrom)) shouldHaveSize 1
    }

    @Test
    fun `a flight across local midnight keeps its whole figures, each day's range is clipped to it`() {
        val date = LocalDate.of(2026, 11, 14)
        val start = LocalDateTime.of(date, LocalTime.of(22, 30)).atZone(BERLIN).toInstant().toEpochMilli()
        val path = airlinerFlight(start)
        val timeline = timeline(legacy(path.points), BERLIN)
        val flights = timeline.flights
        val flight = flights.flights.single()
        val first = timeline.day(date)
        val second = timeline.day(date.plusDays(1))

        flight.airborneMs shouldBe 84 * MIN + 30_000
        flights.around(first, start + HOUR) shouldBe HistoryFlights.FlightAt(flight, flight.start - PAD, first.end, true)
        flights.around(second, second.start + 10 * MIN) shouldBe HistoryFlights.FlightAt(flight, second.start, flight.end + PAD, true)
        flights.around(first, first.end - 1) shouldBe HistoryFlights.FlightAt(flight, flight.start - PAD, first.end, true)

        val series = flights.series(flights.around(first, start + HOUR)!!)
        series.altitude.last().to shouldBe first.end
        series.speed.last().to shouldBe first.end
    }

    @Test
    fun `paged, a take-off in an hour not loaded is cut at that hour, a loaded one seen`() {
        val h0 = BASE + 8 * HOUR
        val path = airlinerFlight(h0 + 20 * MIN)

        val loaded = flightsOf(paged(path.points, h0, h0 + 6 * HOUR)).flights.single()
        loaded.takeOff shouldBe FlightEnd.Seen(h0 + 40 * MIN + 30_000)
        loaded.landing shouldBe FlightEnd.Seen(h0 + 125 * MIN)

        val cut = flightsOf(paged(path.points, h0, h0 + 6 * HOUR, ReplayLoad.loaded(h0, h0 + 6 * HOUR).with(h0, ReplayLoad.HourState.UNKNOWN)))
            .flights.single()
        cut.start shouldBe h0 + HOUR
        cut.takeOff shouldBe FlightEnd.Cut(h0)
        cut.landing shouldBe FlightEnd.Seen(h0 + 125 * MIN)
        cut.distanceMeters shouldBe null
        cut.complete shouldBe false
        cut.cutHours shouldBe listOf(h0)
    }

    @Test
    fun `paged, a landing in an hour not loaded is cut, the graph ends at the bound shaped by the neighbour`() {
        val h0 = BASE + 8 * HOUR
        val h2 = h0 + 2 * HOUR
        val path = airlinerFlight(h0 + 20 * MIN)
        val track = paged(path.points, h0, h0 + 6 * HOUR, ReplayLoad.loaded(h0, h0 + 6 * HOUR).with(h2, ReplayLoad.HourState.UNKNOWN))
        val timeline = timeline(track)
        val flights = timeline.flights

        val flight = flights.flights.single()
        flight.end shouldBe h2 - 30_000
        flight.takeOff shouldBe FlightEnd.Seen(h0 + 40 * MIN + 30_000)
        flight.landing shouldBe FlightEnd.Cut(h2)
        flight.cutHours shouldBe listOf(h2)

        val at = flights.around(timeline.day(LocalDate.of(2026, 11, 14)), h0 + HOUR)!!
        at.rangeEnd shouldBe flight.end + PAD
        val last = flights.series(at).altitude.last() as AltitudePiece.Known
        last.to shouldBe h2
        last.toFeet shouldBe path.points.single { it.observedAt == h2 }.altitudeFeet
    }

    @Test
    fun `paged, a flight first seen 30 min or more after the bound of an hour not loaded is not cut`() {
        val h0 = BASE + 8 * HOUR
        val h1 = h0 + HOUR
        fun takeOff(offset: Long): FlightEnd {
            val path = Path(h0 + 5 * MIN).at(false, 35_000.0).level(10 * MIN, 35_000.0)
                .skip(h1 + offset - (h0 + 15 * MIN), 450.0).at(false, 35_000.0).level(20 * MIN, 35_000.0)
                .climb(25 * MIN, 35_000.0, 1_000.0, 280.0).taxi(10 * MIN)
            val load = ReplayLoad.loaded(h0, h0 + 6 * HOUR).with(h0, ReplayLoad.HourState.UNKNOWN)
            return flightsOf(paged(path.points, h0, h0 + 6 * HOUR, load)).flights.single().takeOff
        }

        takeOff(25 * MIN) shouldBe FlightEnd.Cut(h0)
        takeOff(35 * MIN) shouldBe FlightEnd.NotSeen
    }

    @Test
    fun `paged, a flight at the start of the kept window is not cut`() {
        val h0 = BASE + 8 * HOUR
        val path = Path(h0).at(false, 35_000.0).level(30 * MIN, 35_000.0).climb(25 * MIN, 35_000.0, 1_000.0, 280.0).taxi(10 * MIN)
        val flight = flightsOf(paged(path.points, h0 + 10 * MIN, h0 + 6 * HOUR)).flights.single()

        flight.start shouldBe h0 + 10 * MIN
        flight.takeOff shouldBe FlightEnd.NotSeen
        flight.complete shouldBe true
    }

    @Test
    fun `a ground neighbour just before a single answer's range is no seen take-off`() {
        val from = BASE
        val neighbour = TrailPoint(50.0, LON, null, from - MIN, onGround = true)
        val path = Path(from + 30_000).at(false, 800.0).climb(10 * MIN, 800.0, 5_000.0).level(10 * MIN, 5_000.0, 250.0)
        val flights = flightsOf(legacy(listOf(neighbour) + path.points, from = from, until = from + 3 * HOUR))

        flights.flights.single().takeOff shouldBe FlightEnd.NotSeen
        flights.classAt(from - MIN) shouldBe null
    }

    @Test
    fun `a flight starting where the point cap dropped older points is capped, without a distance`() {
        val path = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0).climb(25 * MIN, 35_000.0, 1_000.0, 280.0).taxi(10 * MIN)
        val flight = flightsOf(legacy(path.points, omittedUntil = BASE)).flights.single()

        flight.takeOff shouldBe FlightEnd.Capped
        flight.landing shouldBe FlightEnd.Seen(BASE + 45 * MIN)
        flight.distanceMeters shouldBe null
        flight.complete shouldBe false
        flight.cutHours.shouldBeEmpty()
    }

    @Test
    fun `speeds in a turn with points 10 s apart come from windows of 30 s or more`() {
        val radiusNm = 1.6
        val radPerHour = 300.0 / radiusNm
        val points = (0..30).map { i ->
            val nominal = i * 10_000L
            val angle = radPerHour * nominal / HOUR
            TrailPoint(
                latitude = 50.0 + radiusNm * cos(angle) * NM_DEG,
                longitude = LON + radiusNm * sin(angle) * NM_DEG / cos(Math.toRadians(50.0)),
                altitudeFeet = 5_000.0,
                observedAt = BASE + nominal + if (i % 2 == 1) 4_000L else 0L,
                onGround = false,
            )
        }
        val timeline = timeline(legacy(points))
        val flight = timeline.flights.flights.single()

        // The 6 s edge alone reads near 500 kt
        (timeline.positionAt(BASE + 17_000)!!.speedKnots!! > 450) shouldBe true
        flight.speeds shouldHaveSize 30
        flight.speeds.forEach { piece ->
            piece.knots shouldBeGreaterThan 250.0
            piece.knots shouldBeLessThan 345.0
        }
        flight.fastestKnots shouldBe flight.speeds.maxOf { it.knots }
    }

    @Test
    fun `a flight spanning less than 30 s has no fastest speed`() {
        val path = Path(BASE).at(false, 1_000.0).move(20_000, 250.0, false, stepMs = 10_000) { 1_000.0 + 400 * it }
        val flight = flightsOf(legacy(path.points)).flights.single()

        flight.speeds.shouldBeEmpty()
        flight.fastestKnots shouldBe null
        flight.highestFeet shouldBe 1_400.0
    }

    @Test
    fun `the cursor inside a flight picks it`() {
        val path = airlinerFlight(BASE + 6 * HOUR)
        val timeline = timeline(legacy(path.points))
        val flight = timeline.flights.flights.single()
        val day = timeline.day(DATE)

        timeline.flights.around(day, BASE + 7 * HOUR) shouldBe HistoryFlights.FlightAt(flight, flight.start - PAD, flight.end + PAD, true)
    }

    @Test
    fun `between two flights the nearer one is picked, outside its range`() {
        // Flights 06:20:30-07:45 and 12:15:30-13:40
        val path = airlinerFlight(BASE + 6 * HOUR).move(4 * HOUR, 0.0, true, stepMs = MIN).taxi(20 * MIN).airliner().taxi(10 * MIN)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val (first, second) = flights.flights
        val day = timeline.day(DATE)

        flights.around(day, BASE + 9 * HOUR)!!.flight shouldBe first
        val later = flights.around(day, BASE + 10 * HOUR + 30 * MIN)!!
        later.flight shouldBe second
        later.cursorInRange shouldBe false
        second.start shouldBe BASE + 12 * HOUR + 15 * MIN + 30_000
    }

    @Test
    fun `with overlapping pads the flight nearer the cursor wins, the earlier on a tie`() {
        val path = Path(BASE + 6 * HOUR).at(true).taxi(5 * MIN).hop().taxi(6 * MIN).hop().taxi(5 * MIN)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val (first, second) = flights.flights
        val landed = first.end
        val day = timeline.day(DATE)

        first.landing shouldBe FlightEnd.Seen(landed)
        second.takeOff shouldBe FlightEnd.Seen(landed + 6 * MIN + 30_000)
        flights.around(day, landed + 2 * MIN)!!.flight shouldBe first
        flights.around(day, landed + 4 * MIN)!!.flight shouldBe second
        val tie = flights.around(day, landed + 195_000)!!
        tie.flight shouldBe first
        tie.cursorInRange shouldBe true
    }

    @Test
    fun `a day with only ground or nothing has no flight`() {
        val path = airlinerFlight(BASE + 6 * HOUR).move(30 * HOUR, 0.0, true, stepMs = 10 * MIN)
        val timeline = timeline(legacy(path.points, until = BASE + 3 * 24 * HOUR))

        timeline.flights.around(timeline.day(DATE), BASE + 7 * HOUR)!!.flight shouldBe timeline.flights.flights.single()
        timeline.flights.around(timeline.day(DATE.plusDays(1)), BASE + 36 * HOUR) shouldBe null
        timeline.flights.around(timeline.day(DATE.plusDays(2)), BASE + 60 * HOUR) shouldBe null
    }

    @Test
    fun `an airborne altitude below sea level stays negative in the graph`() {
        val path = Path(BASE).at(true).taxi(10 * MIN).skip(30_000, 140.0).at(false, -11.0)
            .climb(10 * MIN, -11.0, 5_000.0).level(10 * MIN, 5_000.0, 250.0).climb(10 * MIN, 5_000.0, 1_000.0).taxi(5 * MIN)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val flight = flights.flights.single()

        flight.takeOff shouldBe FlightEnd.Seen(BASE + 10 * MIN + 30_000)
        val series = flights.series(flights.around(timeline.day(DATE), flight.start)!!)
        series.minAltitudeFeet shouldBe -11.0
        series.altitude shouldContain AltitudePiece.Known(BASE + 10 * MIN, BASE + 10 * MIN + 30_000, 0.0, -11.0)
    }

    @Test
    fun `unknown points without altitude inside a flight are one unknown span`() {
        val path = Path(BASE).at(false, 35_000.0).level(10 * MIN, 35_000.0).move(2 * MIN, 450.0, null).level(10 * MIN, 35_000.0)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val flight = flights.flights.single()

        flight.end shouldBe path.points.last().observedAt
        flights.classAt(BASE + 11 * MIN) shouldBe PointClass.UNKNOWN
        val series = flights.series(flights.around(timeline.day(DATE), BASE + 5 * MIN)!!)
        series.altitude.filterIsInstance<AltitudePiece.Unknown>() shouldBe listOf(
            AltitudePiece.Unknown(BASE + 10 * MIN, BASE + 12 * MIN + 30_000),
        )
        series.altitude.filterIsInstance<AltitudePiece.Gap>().shouldBeEmpty()
        series.maxAltitudeFeet shouldBe 35_000.0
    }

    @Test
    fun `a ground point with a geometric altitude draws at 0`() {
        val path = Path(BASE).at(true, 400.0).taxi(20 * MIN, feet = 400.0).airliner().taxi(10 * MIN, feet = 400.0)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val flight = flights.flights.single()
        val at = flights.around(timeline.day(DATE), flight.start)!!

        val series = flights.series(at)
        series.altitude.first() shouldBe AltitudePiece.Known(at.rangeStart, at.rangeStart + 30_000, 0.0, 0.0)
        series.altitude.last() shouldBe AltitudePiece.Known(at.rangeEnd - 30_000, at.rangeEnd, 0.0, 0.0)
        series.altitude.filterIsInstance<AltitudePiece.Known>().filter { it.to <= flight.start - 30_000 }
            .forEach { it.fromFeet shouldBe 0.0; it.toFeet shouldBe 0.0 }
        series.maxKnots!! shouldBe (450.0 plusOrMinus 0.01)
        series.speed.first().from shouldBe flight.start
    }

    @Test
    fun `a gap over maxGapMs inside the graph range is a gap piece`() {
        val path = Path(BASE).at(true).taxi(10 * MIN).skip(7 * MIN, 150.0).at(false, 2_500.0).climb(10 * MIN, 2_500.0, 7_500.0)
        val timeline = timeline(legacy(path.points))
        val flights = timeline.flights
        val flight = flights.flights.single()

        val series = flights.series(flights.around(timeline.day(DATE), flight.start)!!)
        series.altitude.filterIsInstance<AltitudePiece.Gap>() shouldBe listOf(AltitudePiece.Gap(flight.start - PAD, flight.start))
    }

    companion object {
        private const val HEX = "3C6444"
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        private const val GAP = 300_000L
        private const val PAD = HistoryFlights.PAD_MS
        private const val LON = 8.0
        private const val EARTH_RADIUS_NM = 3_440.065

        /** Degrees of latitude per nautical mile, on the sphere distances are measured on. */
        private const val NM_DEG = 180.0 / (PI * EARTH_RADIUS_NM)
        private val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

        /** 2026-11-14T00:00Z. */
        private val BASE = Instant.parse("2026-11-14T00:00:00Z").toEpochMilli()
        private val DATE = LocalDate.of(2026, 11, 14)
    }
}

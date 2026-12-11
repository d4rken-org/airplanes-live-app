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
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI

class HistoryFlightsRegressionTest : BaseTest() {

    /** An aircraft's points from [time] on, heading north along a meridian, as in HistoryFlightsTest. */
    private class Path(var time: Long, var lat: Double = 50.0) {
        val points = mutableListOf<TrailPoint>()

        fun at(onGround: Boolean?, altitude: Double? = null) = apply {
            points += TrailPoint(lat, LON, altitude, time, onGround)
        }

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

        fun airliner() = climb(15 * MIN, 500.0, 10_000.0)
            .climb(15 * MIN, 10_000.0, 35_000.0, 300.0)
            .level(30 * MIN, 35_000.0)
            .climb(25 * MIN, 35_000.0, 1_000.0, 280.0)
    }

    private fun airlinerFlight(start: Long) = Path(start).at(true).taxi(20 * MIN).airliner().taxi(10 * MIN)

    private fun legacy(
        points: List<TrailPoint>,
        from: Long = points.first().observedAt - HOUR,
        until: Long = points.last().observedAt + HOUR,
        runs: List<HistoryRunSpan> = emptyList(),
        omittedUntil: Long? = null,
    ) = AircraftHistoryTracks.Track(points, GAP, from, until, omittedUntil, runs)

    private fun timeline(track: AircraftHistoryTracks.Track) = HistoryTimeline(track, ZoneOffset.UTC)

    private fun flightsOf(track: AircraftHistoryTracks.Track) = timeline(track).flights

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

    /** [hour]'s chunk, owning `[from, hour + HOUR)`. */
    private fun chunk(hour: Long, all: List<TrailPoint>, from: Long = hour): AircraftHourChunk {
        val dto = HistoryTrackHour(hour, from, hour + HOUR, HistoryHourStatus.COVERAGE_FULL, true, emptyList())
        val points = serverPoints(all, from, hour + HOUR)
        if (points.isEmpty()) return AircraftHourChunk.empty(HEX, dto)
        return AircraftHourChunk.of(
            dto,
            HistoryTrackAircraft(aircraftId = HEX.lowercase(), runs = emptyList(), segments = listOf(HistoryTrackSegment(points))),
        )
    }

    private fun paged(
        all: List<TrailPoint>,
        from: Long,
        until: Long,
        load: ReplayLoad = ReplayLoad.loaded(from, until),
        firstChunkFrom: Long = ReplayLoad.hourOf(from),
    ) = HistoryTrackAssembly.track(
        from = from,
        until = until,
        maxGapMs = GAP,
        load = load,
        chunks = (ReplayLoad.hourOf(from) until until step HOUR).map { hour ->
            chunk(hour, all, if (hour == ReplayLoad.hourOf(from)) firstChunkFrom else hour)
        },
        clip = Clip.AIRCRAFT,
    )

    @Test
    fun `F2 a first loaded hour starting a few seconds after the window start does not cut the take-off`() {
        val h0 = BASE + 8 * HOUR
        val windowFrom = h0 + 30 * MIN
        val path = Path(windowFrom + 10_000).at(false, 35_000.0).level(30 * MIN, 35_000.0)
            .climb(25 * MIN, 35_000.0, 1_000.0, 280.0).taxi(10 * MIN)
        // The server's first hour owns time from 5 s after the window start, e.g. its retention cutoff
        val track = paged(path.points, windowFrom, windowFrom + 3 * HOUR, firstChunkFrom = windowFrom + 5_000)
        val flight = flightsOf(track).flights.single()

        track.segments.single().bounds!!.start shouldBe windowFrom + 5_000
        flight.takeOff shouldBe FlightEnd.NotSeen
    }

    @Test
    fun `F3 a flight losing its altitude reports 40 min before an hour not loaded runs into that hour`() {
        val from = BASE + 22 * HOUR
        val h24 = BASE + 24 * HOUR
        val path = Path(BASE + 22 * HOUR + 30 * MIN).at(false, 35_000.0).level(50 * MIN, 35_000.0)
            .move(50 * MIN, 450.0, null)
        val load = ReplayLoad.loaded(from, BASE + 25 * HOUR).with(h24, ReplayLoad.HourState.UNKNOWN)
        val flight = flightsOf(paged(path.points, from, BASE + 25 * HOUR, load)).flights.single()

        assertSoftly {
            flight.end shouldBeGreaterThanOrEqual BASE + 23 * HOUR + 59 * MIN
            flight.landing shouldBe FlightEnd.Cut(h24)
        }
    }

    @Test
    fun `F4 a lone ground report in level flight just before an hour not loaded cuts the landing`() {
        val from = BASE + 22 * HOUR
        val h24 = BASE + 24 * HOUR
        val path = Path(BASE + 22 * HOUR + 30 * MIN).at(false, 35_000.0).level(89 * MIN, 35_000.0)
            .move(30_000, 450.0, true) { 35_000.0 }
            .level(10 * MIN, 35_000.0)
        path.points.single { it.onGround == true }.observedAt shouldBe h24 - 30_000
        val load = ReplayLoad.loaded(from, BASE + 25 * HOUR).with(h24, ReplayLoad.HourState.UNKNOWN)
        val flight = flightsOf(paged(path.points, from, BASE + 25 * HOUR, load)).flights.single()

        flight.landing shouldBe FlightEnd.Cut(h24)
    }

    @Test
    fun `F5 a rejected mid-flight ground report with a geometric altitude has no drawable altitude`() {
        val flap = BASE + 20 * MIN + 30_000
        val path = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0)
            .move(30_000, 450.0, true) { 36_000.0 }
            .level(20 * MIN, 35_000.0)
        val flights = flightsOf(legacy(path.points))
        val flight = flights.flights.single()
        flights.classAt(flap) shouldBe PointClass.UNKNOWN

        val series = flights.series(flight, flight.start, flight.end)
        assertSoftly {
            series.altitude.filterIsInstance<AltitudePiece.Known>()
                .filter { it.fromFeet == 36_000.0 || it.toFeet == 36_000.0 }
                .shouldBeEmpty()
            series.altitude.filterIsInstance<AltitudePiece.Unknown>().any { flap in it.from..it.to } shouldBe true
            series.maxAltitudeFeet shouldBe 35_000.0
        }
    }

    @Test
    fun `F6 a reception gap of exactly 30 minutes splits flights with matching callsigns`() {
        fun flightsWithGap(gapMs: Long): List<HistoryFlights.Flight> {
            val path = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0)
                .skip(gapMs, 450.0).at(false, 35_000.0).level(20 * MIN, 35_000.0)
            val end = path.points.last().observedAt
            val runs = listOf(callsign("DLH1", BASE, BASE + 20 * MIN), callsign("DLH1", BASE + 20 * MIN + gapMs, end))
            return flightsOf(legacy(path.points, runs = runs)).flights
        }

        assertSoftly {
            flightsWithGap(30 * MIN - 1) shouldHaveSize 1
            flightsWithGap(30 * MIN) shouldHaveSize 2
        }
    }

    @Test
    fun `F7 a climb spanning less than 30 s between taxi reports has no speed`() {
        val path = Path(BASE).at(true).move(3 * MIN, 10.0, true, stepMs = 10_000)
            .skip(10_000, 100.0).at(false, 1_000.0)
            .move(20_000, 150.0, false, stepMs = 10_000) { 1_000.0 + 400 * it }
            .move(3 * MIN, 10.0, true, stepMs = 10_000)
        val flight = flightsOf(legacy(path.points)).flights.single()
        (flight.end - flight.start) shouldBe 20_000L

        assertSoftly {
            flight.speeds.shouldBeEmpty()
            flight.fastestKnots shouldBe null
        }
    }

    @Test
    fun `F8 the speed of an edge comes from the shortest window of 30 s or more around it`() {
        // 600 kt from 0 to 9 s, 300 kt after
        fun lat(nm: Double) = 50.0 + nm * NM_DEG
        val p0 = 0.0
        val p9 = p0 + 600.0 * 9_000 / HOUR
        val p19 = p9 + 300.0 * 10_000 / HOUR
        val p39 = p19 + 300.0 * 20_000 / HOUR
        val points = listOf(0L to p0, 9_000L to p9, 19_000L to p19, 39_000L to p39).map { (t, nm) ->
            TrailPoint(lat(nm), LON, 35_000.0, BASE + t, onGround = false)
        }
        val flight = flightsOf(legacy(points)).flights.single()

        // 9 to 39 s spans 30 s at 300 kt; 0 to 39 s would read 369 kt
        flight.speeds.single { it.from == BASE + 9_000 }.knots shouldBe (300.0 plusOrMinus 0.5)
    }

    @Test
    fun `F9 a flight landing 2 min before midnight is not the flight of the next day the aircraft stays parked`() {
        // Last airborne point at 23 58 on DATE
        val path = airlinerFlight(BASE + 23 * HOUR + 58 * MIN - 105 * MIN).move(30 * HOUR, 0.0, true, stepMs = 10 * MIN)
        val timeline = timeline(legacy(path.points, until = BASE + 3 * 24 * HOUR))
        val flight = timeline.flights.flights.single()
        flight.end shouldBe BASE + 23 * HOUR + 58 * MIN

        timeline.flights.around(timeline.day(DATE.plusDays(1)), BASE + 36 * HOUR) shouldBe null
    }

    @Test
    fun `F10 a second flight after a callsign change in a capped track is not capped and has a distance`() {
        val path = Path(BASE).at(false, 35_000.0).level(10 * MIN, 35_000.0)
            .skip(10 * MIN, 450.0).at(false, 35_000.0).level(20 * MIN, 35_000.0)
        val end = path.points.last().observedAt
        val runs = listOf(callsign("DLH1", BASE, BASE + 10 * MIN), callsign("DLH2", BASE + 20 * MIN, end))
        val flights = flightsOf(legacy(path.points, runs = runs, omittedUntil = BASE)).flights
        flights shouldHaveSize 2
        val second = flights[1]
        second.start shouldBe BASE + 20 * MIN

        assertSoftly {
            second.takeOff shouldBe FlightEnd.NotSeen
            second.distanceMeters.shouldNotBeNull()
        }
    }

    @Test
    fun `F18 a single displaced position in cruise gives no speed above the plausible maximum`() {
        val path = Path(BASE).at(false, 35_000.0).level(30 * MIN, 35_000.0)
        val points = path.points.toMutableList()
        // About 180 NM north of where it was
        points[30] = points[30].copy(latitude = points[30].latitude + 3.0)
        val flights = flightsOf(legacy(points))
        val flight = flights.flights.single()
        val series = flights.series(flight, flight.start, flight.end)

        assertSoftly {
            series.speed.filter { it.knots > TrailGaps.MAX_SPEED_KNOTS }.shouldBeEmpty()
            flight.fastestKnots!! shouldBe (450.0 plusOrMinus 22.5)
        }
    }

    @Test
    fun `F4 an unconfirmed ground report exactly 10 min before an hour not loaded cuts the landing`() {
        val from = BASE + 22 * HOUR
        val h24 = BASE + 24 * HOUR
        // Level until 23 49 30, a ground report at 23 50 00, nothing until airborne samples at 23 59 30 and 00 00 00
        val path = Path(BASE + 22 * HOUR + 30 * MIN).at(false, 35_000.0).level(79 * MIN + 30_000, 35_000.0)
            .move(30_000, 450.0, true) { 35_000.0 }
            .skip(9 * MIN, 450.0)
            .level(60_000, 35_000.0)
        path.points.single { it.onGround == true }.observedAt shouldBe h24 - HistoryFlights.CONFIRM_WINDOW_MS
        path.points.takeLast(2).map { it.observedAt } shouldBe listOf(h24 - 30_000, h24)
        val load = ReplayLoad.loaded(from, BASE + 25 * HOUR).with(h24, ReplayLoad.HourState.UNKNOWN)
        val flights = flightsOf(paged(path.points, from, BASE + 25 * HOUR, load)).flights

        withClue("flights: $flights") {
            flights.last().landing shouldBe FlightEnd.Cut(h24)
        }
    }

    @Test
    fun `F24 a single displaced position in cruise does not add its jump to the distance flown`() {
        val path = Path(BASE).at(false, 35_000.0).level(30 * MIN, 35_000.0)
        val undisturbed = flightsOf(legacy(path.points)).flights.single().distanceMeters!!
        val points = path.points.toMutableList()
        // About 180 NM north of where it was
        points[30] = points[30].copy(latitude = points[30].latitude + 3.0)
        val flight = flightsOf(legacy(points)).flights.single()

        withClue("undisturbed $undisturbed m") {
            flight.distanceMeters!! shouldBe (undisturbed plusOrMinus undisturbed * 0.05)
        }
    }

    companion object {
        private const val HEX = "3C6444"
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        private const val GAP = 300_000L
        private const val LON = 8.0
        private const val EARTH_RADIUS_NM = 3_440.065
        private const val NM_DEG = 180.0 / (PI * EARTH_RADIUS_NM)

        /** 2026-11-14T00:00Z. */
        private val BASE = Instant.parse("2026-11-14T00:00:00Z").toEpochMilli()
        private val DATE = LocalDate.of(2026, 11, 14)
    }
}

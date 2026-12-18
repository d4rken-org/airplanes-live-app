package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.HistoryFlights.AltitudePiece
import eu.darken.apl.map.core.HistoryFlights.LegBounds
import eu.darken.apl.map.core.HistoryTrackAssembly.Clip
import eu.darken.apl.server.api.HistoryHourStatus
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
    }

    /** Ground, taxi 20 min, take off 20.5 min after [start], land 105 min after it, taxi 10 min. */
    private fun airlinerFlight(start: Long) = Path(start).at(true).taxi(20 * MIN).airliner().taxi(10 * MIN)

    private fun cruiseWithGap(gapMs: Long) = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0)
        .skip(gapMs, 450.0).at(false, 35_000.0).level(20 * MIN, 35_000.0)

    private fun legacy(
        points: List<TrailPoint>,
        from: Long = points.first().observedAt - HOUR,
        until: Long = points.last().observedAt + HOUR,
        omittedUntil: Long? = null,
    ) = AircraftHistoryTracks.Track(points, GAP, from, until, omittedUntil)

    private fun timeline(track: AircraftHistoryTracks.Track, zone: ZoneId = ZoneOffset.UTC) = HistoryTimeline(track, zone)

    private fun firstAirborne(points: List<TrailPoint>) = points.first { it.onGround == false }
    private fun lastAirborne(points: List<TrailPoint>) = points.last { it.onGround == false }

    private fun meridianMeters(a: TrailPoint, b: TrailPoint) = Math.toRadians(b.latitude - a.latitude) * EARTH_RADIUS_NM * 1_852.0

    private fun point(at: Long, onGround: Boolean?, feet: Double?) = TrailPoint(50.0, LON, feet, at, onGround)

    /** As the server reports [points]: from the first to the last not reported on the ground. */
    private fun legOf(points: List<TrailPoint>, ongoing: Boolean = false): LegBounds {
        val airborne = points.filter { it.onGround != true }
        return LegBounds(airborne.first().observedAt, airborne.last().observedAt, airborne.size, ongoing)
    }

    private fun legFlight(
        track: AircraftHistoryTracks.Track,
        leg: LegBounds,
        from: Long = track.from,
        until: Long = track.until,
        zone: ZoneId = ZoneOffset.UTC,
    ) = HistoryFlights.legFlight(timeline(track, zone), leg, from, until)

    @Test
    fun `leg members are its points not reported on the ground, from firstAt to lastAt, one per time`() {
        val points = listOf(
            point(BASE - MIN, false, 800.0),
            point(BASE, null, 1_000.0),
            point(BASE + 30_000, false, 1_500.0),
            point(BASE + 30_000, false, 9_999.0),
            point(BASE + 60_000, true, 400.0),
            point(BASE + 90_000, false, 1_200.0),
            point(BASE + 120_000, false, 1_300.0),
            point(BASE + 150_000, true, null),
        )
        val flight = legFlight(legacy(points), LegBounds(BASE, BASE + 90_000, pointCount = 3, ongoing = false))

        flight.memberCount shouldBe 3
        flight.firstMemberAt shouldBe BASE
        flight.lastMemberAt shouldBe BASE + 90_000
        flight.highestFeet shouldBe 1_500.0
        flight.capped shouldBe false
        flight.drawnEnd shouldBe BASE + 90_000
        flight.rangeStart shouldBe BASE - PAD
        flight.rangeEnd shouldBe BASE + 90_000 + PAD
        flight.series.altitude shouldBe listOf(
            AltitudePiece.Known(BASE - MIN, BASE, 800.0, 1_000.0),
            AltitudePiece.Known(BASE, BASE + 30_000, 1_000.0, 1_500.0),
            AltitudePiece.Known(BASE + 30_000, BASE + 60_000, 1_500.0, 0.0),
            AltitudePiece.Known(BASE + 60_000, BASE + 90_000, 0.0, 1_200.0),
            AltitudePiece.Known(BASE + 90_000, BASE + 120_000, 1_200.0, 1_300.0),
            AltitudePiece.Known(BASE + 120_000, BASE + 150_000, 1_300.0, 0.0),
        )
    }

    @Test
    fun `leg members are owned, a neighbour outside its segment's bounds is none`() {
        val segment = AircraftHistoryTracks.Segment(
            listOf(
                HistoryPoint(point(BASE - 30_000, false, 900.0), Provenance.HALO),
                HistoryPoint(point(BASE, false, 1_000.0), Provenance.OBSERVED),
                HistoryPoint(point(BASE + MIN, false, 1_100.0), Provenance.OBSERVED),
                HistoryPoint(point(BASE + 2 * MIN, false, 1_200.0), Provenance.OBSERVED),
                HistoryPoint(point(BASE + 2 * MIN + 30_000, false, 1_300.0), Provenance.OBSERVED),
            ),
            AircraftHistoryTracks.Bounds(BASE, BASE + 2 * MIN),
        )
        val track = AircraftHistoryTracks.Track(GAP, BASE - HOUR, BASE + HOUR, listOf(segment))
        val flight = legFlight(track, LegBounds(BASE - 30_000, BASE + 2 * MIN + 30_000, pointCount = 5, ongoing = false))

        flight.memberCount shouldBe 3
        flight.firstMemberAt shouldBe BASE
        flight.lastMemberAt shouldBe BASE + 2 * MIN
        flight.highestFeet shouldBe 1_200.0
        flight.series.altitude shouldBe listOf(
            AltitudePiece.Known(BASE, BASE + MIN, 1_000.0, 1_100.0),
            AltitudePiece.Known(BASE + MIN, BASE + 2 * MIN, 1_100.0, 1_200.0),
        )
    }

    /** [hour]'s chunk for [HEX] as a track page delivers it, [points] its one segment, neighbours included. */
    private fun chunk(hour: Long, points: List<TrailPoint>) = AircraftHourChunk.of(
        HistoryTrackHour(hour, hour, hour + HOUR, HistoryHourStatus.COVERAGE_FULL, true, emptyList()),
        HistoryTrackAircraft(aircraftId = HEX.lowercase(), runs = emptyList(), segments = listOf(HistoryTrackSegment(points))),
    )

    @Test
    fun `a neighbour at the next hour's start is no member until that hour loads, then counted once`() {
        val hour = BASE + 10 * HOUR
        val from = hour
        val until = hour + 2 * HOUR
        // Airborne at 5,000 ft from :30 to :59, the page's neighbour at the next hour's start much higher
        val inHour = (30L..59L).map { TrailPoint(50.0, LON, 5_000.0, hour + it * MIN, onGround = false) }
        val boundary = TrailPoint(50.0, LON, 40_000.0, hour + HOUR, onGround = false)
        val nextHour = (61L..70L).map { TrailPoint(50.0, LON, 5_000.0, hour + it * MIN, onGround = false) }
        val leg = LegBounds(hour + 30 * MIN, hour + HOUR, pointCount = 31, ongoing = false)
        val ongoing = LegBounds(hour + 30 * MIN, hour + 50 * MIN, pointCount = 21, ongoing = true)

        val oneHour = HistoryTrackAssembly.track(
            from = from,
            until = until,
            maxGapMs = GAP,
            load = ReplayLoad(from, until, hours = mapOf(hour to ReplayLoad.HourState.LOADED)),
            chunks = listOf(chunk(hour, inHour + boundary)),
            clip = Clip.AIRCRAFT,
        )
        legFlight(oneHour, leg).let {
            it.memberCount shouldBe 30
            it.lastMemberAt shouldBe hour + 59 * MIN
            it.highestFeet shouldBe 5_000.0
        }
        legFlight(oneHour, ongoing).drawnEnd shouldBe hour + 59 * MIN

        val twoHours = HistoryTrackAssembly.track(
            from = from,
            until = until,
            maxGapMs = GAP,
            load = ReplayLoad.loaded(from, until),
            chunks = listOf(chunk(hour, inHour + boundary), chunk(hour + HOUR, listOf(inHour.last(), boundary) + nextHour)),
            clip = Clip.AIRCRAFT,
        )
        legFlight(twoHours, leg).let {
            it.memberCount shouldBe 31
            it.lastMemberAt shouldBe hour + HOUR
            it.highestFeet shouldBe 40_000.0
        }
    }

    @Test
    fun `leg speeds in a turn with points 10 s apart come from windows of 30 s or more`() {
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
        val track = legacy(points)
        val flight = legFlight(track, legOf(points))

        // The 6 s edge alone reads near 500 kt
        (timeline(track).positionAt(BASE + 17_000)!!.speedKnots!! > 450) shouldBe true
        flight.speeds shouldHaveSize 30
        flight.speeds.forEach { piece ->
            piece.knots shouldBeGreaterThan 250.0
            piece.knots shouldBeLessThan 345.0
        }
        flight.fastestKnots shouldBe flight.speeds.maxOf { it.knots }
        flight.series.speed shouldBe flight.speeds
    }

    @Test
    fun `an airborne altitude below sea level stays negative in the leg's graph`() {
        val path = Path(BASE).at(true).taxi(10 * MIN).skip(30_000, 140.0).at(false, -11.0)
            .climb(10 * MIN, -11.0, 5_000.0).level(10 * MIN, 5_000.0, 250.0).climb(10 * MIN, 5_000.0, 1_000.0).taxi(5 * MIN)

        val series = legFlight(legacy(path.points), legOf(path.points)).series

        series.minAltitudeFeet shouldBe -11.0
        series.altitude shouldContain AltitudePiece.Known(BASE + 10 * MIN, BASE + 10 * MIN + 30_000, 0.0, -11.0)
    }

    @Test
    fun `points without altitude inside a leg are one unknown span in its graph`() {
        val path = Path(BASE).at(false, 35_000.0).level(10 * MIN, 35_000.0).move(2 * MIN, 450.0, null).level(10 * MIN, 35_000.0)

        val series = legFlight(legacy(path.points), legOf(path.points)).series

        series.altitude.filterIsInstance<AltitudePiece.Unknown>() shouldBe listOf(
            AltitudePiece.Unknown(BASE + 10 * MIN, BASE + 12 * MIN + 30_000),
        )
        series.altitude.filterIsInstance<AltitudePiece.Gap>().shouldBeEmpty()
        series.maxAltitudeFeet shouldBe 35_000.0
    }

    @Test
    fun `leg figures skip a displaced position's jump there and back, in distance and speed`() {
        val original = airlinerFlight(BASE).points
        val displaced = original.indexOfFirst { it.observedAt == BASE + 60 * MIN }
        val points = original.mapIndexed { i, point -> if (i == displaced) point.copy(latitude = point.latitude + 0.5) else point }
        val flight = legFlight(legacy(points), legOf(points))

        // The meridian flown, less the two edges around the displaced position
        val skipped = meridianMeters(original[displaced - 1], original[displaced + 1])
        flight.distanceMeters!! shouldBe (meridianMeters(firstAirborne(points), lastAirborne(points)) - skipped plusOrMinus 1.0)
        flight.distanceMeters!! shouldBeLessThan meridianMeters(firstAirborne(points), lastAirborne(points))
        flight.highestFeet shouldBe 35_000.0
        flight.fastestKnots!! shouldBe (450.0 plusOrMinus 0.01)
        flight.speeds.none { it.from == original[displaced - 1].observedAt || it.from == original[displaced].observedAt } shouldBe true
        flight.speeds.size shouldBe flight.memberCount - 3
        flight.series.speed shouldBe flight.speeds
    }

    @Test
    fun `leg series draws members at their altitude, ground at 0 around them, a reception gap as a gap`() {
        val points = Path(BASE).at(true, 400.0).taxi(10 * MIN, feet = 400.0)
            .skip(30_000, 140.0).at(false, 1_000.0).climb(10 * MIN, 1_000.0, 6_000.0)
            .skip(7 * MIN, 250.0).at(false, 6_000.0).level(10 * MIN, 6_000.0, 250.0).climb(10 * MIN, 6_000.0, 1_000.0)
            .taxi(5 * MIN, feet = 400.0)
            .points
        val leg = legOf(points)
        val flight = legFlight(legacy(points), leg)
        val altitude = flight.series.altitude

        leg.firstAt shouldBe BASE + 10 * MIN + 30_000
        flight.rangeStart shouldBe leg.firstAt - PAD
        flight.rangeEnd shouldBe leg.lastAt + PAD
        altitude.first() shouldBe AltitudePiece.Known(flight.rangeStart, flight.rangeStart + 30_000, 0.0, 0.0)
        altitude.filterIsInstance<AltitudePiece.Known>().filter { it.to < leg.firstAt }
            .forEach { it.fromFeet shouldBe 0.0; it.toFeet shouldBe 0.0 }
        altitude shouldContain AltitudePiece.Known(BASE + 10 * MIN, leg.firstAt, 0.0, 1_000.0)
        altitude shouldContain AltitudePiece.Known(leg.firstAt, leg.firstAt + 30_000, 1_000.0, 1_250.0)
        altitude.filterIsInstance<AltitudePiece.Gap>() shouldBe listOf(AltitudePiece.Gap(BASE + 20 * MIN + 30_000, BASE + 27 * MIN + 30_000))
        altitude.last() shouldBe AltitudePiece.Known(flight.rangeEnd - 30_000, flight.rangeEnd, 0.0, 0.0)
        flight.series.maxAltitudeFeet shouldBe 6_000.0
        flight.series.minAltitudeFeet shouldBe 0.0
        flight.highestFeet shouldBe 6_000.0
    }

    @Test
    fun `an ongoing leg draws to the newest point after lastAt, never past the session, its figures end at lastAt`() {
        val points = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0).points
        val lastAt = BASE + 18 * MIN
        val track = legacy(points)
        val ongoing = legFlight(track, LegBounds(BASE, lastAt, pointCount = 37, ongoing = true))
        val ended = legFlight(track, LegBounds(BASE, lastAt, pointCount = 37, ongoing = false))

        ongoing.drawnEnd shouldBe BASE + 20 * MIN
        ongoing.rangeEnd shouldBe BASE + 20 * MIN + PAD
        ongoing.series.altitude.last().to shouldBe BASE + 20 * MIN
        ongoing.memberCount shouldBe 37
        ongoing.lastMemberAt shouldBe lastAt
        ongoing.distanceMeters shouldBe ended.distanceMeters
        ongoing.speeds shouldBe ended.speeds

        ended.drawnEnd shouldBe lastAt
        ended.rangeEnd shouldBe lastAt + PAD

        val clipped = legFlight(track, LegBounds(BASE, lastAt, pointCount = 37, ongoing = true), until = BASE + 19 * MIN)
        clipped.drawnEnd shouldBe BASE + 18 * MIN + 30_000
        clipped.rangeEnd shouldBe BASE + 19 * MIN
    }

    @Test
    fun `a leg's range is clamped to the session on both sides, the graph interpolated at the edges`() {
        // 500 ft plus 250 ft every 30 s for 30 min, then level
        val points = Path(BASE).at(false, 500.0).climb(30 * MIN, 500.0, 15_500.0).level(30 * MIN, 15_500.0, 250.0).points
        val from = BASE + 5 * MIN + 10_000
        val until = BASE + 20 * MIN + 10_000
        val flight = legFlight(legacy(points), legOf(points), from = from, until = until)

        flight.rangeStart shouldBe from
        flight.rangeEnd shouldBe until
        val first = flight.series.altitude.first() as AltitudePiece.Known
        first.from shouldBe from
        first.fromFeet shouldBe (3_083.333 plusOrMinus 0.001)
        first.to shouldBe BASE + 5 * MIN + 30_000
        first.toFeet shouldBe (3_250.0 plusOrMinus 0.001)
        val last = flight.series.altitude.last() as AltitudePiece.Known
        last.from shouldBe BASE + 20 * MIN
        last.fromFeet shouldBe (10_500.0 plusOrMinus 0.001)
        last.to shouldBe until
        last.toFeet shouldBe (10_583.333 plusOrMinus 0.001)
        flight.series.speed.first().from shouldBe from
        flight.series.speed.last().to shouldBe until
        flight.memberCount shouldBe points.size
        flight.highestFeet shouldBe 15_500.0
    }

    @Test
    fun `a leg across local midnight is drawn whole, not cut at midnight`() {
        val date = LocalDate.of(2026, 11, 14)
        val start = LocalDateTime.of(date, LocalTime.of(22, 30)).atZone(BERLIN).toInstant().toEpochMilli()
        val points = airlinerFlight(start).points
        val track = legacy(points)
        val leg = legOf(points)
        val flight = legFlight(track, leg, zone = BERLIN)
        val midnight = timeline(track, BERLIN).day(date).end

        (leg.firstAt < midnight && leg.lastAt > midnight) shouldBe true
        flight.rangeStart shouldBe leg.firstAt - PAD
        flight.rangeEnd shouldBe leg.lastAt + PAD
        flight.series.altitude.first().from shouldBe flight.rangeStart
        flight.series.altitude.last().to shouldBe flight.rangeEnd
        flight.series.speed.last().to shouldBe leg.lastAt
        flight.distanceMeters!! shouldBe (meridianMeters(firstAirborne(points), lastAirborne(points)) plusOrMinus 1.0)
    }

    @Test
    fun `a leg over a 40 min reception gap is one flight`() {
        val points = cruiseWithGap(40 * MIN).points
        val flight = legFlight(legacy(points), legOf(points))

        flight.memberCount shouldBe points.size
        flight.distanceMeters!! shouldBe (meridianMeters(points.first(), points.last()) plusOrMinus 1.0)
        flight.highestFeet shouldBe 35_000.0
        flight.fastestKnots!! shouldBe (450.0 plusOrMinus 0.01)
        flight.speeds.none { it.from == BASE + 20 * MIN } shouldBe true
        flight.series.altitude.filterIsInstance<AltitudePiece.Gap>() shouldBe listOf(AltitudePiece.Gap(BASE + 20 * MIN, BASE + 60 * MIN))
    }

    @Test
    fun `a leg without climb or speed evidence keeps its figures and graph`() {
        val points = Path(BASE).at(false, 1_000.0).move(20 * MIN, 20.0, false) { 1_000.0 }.points
        val flight = legFlight(legacy(points), legOf(points))

        flight.memberCount shouldBe points.size
        flight.highestFeet shouldBe 1_000.0
        flight.fastestKnots!! shouldBe (20.0 plusOrMinus 0.01)
        flight.distanceMeters!! shouldBe (meridianMeters(points.first(), points.last()) plusOrMinus 1.0)
        flight.series.altitude.all { it is AltitudePiece.Known } shouldBe true
        flight.series.maxAltitudeFeet shouldBe 1_000.0
        flight.series.minAltitudeFeet shouldBe 1_000.0
    }

    @Test
    fun `a leg reports whether points the cap dropped reach into it`() {
        val all = Path(BASE).at(false, 35_000.0).level(20 * MIN, 35_000.0).points
        val leg = LegBounds(BASE + 5 * MIN, BASE + 15 * MIN, pointCount = 21, ongoing = false)
        fun flightCappedAt(omittedUntil: Long?): HistoryFlights.LegFlight {
            val kept = all.filter { omittedUntil == null || it.observedAt >= omittedUntil }
            return legFlight(legacy(kept, from = BASE - HOUR, omittedUntil = omittedUntil), leg)
        }

        val into = flightCappedAt(BASE + 10 * MIN)
        into.capped shouldBe true
        into.memberCount shouldBe 11
        into.firstMemberAt shouldBe BASE + 10 * MIN
        into.lastMemberAt shouldBe BASE + 15 * MIN

        val before = flightCappedAt(BASE + 2 * MIN)
        before.capped shouldBe false
        before.memberCount shouldBe 21
        before.firstMemberAt shouldBe BASE + 5 * MIN
        before.lastMemberAt shouldBe BASE + 15 * MIN

        flightCappedAt(null).capped shouldBe false
    }

    companion object {
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        private const val GAP = 300_000L
        private const val PAD = HistoryFlights.PAD_MS
        private const val LON = 8.0
        private const val HEX = "3C6444"
        private const val EARTH_RADIUS_NM = 3_440.065

        /** Degrees of latitude per nautical mile, on the sphere distances are measured on. */
        private const val NM_DEG = 180.0 / (PI * EARTH_RADIUS_NM)
        private val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")

        /** 2026-11-14T00:00Z. */
        private val BASE = Instant.parse("2026-11-14T00:00:00Z").toEpochMilli()
    }
}

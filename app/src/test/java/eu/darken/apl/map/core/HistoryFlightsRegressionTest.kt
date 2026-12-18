package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryFlights.LegBounds
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant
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

        fun level(durationMs: Long, feet: Double, knots: Double = 450.0) = move(durationMs, knots, false) { feet }
    }

    private fun legacy(points: List<TrailPoint>) =
        AircraftHistoryTracks.Track(points, GAP, points.first().observedAt - HOUR, points.last().observedAt + HOUR)

    /** The leg of [points]' airborne ones, as the server reports it. */
    private fun legFlight(points: List<TrailPoint>): HistoryFlights.LegFlight {
        val airborne = points.filter { it.onGround != true }
        val leg = LegBounds(airborne.first().observedAt, airborne.last().observedAt, airborne.size, ongoing = false)
        val track = legacy(points)
        return HistoryFlights.legFlight(HistoryTimeline(track, ZoneOffset.UTC), leg, track.from, track.until)
    }

    @Test
    fun `F7 a climb spanning less than 30 s between taxi reports has no speed`() {
        val path = Path(BASE).at(true).move(3 * MIN, 10.0, true, stepMs = 10_000)
            .skip(10_000, 100.0).at(false, 1_000.0)
            .move(20_000, 150.0, false, stepMs = 10_000) { 1_000.0 + 400 * it }
            .move(3 * MIN, 10.0, true, stepMs = 10_000)
        val flight = legFlight(path.points)
        flight.memberCount shouldBe 3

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
        val flight = legFlight(points)

        // 9 to 39 s spans 30 s at 300 kt; 0 to 39 s would read 369 kt
        flight.speeds.single { it.from == BASE + 9_000 }.knots shouldBe (300.0 plusOrMinus 0.5)
    }

    @Test
    fun `F18 a single displaced position in cruise gives no speed above the plausible maximum`() {
        val path = Path(BASE).at(false, 35_000.0).level(30 * MIN, 35_000.0)
        val points = path.points.toMutableList()
        // About 180 NM north of where it was
        points[30] = points[30].copy(latitude = points[30].latitude + 3.0)
        val flight = legFlight(points)

        assertSoftly {
            flight.series.speed.filter { it.knots > TrailGaps.MAX_SPEED_KNOTS }.shouldBeEmpty()
            flight.fastestKnots!! shouldBe (450.0 plusOrMinus 22.5)
        }
    }

    @Test
    fun `F24 a single displaced position in cruise does not add its jump to the distance flown`() {
        val path = Path(BASE).at(false, 35_000.0).level(30 * MIN, 35_000.0)
        val undisturbed = legFlight(path.points).distanceMeters!!
        val points = path.points.toMutableList()
        // About 180 NM north of where it was
        points[30] = points[30].copy(latitude = points[30].latitude + 3.0)
        val flight = legFlight(points)

        withClue("undisturbed $undisturbed m") {
            flight.distanceMeters!! shouldBe (undisturbed plusOrMinus undisturbed * 0.05)
        }
    }

    companion object {
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        private const val GAP = 300_000L
        private const val LON = 8.0
        private const val EARTH_RADIUS_NM = 3_440.065
        private const val NM_DEG = 180.0 / (PI * EARTH_RADIUS_NM)

        /** 2026-11-14T00:00Z. */
        private val BASE = Instant.parse("2026-11-14T00:00:00Z").toEpochMilli()
    }
}

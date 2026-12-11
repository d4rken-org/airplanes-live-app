package eu.darken.apl.map.core

import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.PathPoint
import eu.darken.apl.common.flight.PredictedPath
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.geo.Spherical
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant

class PredictedPathTest : BaseTest() {

    private fun p(lat: Double, lon: Double) = PathPoint(lat, lon)

    private fun airport(icao: String, lat: Double?, lon: Double?) =
        Airport(icaoCode = icao, iataCode = null, name = null, countryName = null, latitude = lat, longitude = lon)

    private val jfk = airport("KJFK", 0.0, 11.0)

    private fun route(destination: Airport? = jfk) =
        FlightRoute(callsign = "DLH1", origin = airport("EDDF", 0.0, 0.0), destination = destination, seenAt = Instant.EPOCH)

    /** Along the equator eastward, about 111 km a degree, with nothing observed between longitude 3 and 6. */
    private val segmentA = listOf(p(0.0, 0.0), p(0.0, 1.0), p(0.0, 2.0), p(0.0, 3.0))
    private val segmentB = listOf(p(0.0, 6.0), p(0.0, 7.0), p(0.0, 8.0), p(0.0, 9.0), p(0.0, 10.0))
    private val eastward = listOf(segmentA, segmentB)

    private fun serverPath(segments: List<List<PathPoint>> = eastward, icao: String = "KJFK") =
        PredictedPath(segments = segments, flownAt = Instant.EPOCH, destinationIcao = icao)

    private fun gate(
        callsign: String? = "DLH1",
        route: FlightRoute? = route(),
        progress: RouteProgress = RouteProgress.Airborne(0.15f),
        lat: Double? = 0.05,
        lon: Double? = 1.5,
        track: Double? = 90.0,
        onGround: Boolean? = false,
        path: PredictedPath? = serverPath(),
        enabled: Boolean = true,
        isPro: Boolean = true,
        replaying: Boolean = false,
    ) = predictedLine(
        hex = "abc123",
        callsign = callsign,
        route = route,
        progress = progress,
        latitude = lat,
        longitude = lon,
        trackDegrees = track,
        onGround = onGround,
        serverPath = path,
        enabled = enabled,
        isPro = isPro,
        replaying = replaying,
    )

    private val greatCircleToJfk = PredictedLine.GreatCircle("abc123", "DLH1", p(0.0, 11.0))

    // Gate

    @Test
    fun `server path is used when on it and flying along it`() {
        gate() shouldBe PredictedLine.Path("abc123", "DLH1", eastward, p(0.0, 11.0))
    }

    @Test
    fun `server path destination is compared ignoring case and whitespace`() {
        gate(path = serverPath(icao = " kjfk ")).shouldBeInstanceOf<PredictedLine.Path>()
    }

    @Test
    fun `line carries the hex and the normalized callsign`() {
        val path = gate(callsign = " dlh1 ")!!
        path.hex shouldBe "abc123"
        path.callsign shouldBe "DLH1"

        val circle = gate(callsign = " dlh1 ", path = null)!!
        circle.hex shouldBe "abc123"
        circle.callsign shouldBe "DLH1"
    }

    @Test
    fun `destination mismatch falls back to the great circle`() {
        gate(path = serverPath(icao = "KBOS")) shouldBe greatCircleToJfk
        gate(path = serverPath(icao = "KBOS"), progress = RouteProgress.Unknown).shouldBeNull()
    }

    @Test
    fun `on ground or unknown ground state falls back to the great circle`() {
        gate(onGround = true) shouldBe greatCircleToJfk
        gate(onGround = null) shouldBe greatCircleToJfk
        gate(onGround = true, progress = RouteProgress.Unknown).shouldBeNull()
        gate(onGround = null, progress = RouteProgress.Unknown).shouldBeNull()
    }

    @Test
    fun `within 25 km of the path is on it, farther falls back to the great circle`() {
        // 0.2 degrees is about 22 km, 0.3 about 33 km
        gate(lat = 0.2).shouldBeInstanceOf<PredictedLine.Path>()
        gate(lat = 0.3) shouldBe greatCircleToJfk
        gate(lat = 0.3, progress = RouteProgress.Unknown).shouldBeNull()
    }

    @Test
    fun `flying against the path direction falls back to the great circle`() {
        val westward = listOf(segmentB.reversed(), segmentA.reversed())
        gate(path = serverPath(westward)) shouldBe greatCircleToJfk
        gate(path = serverPath(westward), progress = RouteProgress.Unknown).shouldBeNull()
    }

    @Test
    fun `track off both the path and the destination is nothing`() {
        gate(track = 200.0).shouldBeNull()
    }

    @Test
    fun `heading is compared on the circle`() {
        val northward = listOf(listOf(p(0.0, 5.0), p(1.0, 5.0), p(2.0, 5.0)))
        fun northGate(track: Double) = gate(
            route = route(airport("KJFK", 10.0, 5.0)),
            path = serverPath(northward),
            progress = RouteProgress.Unknown,
            lat = 0.5,
            lon = 5.05,
            track = track,
        )
        northGate(350.0).shouldBeInstanceOf<PredictedLine.Path>()
        northGate(10.0).shouldBeInstanceOf<PredictedLine.Path>()
        northGate(270.0).shouldBeInstanceOf<PredictedLine.Path>()
        northGate(265.0).shouldBeNull()
        northGate(95.0).shouldBeNull()
    }

    @Test
    fun `heading is not checked within 40 km of the destination`() {
        // About 33 km short of the destination, flying away from it
        val near = route(airport("KJFK", 0.0, 10.2))
        gate(route = near, lat = 0.0, lon = 9.9, track = 270.0).shouldBeInstanceOf<PredictedLine.Path>()
        gate(route = near, lat = 0.0, lon = 9.9, track = 270.0, path = null)
            .shouldBeInstanceOf<PredictedLine.GreatCircle>()
    }

    @Test
    fun `unknown destination coordinates still allow the server path but always check the heading`() {
        val unknown = route(airport("KJFK", null, null))
        gate(route = unknown) shouldBe PredictedLine.Path("abc123", "DLH1", eastward, null)
        gate(route = unknown, track = 270.0).shouldBeNull()
        gate(route = unknown, lat = 0.0, lon = 9.9, track = 270.0).shouldBeNull()
        gate(route = route(airport("KJFK", 95.0, 11.0))) shouldBe PredictedLine.Path("abc123", "DLH1", eastward, null)
    }

    @Test
    fun `an aircraft in the gap between two segments is on the path`() {
        // About 167 km from both segment ends, 5.5 km from the chord between them
        gate(lat = 0.05, lon = 4.5, progress = RouteProgress.Unknown).shouldBeInstanceOf<PredictedLine.Path>()
    }

    @Test
    fun `an aircraft near a single cut point first segment and heading for it is on the path`() {
        // About 22 km short of the cut point, the next segment about 210 km ahead
        val segments = listOf(listOf(p(0.0, 4.3)), segmentB)
        gate(path = serverPath(segments), lat = 0.0, lon = 4.1, progress = RouteProgress.Unknown) shouldBe
                PredictedLine.Path("abc123", "DLH1", segments, p(0.0, 11.0))
    }

    @Test
    fun `server path works across the date line`() {
        val segments = listOf(listOf(p(10.0, 179.0), p(10.0, 179.5), p(10.0, -179.5), p(10.0, -179.0)))
        gate(
            route = route(airport("KJFK", 10.0, -170.0)),
            path = serverPath(segments),
            lat = 10.02,
            lon = 179.8,
        ).shouldBeInstanceOf<PredictedLine.Path>()
    }

    @Test
    fun `on a long gap chord the heading is compared with the chord's course at the aircraft`() {
        val start = p(70.0, -60.0)
        val end = p(70.0, 60.0)
        val segments = listOf(
            listOf(p(70.0, -62.0), start),
            listOf(end, p(69.5, 61.0), p(69.0, 62.0)),
        )
        val (lat, lon) = Spherical.intermediate(start.latitude, start.longitude, end.latitude, end.longitude, 0.9)
        val localCourse = Math.toDegrees(Spherical.bearingRad(lat, lon, end.latitude, end.longitude))
        val startCourse = Math.toDegrees(
            Spherical.bearingRad(start.latitude, start.longitude, end.latitude, end.longitude)
        )
        // About 32 at the chord's start and 143 at the aircraft
        (localCourse - startCourse) shouldBeGreaterThan 90.0

        gate(
            route = route(airport("KJFK", 68.0, 70.0)),
            progress = RouteProgress.Unknown,
            path = serverPath(segments),
            lat = lat,
            lon = lon,
            track = localCourse,
        ) shouldBe PredictedLine.Path("abc123", "DLH1", segments, p(68.0, 70.0))
    }

    @Test
    fun `on a long gap chord flying against the chord's course at the aircraft is not on the path`() {
        val start = p(70.0, -60.0)
        val end = p(70.0, 60.0)
        val segments = listOf(
            listOf(p(70.0, -62.0), start),
            listOf(end, p(69.5, 61.0), p(69.0, 62.0)),
        )
        val (lat, lon) = Spherical.intermediate(start.latitude, start.longitude, end.latitude, end.longitude, 0.9)
        val localCourse = Math.toDegrees(Spherical.bearingRad(lat, lon, end.latitude, end.longitude))

        gate(
            route = route(airport("KJFK", 68.0, 70.0)),
            progress = RouteProgress.Unknown,
            path = serverPath(segments),
            lat = lat,
            lon = lon,
            track = (localCourse + 180.0) % 360.0,
        ).shouldBeNull()
    }

    @Test
    fun `great circle only when airborne`() {
        gate(path = null) shouldBe greatCircleToJfk
        gate(path = null, progress = RouteProgress.AtOrigin).shouldBeNull()
        gate(path = null, progress = RouteProgress.AtDestination).shouldBeNull()
        gate(path = null, progress = RouteProgress.Unknown).shouldBeNull()
    }

    @Test
    fun `great circle only when the track is within 90 degrees of the bearing`() {
        gate(path = null, track = 170.0) shouldBe greatCircleToJfk
        gate(path = null, track = 185.0).shouldBeNull()
    }

    @Test
    fun `round trip flying back toward the origin gets nothing`() {
        gate(lat = 0.0, lon = 5.0, track = 270.0, progress = RouteProgress.Airborne(0.45f)).shouldBeNull()
        gate(lat = 0.0, lon = 5.0, track = 270.0, progress = RouteProgress.Airborne(0.45f), path = null).shouldBeNull()
    }

    @Test
    fun `without a track only near the destination`() {
        gate(track = null).shouldBeNull()
        gate(track = null, path = null).shouldBeNull()
        // About 22 km short of the destination
        gate(track = null, path = null, lat = 0.0, lon = 10.8) shouldBe greatCircleToJfk
    }

    @Test
    fun `nothing when off, not Pro, replaying or missing data`() {
        gate(enabled = false).shouldBeNull()
        gate(isPro = false).shouldBeNull()
        gate(replaying = true).shouldBeNull()
        gate(callsign = null).shouldBeNull()
        gate(callsign = "  ").shouldBeNull()
        gate(route = null).shouldBeNull()
        gate(route = route(destination = null)).shouldBeNull()
        gate(lat = null).shouldBeNull()
        gate(lon = null).shouldBeNull()
        gate(lat = 95.0).shouldBeNull()
        gate(lon = Double.NaN).shouldBeNull()
    }

    // Geometry

    private fun pathLine(segments: List<List<PathPoint>> = eastward, destination: PathPoint? = p(0.0, 11.0)) =
        PredictedLine.Path("abc123", "DLH1", segments, destination)

    private val connector = listOf(p(0.0, 10.0), p(0.0, 11.0))

    @Test
    fun `before the first point the whole first segment is kept`() {
        val shape = predictedLineShape(pathLine(), 0.01, -0.5)
        shape.edgeIndex shouldBe 0
        shape.firstVertex shouldBe 0
        shape.lines shouldBe listOf(listOf(p(0.01, -0.5)) + segmentA, segmentB, connector)
    }

    @Test
    fun `mid path drops the points behind`() {
        val shape = predictedLineShape(pathLine(), 0.02, 1.5)
        shape.edgeIndex shouldBe 1
        shape.firstVertex shouldBe 2
        shape.lines shouldBe listOf(listOf(p(0.02, 1.5), p(0.0, 2.0), p(0.0, 3.0)), segmentB, connector)
    }

    @Test
    fun `segments stay separate lines`() {
        val shape = predictedLineShape(pathLine(), 0.02, 1.5)
        shape.lines.forEach { line ->
            line.zipWithNext().none { (a, b) -> a == p(0.0, 3.0) && b == p(0.0, 6.0) } shouldBe true
        }
    }

    @Test
    fun `in a gap the aircraft joins the next segment`() {
        val shape = predictedLineShape(pathLine(), 0.02, 4.5)
        shape.edgeIndex shouldBe 3
        // The first point of the second segment
        shape.firstVertex shouldBe 4
        shape.lines shouldBe listOf(listOf(p(0.02, 4.5)) + segmentB, connector)
    }

    @Test
    fun `a single cut point first segment is drawn up to it, then the next segment`() {
        val line = pathLine(listOf(listOf(p(0.0, 4.3)), segmentB), destination = p(0.0, 10.0))
        val shape = predictedLineShape(line, 0.0, 4.0)
        shape.lines shouldBe listOf(listOf(p(0.0, 4.0), p(0.0, 4.3)), segmentB)
    }

    @Test
    fun `in the gap after a single cut point the aircraft joins the next segment`() {
        val line = pathLine(listOf(listOf(p(0.0, 4.3)), segmentB), destination = p(0.0, 10.0))
        val shape = predictedLineShape(line, 0.0, 5.0)
        shape.lines.first() shouldBe listOf(p(0.0, 5.0)) + segmentB
        shape.lines shouldBe listOf(listOf(p(0.0, 5.0)) + segmentB)
    }

    @Test
    fun `before and past a single cut point the first line continues with different path points`() {
        val line = pathLine(listOf(listOf(p(0.0, 4.3)), segmentB), destination = p(0.0, 10.0))

        predictedLineShape(line, 0.0, 4.0).run {
            edgeIndex shouldBe 0
            firstVertex shouldBe 0
        }
        predictedLineShape(line, 0.0, 5.0).run {
            edgeIndex shouldBe 0
            firstVertex shouldBe 1
        }
    }

    @Test
    fun `past the end only the connector is left`() {
        val past = predictedLineShape(pathLine(), 0.01, 10.5)
        past.edgeIndex shouldBe 8
        past.firstVertex shouldBe PredictedLineShape.NO_VERTEX
        past.lines shouldBe listOf(listOf(p(0.01, 10.5), p(0.0, 11.0)))
        past.end shouldBe p(0.0, 11.0)

        // About 2 km from the destination
        val close = predictedLineShape(pathLine(destination = p(0.0, 10.52)), 0.01, 10.5)
        close.lines.shouldBeEmpty()
        close.end.shouldBeNull()

        predictedLineShape(pathLine(destination = null), 0.01, 10.5).lines.shouldBeEmpty()
    }

    @Test
    fun `on the final vertex no path is left`() {
        val shape = predictedLineShape(pathLine(), 0.0, 10.0)
        shape.edgeIndex shouldBe 8
        shape.firstVertex shouldBe PredictedLineShape.NO_VERTEX
        shape.lines shouldBe listOf(connector)

        predictedLineShape(pathLine(destination = null), 0.0, 10.0).lines.shouldBeEmpty()
    }

    @Test
    fun `hint skips earlier edges and is clamped`() {
        val ahead = predictedLineShape(pathLine(), 0.02, 1.5, hint = 4)
        ahead.edgeIndex shouldBe 4
        ahead.firstVertex shouldBe 4
        ahead.lines shouldBe listOf(listOf(p(0.02, 1.5)) + segmentB, connector)

        val clampedHigh = predictedLineShape(pathLine(), 0.02, 1.5, hint = 100)
        clampedHigh.edgeIndex shouldBe 7
        clampedHigh.firstVertex shouldBe 7
        clampedHigh.lines shouldBe listOf(listOf(p(0.02, 1.5), p(0.0, 9.0), p(0.0, 10.0)), connector)

        predictedLineShape(pathLine(), 0.02, 1.5, hint = -5).edgeIndex shouldBe 1

        for (hint in 0..7) {
            predictedLineShape(pathLine(), 0.02, 1.5, hint = hint).edgeIndex shouldBeGreaterThanOrEqual hint
        }
    }

    @Test
    fun `equal distances pick the earlier edge`() {
        // Out to W, north, back to W and home: all four edges are nearest at W
        val w = p(0.0, 1.0)
        val loop = listOf(listOf(p(0.0, 0.0), w, p(1.0, 1.0), w, p(0.0, 0.0)))
        val line = pathLine(loop, destination = null)

        predictedLineShape(line, -0.5, 1.5).edgeIndex shouldBe 0
        predictedLineShape(line, -0.5, 1.5, hint = 1).edgeIndex shouldBe 1
        predictedLineShape(line, -0.5, 1.5, hint = 2).edgeIndex shouldBe 2
        predictedLineShape(line, -0.5, 1.5, hint = 3).edgeIndex shouldBe 3
    }

    @Test
    fun `connector only when the path ends more than 5 km from the destination`() {
        // About 3 km
        predictedLineShape(pathLine(destination = p(0.0, 10.03)), 0.02, 1.5).lines.last() shouldBe segmentB
        // About 11 km
        predictedLineShape(pathLine(destination = p(0.0, 10.1)), 0.02, 1.5).lines.last() shouldBe
                listOf(p(0.0, 10.0), p(0.0, 10.1))

        val noDestination = predictedLineShape(pathLine(destination = null), 0.02, 1.5)
        noDestination.lines.last() shouldBe segmentB
        noDestination.end shouldBe p(0.0, 10.0)
    }

    @Test
    fun `nearest edge and trimming across the date line`() {
        val segment = listOf(p(10.0, 179.0), p(10.0, 179.5), p(10.0, -179.5), p(10.0, -179.0))
        val line = pathLine(listOf(segment), destination = null)

        predictedLineShape(line, 10.02, 179.8).run {
            edgeIndex shouldBe 1
            firstVertex shouldBe 2
            lines shouldBe listOf(listOf(p(10.02, 179.8), p(10.0, -179.5), p(10.0, -179.0)))
        }
        predictedLineShape(line, 10.02, -179.8).edgeIndex shouldBe 1
        predictedLineShape(line, 10.02, -179.2).run {
            edgeIndex shouldBe 2
            firstVertex shouldBe 3
            lines shouldBe listOf(listOf(p(10.02, -179.2), p(10.0, -179.0)))
        }

        val split = listOf(segment.take(2), segment.drop(2))
        predictedLineShape(pathLine(split, destination = null), 10.02, -179.9).run {
            edgeIndex shouldBe 1
            firstVertex shouldBe 2
            lines shouldBe listOf(listOf(p(10.02, -179.9), p(10.0, -179.5), p(10.0, -179.0)))
        }
    }

    @Test
    fun `great circle has a point about every 50 km`() {
        val destination = p(0.0, 9.0)
        val shape = predictedLineShape(PredictedLine.GreatCircle("abc123", "DLH1", destination), 0.0, 0.0)
        shape.edgeIndex shouldBe 0
        shape.firstVertex shouldBe PredictedLineShape.NO_VERTEX
        val points = shape.lines.single()
        points.first() shouldBe p(0.0, 0.0)
        points.last() shouldBe destination
        points.zipWithNext().forEach { (a, b) ->
            val distance = Spherical.haversineDistanceM(a.latitude, a.longitude, b.latitude, b.longitude)
            distance shouldBeLessThanOrEqual 50_000.0
            distance shouldBeGreaterThan 40_000.0
        }
    }

    @Test
    fun `great circle has at most 128 points`() {
        // About 11,000 km
        val destination = p(0.0, 99.0)
        val points = predictedLineShape(PredictedLine.GreatCircle("abc123", "DLH1", destination), 0.0, 0.0)
            .lines.single()
        points.size shouldBeLessThanOrEqual 128
        points.first() shouldBe p(0.0, 0.0)
        points.last() shouldBe destination
        points.zipWithNext().forEach { (a, b) ->
            Spherical.haversineDistanceM(a.latitude, a.longitude, b.latitude, b.longitude) shouldBeLessThan 90_000.0
        }
    }

    @Test
    fun `great circle 4 km from the destination is still a line to it`() {
        // About 4.4 km
        val destination = p(0.0, 0.04)
        val shape = predictedLineShape(PredictedLine.GreatCircle("abc123", "DLH1", destination), 0.0, 0.0)
        shape.lines shouldBe listOf(listOf(p(0.0, 0.0), destination))
        shape.end shouldBe destination
    }

    @Test
    fun `great circle from the destination itself is nothing`() {
        val shape = predictedLineShape(PredictedLine.GreatCircle("abc123", "DLH1", p(0.0, 0.04)), 0.0, 0.04)
        shape.lines.shouldBeEmpty()
        shape.end.shouldBeNull()
    }
}

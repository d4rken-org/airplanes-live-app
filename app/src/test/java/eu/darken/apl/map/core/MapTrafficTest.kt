package eu.darken.apl.map.core

import eu.darken.apl.ar.core.ScreenProjection
import eu.darken.apl.server.api.AircraftAirline
import eu.darken.apl.server.api.AircraftPosition
import eu.darken.apl.server.api.MapAircraft
import eu.darken.apl.common.geo.Spherical
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapTrafficTest : BaseTest() {

    private fun aircraft(
        id: String = "3c65a3",
        observedAt: Long? = NOW - 5_000,
        onGround: Boolean? = false,
        track: Double? = 90.0,
        heading: Double? = null,
        speed: Double? = 450.0,
        squawk: String? = null,
        kind: String? = null,
        lat: Double = 50.0,
        lon: Double = 8.0,
        registration: String? = null,
        airline: AircraftAirline? = null,
    ) = MapAircraft(
        id = id,
        position = AircraftPosition(lat, lon, observedAt),
        callsign = "DLH453 ",
        altitudeFeet = 36_000.4,
        onGround = onGround,
        trackDegrees = track,
        trueHeadingDegrees = heading,
        groundSpeedKnots = speed,
        squawk = squawk,
        kind = kind,
        registration = registration,
        airline = airline,
    )

    @Test
    fun `a recent position moves along its track`() {
        val plane = MapTraffic.place("3C65A3", aircraft(observedAt = NOW - 10_000), NOW).shouldNotBeNull()

        val (lat, lon) = ScreenProjection.extrapolatePosition(50.0, 8.0, 90f, 450f, 10f)
        plane.latitude shouldBe lat
        plane.longitude shouldBe lon
        plane.opacity shouldBe 1f
        plane.altitudeFt shouldBe 36_000
        plane.callsign shouldBe "DLH453"
    }

    @Test
    fun `a squawk is trimmed and a blank one is none`() {
        MapTraffic.place("3C65A3", aircraft(squawk = " 0425 "), NOW).shouldNotBeNull().squawk shouldBe "0425"
        MapTraffic.place("3C65A3", aircraft(squawk = " "), NOW).shouldNotBeNull().squawk.shouldBeNull()
        MapTraffic.place("3C65A3", aircraft(squawk = null), NOW).shouldNotBeNull().squawk.shouldBeNull()
    }

    @Test
    fun `registration and airline name reach the plane as sent`() {
        val plane = MapTraffic.place(
            "3C65A3",
            aircraft(registration = "D-AIBL", airline = AircraftAirline(designator = "DLH", name = "Lufthansa")),
            NOW,
        ).shouldNotBeNull()

        plane.registration shouldBe "D-AIBL"
        plane.airlineName shouldBe "Lufthansa"
    }

    @Test
    fun `without registration and airline the plane has neither`() {
        val plane = MapTraffic.place("3C65A3", aircraft(), NOW).shouldNotBeNull()

        plane.registration.shouldBeNull()
        plane.airlineName.shouldBeNull()
    }

    @Test
    fun `extrapolation stops at 15 seconds and the plane fades`() {
        val at20 = MapTraffic.place("3C65A3", aircraft(observedAt = NOW - 20_000), NOW).shouldNotBeNull()
        val at40 = MapTraffic.place("3C65A3", aircraft(observedAt = NOW - 40_000), NOW).shouldNotBeNull()

        val (lat, lon) = ScreenProjection.extrapolatePosition(50.0, 8.0, 90f, 450f, 15f)
        at20.latitude shouldBe lat
        at20.longitude shouldBe lon
        at40.longitude shouldBe lon
        (at20.opacity < 1f) shouldBe true
        (at40.opacity < at20.opacity) shouldBe true
    }

    @Test
    fun `fades cover only aircraft that faded, in visible steps, and 0 once past hiding`() {
        val traffic = MapTraffic()
        traffic.replace(
            listOf(
                aircraft(id = "aaaaaa", observedAt = NOW - 5_000),
                aircraft(id = "bbbbbb", observedAt = NOW - 30_000),
                aircraft(id = "cccccc", observedAt = NOW - 61_000),
            ),
            NOW,
            0L,
        )

        val fades = traffic.fades(listOf("AAAAAA", "BBBBBB", "CCCCCC", "DDDDDD"), NOW)

        fades.keys shouldBe setOf("BBBBBB", "CCCCCC")
        // A third into the fade from 1 to 0.3 is 0.77, drawn as 0.75
        fades["BBBBBB"] shouldBe 0.75f
        fades["CCCCCC"] shouldBe 0f
        MapTraffic.place("BBBBBB", aircraft(observedAt = NOW - 30_000), NOW)?.opacity shouldBe 0.75f
    }

    @Test
    fun `a position of 60 seconds or more is hidden`() {
        MapTraffic.place("3C65A3", aircraft(observedAt = NOW - 60_000), NOW).shouldBeNull()
    }

    @Test
    fun `a position without a time is hidden`() {
        MapTraffic.place("3C65A3", aircraft(observedAt = null), NOW).shouldBeNull()
    }

    @Test
    fun `a position slightly ahead of the clock counts as current`() {
        val plane = MapTraffic.place("3C65A3", aircraft(observedAt = NOW + 2_000), NOW).shouldNotBeNull()

        plane.latitude shouldBe 50.0
        plane.longitude shouldBe 8.0
        plane.opacity shouldBe 1f
    }

    @Test
    fun `aircraft on the ground or without speed stay where they were seen`() {
        MapTraffic.place("3C65A3", aircraft(onGround = true), NOW).shouldNotBeNull().longitude shouldBe 8.0
        MapTraffic.place("3C65A3", aircraft(speed = null), NOW).shouldNotBeNull().longitude shouldBe 8.0
        MapTraffic.place("3C65A3", aircraft(track = Double.NaN), NOW).shouldNotBeNull().apply {
            longitude shouldBe 8.0
            trackDegrees.shouldBeNull()
        }
    }

    @Test
    fun `the kind is read from the answer, an unknown or missing one is unknown`() {
        MapTraffic.place("3C65A3", aircraft(kind = "helicopter"), NOW).shouldNotBeNull().kind shouldBe AircraftKind.HELICOPTER
        MapTraffic.place("3C65A3", aircraft(kind = "zeppelin"), NOW).shouldNotBeNull().kind shouldBe AircraftKind.UNKNOWN
        MapTraffic.place("3C65A3", aircraft(kind = null), NOW).shouldNotBeNull().kind shouldBe AircraftKind.UNKNOWN
    }

    @Test
    fun `each answer replaces the membership, re-fetching an old position does not refresh it`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(id = "aaaaaa"), aircraft(id = "bbbbbb")), NOW, 0L)
        traffic.replace(listOf(aircraft(id = "bbbbbb", observedAt = NOW - 70_000)), NOW, 0L)

        traffic.aircraft.keys shouldBe setOf("BBBBBB")
        traffic.planes(NOW, 0L) shouldBe emptyList()
    }

    @Test
    fun `on the ground the icon follows the heading, in the air the track`() {
        fun bearing(onGround: Boolean, track: Double?, heading: Double?) =
            MapTraffic.place("3C65A3", aircraft(onGround = onGround, track = track, heading = heading), NOW)
                .shouldNotBeNull().bearingDegrees

        bearing(onGround = true, track = 90.0, heading = 270.0) shouldBe 270f
        bearing(onGround = true, track = 90.0, heading = null) shouldBe 90f
        bearing(onGround = false, track = 90.0, heading = 85.0) shouldBe 90f
        bearing(onGround = false, track = null, heading = 85.0) shouldBe 85f
        bearing(onGround = true, track = null, heading = Double.NaN).shouldBeNull()
    }

    @Test
    fun `the heading does not stand in for the track`() {
        MapTraffic.place("3C65A3", aircraft(onGround = true, track = null, heading = 270.0), NOW).shouldNotBeNull().apply {
            trackDegrees.shouldBeNull()
            headingDegrees shouldBe 270f
        }
    }

    @Test
    fun `an aircraft that stops reporting a direction keeps its last one`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(onGround = true, track = null, heading = 270.0)), NOW, 0L)
        traffic.replace(listOf(aircraft(onGround = true, track = null, heading = null)), NOW + 5_000, 0L)

        traffic.plane("3C65A3", NOW + 5_000).shouldNotBeNull().bearingDegrees shouldBe 270f
        traffic.rememberedBearing("3C65A3") shouldBe 270f
    }

    @Test
    fun `a remembered direction is kept while answers include the aircraft`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(track = 90.0)), NOW, 0L)
        val step = MapTraffic.REMEMBER_MS / 2
        (1..4).forEach { traffic.replace(listOf(aircraft(track = null)), NOW + it * step, 0L) }

        traffic.rememberedBearing("3C65A3") shouldBe 90f
    }

    @Test
    fun `a remembered direction is forgotten 10 minutes after the aircraft was last answered`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(track = 90.0)), NOW, 0L)
        traffic.replace(emptyList(), NOW + 60_000, 0L)
        // Back without a direction after the 10 minutes, with no answer in between
        traffic.replace(listOf(aircraft(track = null)), NOW + MapTraffic.REMEMBER_MS + 1, 0L)

        traffic.rememberedBearing("3C65A3").shouldBeNull()
    }

    @Test
    fun `a remembered direction survives an answer without the aircraft and clearing`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(track = 90.0)), NOW, 0L)
        traffic.replace(emptyList(), NOW + 1_000, 0L)
        traffic.rememberedBearing("3C65A3") shouldBe 90f

        traffic.clear()
        traffic.aircraft shouldBe emptyMap()
        traffic.rememberedBearing("3C65A3") shouldBe 90f
    }

    // Held still since 15 s, then a position 19 s on along its track: 1.2 km further east than drawn
    private val held = aircraft(observedAt = NOW - 20_000)
    private val caughtUp = aircraft(
        observedAt = NOW - 1_000,
        lon = ScreenProjection.extrapolatePosition(50.0, 8.0, 90f, 450f, 19f).second,
    )

    private fun gliding(): MapTraffic = MapTraffic().apply {
        replace(listOf(held), NOW - 1_000, 0L)
        replace(listOf(caughtUp), NOW, START)
    }

    private fun MapPlane.shouldBeAt(other: MapPlane) {
        latitude shouldBe (other.latitude plusOrMinus 1e-9)
        longitude shouldBe (other.longitude plusOrMinus 1e-9)
    }

    private fun placed(ac: MapAircraft, at: Long, bearing: Float? = null) =
        MapTraffic.place("3C65A3", ac, at, bearing).shouldNotBeNull()

    private fun glidePosition(from: MapAircraft, to: MapAircraft, after: Long) = SelectedMotion.between(
        placed(from, NOW + after, bearing = 90f),
        placed(to, NOW + after),
        SelectedMotion.ease(after / 1_000f),
    )

    private fun MapTraffic.drawnAt(after: Long, glide: Boolean = true) = planes(NOW + after, START + after, glide).single()

    @Test
    fun `an aircraft held still glides to its new prediction over a second, gently`() {
        val traffic = gliding()

        traffic.drawnAt(0).shouldBeAt(placed(held, NOW, bearing = 90f))
        val quarter = traffic.drawnAt(250)
        quarter.shouldBeAt(glidePosition(held, caughtUp, 250))
        // Smoothstep covers 0.16 of the way after a quarter of the time, linear would be at 0.25
        val linear = SelectedMotion.between(placed(held, NOW + 250, 90f), placed(caughtUp, NOW + 250), 0.25f)
        (quarter.longitude < linear.longitude - 1e-4) shouldBe true
        traffic.drawnAt(500).shouldBeAt(glidePosition(held, caughtUp, 500))
        traffic.drawnAt(1_000).shouldBeAt(placed(caughtUp, NOW + 1_000))
        traffic.drawnAt(1_500).shouldBeAt(placed(caughtUp, NOW + 1_500))
    }

    @Test
    fun `while it glides it is drawn from the position it glides from`() {
        val traffic = gliding()

        traffic.drawnObservedAt("3C65A3", START + 500) shouldBe NOW - 20_000
        traffic.drawnObservedAt("3C65A3", START + 500, glide = false) shouldBe NOW - 1_000
        traffic.drawnObservedAt("3C65A3", START + 1_000) shouldBe NOW - 1_000
    }

    @Test
    fun `without gliding the new prediction is drawn at once`() {
        gliding().drawnAt(250, glide = false).shouldBeAt(placed(caughtUp, NOW + 250))
    }

    @Test
    fun `a correction of a recent position is drawn at once`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(aircraft(observedAt = NOW - 10_000)), NOW - 1_000, 0L)
        traffic.replace(listOf(caughtUp), NOW, START)

        traffic.drawnAt(0).shouldBeAt(placed(caughtUp, NOW))
        traffic.drawnAt(250).shouldBeAt(placed(caughtUp, NOW + 250))
    }

    private fun parked(observedAt: Long, metersNorth: Double = 0.0) = aircraft(
        observedAt = observedAt,
        speed = null,
        lat = 50.0 + metersNorth / (Spherical.EARTH_RADIUS_M * Math.PI / 180.0),
    )

    private fun MapTraffic.answered(from: MapAircraft, to: MapAircraft) = apply {
        replace(listOf(from), NOW - 1_000, 0L)
        replace(listOf(to), NOW, START)
    }

    @Test
    fun `a gap of more than 5 km jumps, one just under it glides`() {
        val from = parked(NOW - 20_000)
        val far = parked(NOW - 1_000, metersNorth = 5_010.0)
        val near = parked(NOW - 1_000, metersNorth = 4_990.0)
        Spherical.haversineDistanceM(50.0, 8.0, far.position.latitude, 8.0) shouldBe (5_010.0 plusOrMinus 0.1)

        MapTraffic().answered(from, far).drawnAt(500).latitude shouldBe far.position.latitude
        MapTraffic().answered(from, near).drawnAt(500).latitude.let {
            (it > 50.0 && it < near.position.latitude) shouldBe true
        }
    }

    @Test
    fun `a parked aircraft reporting nearly the same spot again does not glide`() {
        val again = parked(NOW - 1_000, metersNorth = 5.0)
        val traffic = MapTraffic().answered(parked(NOW - 21_000), again)

        traffic.drawnAt(250).latitude shouldBe again.position.latitude
        traffic.drawnObservedAt("3C65A3", START + 250) shouldBe NOW - 1_000
    }

    @Test
    fun `an aircraft back from past hiding appears without a glide`() {
        val traffic = MapTraffic().answered(aircraft(observedAt = NOW - 60_000), caughtUp)

        traffic.drawnAt(250).shouldBeAt(placed(caughtUp, NOW + 250))
    }

    @Test
    fun `an aircraft left out of an answer comes back without a glide`() {
        val traffic = gliding()
        traffic.replace(emptyList(), NOW + 200, START + 200)
        traffic.replace(listOf(caughtUp), NOW + 400, START + 400)

        traffic.drawnAt(500).shouldBeAt(placed(caughtUp, NOW + 500))
    }

    @Test
    fun `the same answer again neither restarts nor ends a glide`() {
        val traffic = gliding()
        traffic.replace(listOf(caughtUp), NOW, START)
        traffic.drawnAt(250).shouldBeAt(glidePosition(held, caughtUp, 250))

        traffic.replace(listOf(caughtUp), NOW + 500, START + 500)
        traffic.drawnAt(750).shouldBeAt(glidePosition(held, caughtUp, 750))
    }

    @Test
    fun `an older position starts no glide and does not end one`() {
        val traffic = MapTraffic()
        traffic.replace(listOf(held), NOW - 1_000, 0L)
        val older = caughtUp.copy(position = caughtUp.position.copy(observedAt = NOW - 25_000))
        traffic.replace(listOf(older), NOW, START)
        traffic.drawnAt(250).shouldBeAt(placed(older, NOW + 250))

        val running = gliding()
        val regressed = caughtUp.copy(position = caughtUp.position.copy(observedAt = NOW - 2_000))
        running.replace(listOf(regressed), NOW + 300, START + 300)
        running.drawnAt(500).shouldBeAt(glidePosition(held, regressed, 500))
    }

    @Test
    fun `clearing ends a glide`() {
        val traffic = gliding()
        traffic.clear()
        traffic.replace(listOf(caughtUp), NOW + 200, START + 200)

        traffic.drawnAt(250).shouldBeAt(placed(caughtUp, NOW + 250))
    }

    @Test
    fun `a newer answer during a glide is glided to by the same deadline, a far one ends it`() {
        val corrected = aircraft(
            observedAt = NOW + 300,
            lon = ScreenProjection.extrapolatePosition(50.0, 8.0, 90f, 450f, 20.3f).second + 0.001,
        )
        val traffic = gliding()
        traffic.replace(listOf(corrected), NOW + 400, START + 400)

        traffic.drawnAt(700).shouldBeAt(glidePosition(held, corrected, 700))
        traffic.drawnAt(1_000).shouldBeAt(placed(corrected, NOW + 1_000))

        val far = corrected.copy(position = corrected.position.copy(longitude = corrected.position.longitude + 0.1))
        val jumping = gliding()
        jumping.replace(listOf(far), NOW + 400, START + 400)

        jumping.drawnAt(500).shouldBeAt(placed(far, NOW + 500))
    }

    @Test
    fun `a newer answer during a glide counts its distance from where the aircraft is drawn`() {
        // Halfway through the glide from 0 to 4 km north the icon is 2 km north
        val from = parked(NOW - 20_000)
        val first = parked(NOW - 1_000, metersNorth = 4_000.0)

        // 6 km from where it was held, 4 km from the icon: the glide goes on
        val beyond = parked(NOW, metersNorth = 6_000.0)
        val continuing = MapTraffic().answered(from, first)
        continuing.replace(listOf(beyond), NOW + 500, START + 500)
        continuing.drawnAt(750).shouldBeAt(
            SelectedMotion.between(placed(from, NOW + 750), placed(beyond, NOW + 750), SelectedMotion.ease(0.75f))
        )
        continuing.drawnAt(1_000).shouldBeAt(placed(beyond, NOW + 1_000))

        // 3.2 km from where it was held, 5.2 km from the icon: drawn there at once
        val behind = parked(NOW, metersNorth = -3_200.0)
        val ending = MapTraffic().answered(from, first)
        ending.replace(listOf(behind), NOW + 500, START + 500)
        ending.drawnAt(600).shouldBeAt(placed(behind, NOW + 600))

        // 2 km south of where it was held: 4 km from the icon, but 6 km from the previous target
        val south = parked(NOW, metersNorth = -2_000.0)
        val turning = MapTraffic().answered(from, first)
        turning.replace(listOf(south), NOW + 500, START + 500)
        val frozen = placed(from, NOW)
        turning.drawnAt(750).shouldBeAt(
            SelectedMotion.between(frozen, placed(south, NOW + 750), SelectedMotion.ease(0.75f))
        )
        turning.drawnAt(1_000).shouldBeAt(placed(south, NOW + 1_000))
    }

    @Test
    fun `a glide from a position that passes the hiding age mid-glide still runs to its end`() {
        // 59.5 s old at the answer: held still 0.77 km east, it passes 60 s 0.5 s into the glide
        val nearlyHidden = aircraft(observedAt = NOW - 59_500, speed = 100.0)
        val flownOn = aircraft(
            observedAt = NOW - 1_000,
            speed = 100.0,
            lon = ScreenProjection.extrapolatePosition(50.0, 8.0, 90f, 100f, 58.5f).second,
        )
        val traffic = MapTraffic().answered(nearlyHidden, flownOn)

        val frozen = placed(nearlyHidden, NOW, bearing = 90f)
        val gap = Spherical.haversineDistanceM(
            frozen.latitude, frozen.longitude,
            placed(flownOn, NOW).latitude, placed(flownOn, NOW).longitude,
        )
        (gap > 10.0 && gap <= 5_000.0) shouldBe true
        // The glide runs while the held position is younger than 60 s
        traffic.drawnAt(250).shouldBeAt(
            SelectedMotion.between(frozen, placed(flownOn, NOW + 250), SelectedMotion.ease(0.25f))
        )

        val prediction = placed(flownOn, NOW + 750)
        val drawn = traffic.drawnAt(750)
        assertSoftly {
            withClue("drawn lon ${drawn.longitude}, frozen lon ${frozen.longitude}, prediction lon ${prediction.longitude}") {
                drawn.shouldBeAt(SelectedMotion.between(frozen, prediction, SelectedMotion.ease(0.75f)))
                (drawn.longitude > frozen.longitude && drawn.longitude < prediction.longitude) shouldBe true
            }
            traffic.drawnObservedAt("3C65A3", START + 750) shouldBe NOW - 59_500
        }
    }

    @Test
    fun `after a direct draw during a glide later frames do not glide back`() {
        val traffic = gliding()

        traffic.drawnAt(200, glide = false).shouldBeAt(placed(caughtUp, NOW + 200))
        val prediction = placed(caughtUp, NOW + 400)
        val drawn = traffic.drawnAt(400)
        withClue("drawn lon ${drawn.longitude}, held lon ${placed(held, NOW + 400, 90f).longitude}, prediction lon ${prediction.longitude}") {
            drawn.shouldBeAt(prediction)
        }
    }

    @Test
    fun `an answer received before the deadline of a glide already drawn to its end starts no new glide`() {
        // Both glide targets are over 15 s old when they arrive, so each could start a glide of its own
        val from = parked(NOW - 40_000)
        val first = parked(NOW - 16_000, metersNorth = 2_000.0)
        val newer = parked(NOW - 15_500, metersNorth = 3_000.0)
        val traffic = MapTraffic().answered(from, first)
        traffic.drawnAt(1_000).shouldBeAt(placed(first, NOW + 1_000))

        // Received at 950 ms, before the glide's deadline, but taken up after the frame at 1,000 ms
        traffic.replace(listOf(newer), NOW + 950, START + 950)

        val prediction = placed(newer, NOW + 1_100)
        val drawn = traffic.drawnAt(1_100)
        assertSoftly {
            withClue("drawn lat ${drawn.latitude}, first target lat ${first.position.latitude}, newest prediction lat ${prediction.latitude}") {
                drawn.shouldBeAt(prediction)
            }
            traffic.drawnObservedAt("3C65A3", START + 1_100) shouldBe NOW - 15_500
        }
    }

    companion object {
        private const val NOW = 1_710_000_000_000L

        /** When the answer that ends the gap arrived, on the elapsed clock. */
        private const val START = 50_000L
    }
}

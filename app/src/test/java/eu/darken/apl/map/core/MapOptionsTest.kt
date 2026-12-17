package eu.darken.apl.map.core

import eu.darken.apl.airport.core.Airport
import eu.darken.apl.airport.core.AirportRef
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapOptionsTest : BaseTest() {

    private val json = Json { ignoreUnknownKeys = true }

    private val frankfurt = AirportTarget.Full(
        Airport(
            id = "oa:2212",
            name = "Frankfurt am Main Airport",
            type = "large",
            ident = "EDDF",
            latitude = 50.0333,
            longitude = 8.5706,
            icao = "EDDF",
            iata = "FRA",
        )
    )

    @Test
    fun `createUrl includes camera parameters when camera is set`() {
        val options = MapOptions(
            camera = MapOptions.Camera(lat = 51.5, lon = -0.12, zoom = 10.0)
        )

        val url = options.createUrl()

        url shouldContain "lat=51.5"
        url shouldContain "lon=-0.12"
        url shouldContain "zoom=10.0"
    }

    @Test
    fun `createUrl does not include camera parameters when camera is null`() {
        val options = MapOptions(camera = null)

        val url = options.createUrl()

        url.contains("lat=") shouldBe false
        url.contains("lon=") shouldBe false
        url.contains("zoom=") shouldBe false
    }

    @Test
    fun `plain options open the plain website`() {
        MapOptions().createUrl() shouldBe AirplanesLive.URL_GLOBE
    }

    @Test
    fun `feeds open the website's view of those feeders`() {
        MapOptions(feeds = setOf("a1b2", "c3d4")).createUrl() shouldBe "${AirplanesLive.URL_GLOBE}?uuid=a1b2,c3d4"
    }

    @Test
    fun `a selection and a camera travel to the website`() {
        val url = MapOptions(
            filter = MapOptions.Filter(selected = setOf("3C65A3")),
            camera = MapOptions.Camera(lat = 50.0, lon = 8.5, zoom = 9.0),
        ).createUrl()

        url shouldBe "${AirplanesLive.URL_GLOBE}?lat=50.0&lon=8.5&zoom=9.0&icao=3C65A3"
    }

    @Test
    fun `Camera data class stores correct values`() {
        val camera = MapOptions.Camera(lat = 40.7128, lon = -74.006, zoom = 12.0)

        camera.lat shouldBe 40.7128
        camera.lon shouldBe -74.006
        camera.zoom shouldBe 12.0
    }

    @Test
    fun `an airport survives a serialization round trip`() {
        val options = MapOptions(
            camera = MapOptions.Camera(lat = 50.0333, lon = 8.5706, zoom = 12.0),
            airport = frankfurt,
        )

        val decoded = json.decodeFromString(MapOptions.serializer(), json.encodeToString(MapOptions.serializer(), options))

        decoded shouldBe options
        decoded.airport shouldBe frankfurt
    }

    @Test
    fun `a partial airport survives a serialization round trip as partial`() {
        val partial = AirportTarget.Partial(
            AirportRef.create(
                icao = "EDDF",
                iata = "FRA",
                name = "Frankfurt am Main Airport",
                countryName = "Germany",
                latitude = 50.0333,
                longitude = 8.5706,
            )!!
        )
        val options = MapOptions(
            camera = MapOptions.Camera(lat = 50.0333, lon = 8.5706, zoom = 12.0),
            airport = partial,
        )

        val decoded = json.decodeFromString(MapOptions.serializer(), json.encodeToString(MapOptions.serializer(), options))

        decoded shouldBe options
        decoded.airport shouldBe partial
    }

    @Test
    fun `options stored without an airport decode without one`() {
        val stored = """{"camera":{"lat":50.0,"lon":8.5,"zoom":9.0},"filter":{"selected":["3C65A3"]}}"""

        val decoded = json.decodeFromString(MapOptions.serializer(), stored)

        decoded.airport.shouldBeNull()
        decoded.camera shouldBe MapOptions.Camera(lat = 50.0, lon = 8.5, zoom = 9.0)
        decoded.filter.selected shouldBe setOf("3C65A3")
    }

    @Test
    fun `options stored without follow decode without following`() {
        val stored = """{"filter":{"selected":["3C65A3"]}}"""

        json.decodeFromString(MapOptions.serializer(), stored).follow shouldBe false
    }

    @Test
    fun `follow survives a serialization round trip`() {
        val options = MapOptions.focus("3C65A3").copy(follow = true)

        val decoded = json.decodeFromString(MapOptions.serializer(), json.encodeToString(MapOptions.serializer(), options))

        decoded shouldBe options
        decoded.follow shouldBe true
    }

    @Test
    fun `the website gets no follow`() {
        val options = MapOptions.focus("3C65A3")

        options.copy(follow = true).createUrl() shouldBe options.createUrl()
    }

    @Test
    fun `the website gets no replay window`() {
        val options = MapOptions.focus("3C65A3").copy(follow = true)

        options.copy(replayWindow = MapOptions.ReplayWindow(from = 1_000L, until = 3_601_000L)).createUrl() shouldBe
            options.createUrl()
    }

    private val areaReplay = MapOptions.AreaReplay(
        hours = listOf(1_793_062_800_000L, 1_793_066_400_000L),
        at = 1_793_066_400_000L,
        localId = "location-1",
        serverWatchId = "server-1",
        revision = 3,
        installationId = "install-1",
        zone = "Europe/Berlin",
        latitude = 52.5,
        longitude = 13.4,
        radiusMeters = 25_000f,
    )

    @Test
    fun `an area replay survives a serialization round trip`() {
        val options = MapOptions(areaReplay = areaReplay)

        val decoded = json.decodeFromString(MapOptions.serializer(), json.encodeToString(MapOptions.serializer(), options))

        decoded shouldBe options
    }

    @Test
    fun `options stored without an area replay decode without one`() {
        val stored = """{"filter":{"selected":["3C65A3"]}}"""

        json.decodeFromString(MapOptions.serializer(), stored).areaReplay.shouldBeNull()
    }

    @Test
    fun `the website gets no area replay`() {
        MapOptions(areaReplay = areaReplay).createUrl() shouldBe MapOptions().createUrl()
    }

    private val replayLeg = MapOptions.ReplayLeg(
        hex = "3C6444",
        revision = "r7",
        firstAt = 1_793_062_860_000L,
        lastAt = 1_793_066_400_000L,
        pointCount = 118,
        departureAt = 1_793_062_800_000L,
    )

    @Test
    fun `a flight row's replay survives a serialization round trip`() {
        val options = MapOptions.focus("3C6444").copy(replayLeg = replayLeg)

        val decoded = json.decodeFromString(MapOptions.serializer(), json.encodeToString(MapOptions.serializer(), options))

        decoded shouldBe options
        decoded.replayLeg shouldBe replayLeg
    }

    @Test
    fun `options stored without a flight row's replay decode without one`() {
        val stored = """{"filter":{"selected":["3C65A3"]}}"""

        json.decodeFromString(MapOptions.serializer(), stored).replayLeg.shouldBeNull()
    }

    @Test
    fun `the website gets no flight row's replay`() {
        val options = MapOptions.focus("3C6444")

        options.copy(replayLeg = replayLeg).createUrl() shouldBe options.createUrl()
    }

    @Test
    fun `a flight row's replay is made from the row's aircraft, revision and flight, opening at the departure`() {
        val leg = FlightLeg(
            firstAt = 1_793_062_860_000L,
            lastAt = 1_793_066_400_000L,
            pointCount = 118,
            ongoing = false,
            departure = LegEnd(LegEvidence.OBSERVED, 1_793_062_800_000L, null),
            arrival = LegEnd(LegEvidence.OBSERVED, 1_793_066_460_000L, null),
            censoredStart = false,
            provisional = false,
            callsign = "DLH4AB",
        )

        MapOptions.ReplayLeg.of("3C6444", "r7", leg) shouldBe replayLeg
    }

    @Test
    fun `the website gets no airport`() {
        val camera = MapOptions.Camera(lat = 50.0, lon = 8.5, zoom = 9.0)

        MapOptions(camera = camera, airport = frankfurt).createUrl() shouldBe MapOptions(camera = camera).createUrl()
    }
}

package eu.darken.apl.map.core

import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.main.core.aircraft.AircraftSourceType
import eu.darken.apl.main.core.aircraft.Airline
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapAircraftDetailsTest : BaseTest() {

    @Test
    fun `the details carry the aircraft's airline`() {
        val details = MapAircraftDetails.from(FakeAircraft(airline = Airline("DLH", "Lufthansa")), country = "Germany")

        details.airline shouldBe Airline(designator = "DLH", name = "Lufthansa")
    }

    @Test
    fun `an aircraft without an airline gives details without one`() {
        MapAircraftDetails.from(FakeAircraft(airline = null), country = "Germany").airline shouldBe null
    }

    @Test
    fun `keeps the raw source next to the shown type`() {
        val details = MapAircraftDetails.from(FakeAircraft(source = "tisb_icao"), null)
        details.source shouldBe "tisb_icao"
        details.sourceType shouldBe AircraftSourceType.OTHER
    }

    @Test
    fun `adsb source`() {
        val details = MapAircraftDetails.from(FakeAircraft(source = "adsb_icao"), null)
        details.source shouldBe "adsb_icao"
        details.sourceType shouldBe AircraftSourceType.ADSB
    }

    @Test
    fun `no source`() {
        val details = MapAircraftDetails.from(FakeAircraft(source = null), null)
        details.source.shouldBeNull()
        details.sourceType.shouldBeNull()
    }

    @Test
    fun `the details carry the aircraft's wind`() {
        val details = MapAircraftDetails.from(
            FakeAircraft(windFromDegrees = 321.6, windSpeedKnots = 74.5, headwindKnots = -63.4),
            null,
        )

        details.windFromDegrees shouldBe 321.6
        details.windSpeedKt shouldBe 74.5
        details.headwindKt shouldBe -63.4
    }

    @Test
    fun `an aircraft without wind gives details without wind`() {
        val details = MapAircraftDetails.from(FakeAircraft(), null)

        details.windFromDegrees.shouldBeNull()
        details.windSpeedKt.shouldBeNull()
        details.headwindKt.shouldBeNull()
    }
}

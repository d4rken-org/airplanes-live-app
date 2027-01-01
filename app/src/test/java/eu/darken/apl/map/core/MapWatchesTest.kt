package eu.darken.apl.map.core

import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch
import testhelper.watch.flightWatch
import testhelper.watch.locationWatch
import testhelper.watch.squawkWatch

class MapWatchesTest : BaseTest() {

    private val watches = MapWatches.from(
        listOf(
            aircraftWatch(id = "hex", hex = " 3c65a3"),
            flightWatch(id = "flight", callsign = "dlh453 "),
            squawkWatch(id = "squawk", code = "0425"),
            squawkWatch(id = "blank", code = " "),
            locationWatch(
                id = "zone",
                latitude = 50.0,
                longitude = 8.0,
                radiusInMeters = 50_000f,
                label = "FRA",
            ),
        )
    )

    private fun plane(hex: String = "AAAAAA", callsign: String? = null, squawk: String? = null) = MapPlane(
        hex = hex,
        latitude = 50.0,
        longitude = 8.0,
        trackDegrees = null,
        altitudeFt = 36_000,
        groundSpeedKnots = null,
        onGround = false,
        callsign = callsign,
        squawk = squawk,
        aircraftType = null,
        category = null,
        military = false,
        opacity = 1f,
    )

    @Test
    fun `hex, callsign and squawk match regardless of case and padding`() {
        watches.hexes shouldBe setOf("3C65A3")
        watches.matches(plane(hex = "3C65A3")) shouldBe true
        watches.matches(plane(hex = "3c65a3 ")) shouldBe true
        watches.matches(plane(callsign = "DLH453")) shouldBe true
        watches.matches(plane(squawk = "0425")) shouldBe true
    }

    @Test
    fun `a squawk keeps its leading zero`() {
        watches.matches(plane(squawk = "425")) shouldBe false
    }

    @Test
    fun `missing or blank values match nothing, also not a blank watch`() {
        watches.squawks.keys shouldBe setOf("0425")
        watches.matches(plane(callsign = null, squawk = null)) shouldBe false
        watches.matches(plane(squawk = " ")) shouldBe false
    }

    @Test
    fun `an aircraft inside a location watch is not a match`() {
        watches.matches(plane(hex = "BBBBBB")) shouldBe false
    }

    @Test
    fun `matching lists the callsign and squawk watches, the hex watch has its own button`() {
        watches.matching(callsign = "DLH453", squawk = "0425") shouldBe listOf(
            MapWatches.Match("flight", MapWatches.Match.Kind.CALLSIGN, "DLH453"),
            MapWatches.Match("squawk", MapWatches.Match.Kind.SQUAWK, "0425"),
        )
        watches.matching(callsign = null, squawk = null) shouldBe emptyList()
    }

    @Test
    fun `a watch of several squawks matches each of them`() {
        val squawks = MapWatches.from(listOf(filterWatch(id = "emergency", filter = """{"squawk":["7600","7700"]}""")))

        squawks.matches(plane(squawk = "7600")) shouldBe true
        squawks.matches(plane(squawk = "7700")) shouldBe true
        squawks.matches(plane(squawk = "7500")) shouldBe false
        squawks.matching(callsign = null, squawk = "7600") shouldBe listOf(
            MapWatches.Match("emergency", MapWatches.Match.Kind.SQUAWK, "7600"),
        )
        squawks.matching(callsign = null, squawk = "7700") shouldBe listOf(
            MapWatches.Match("emergency", MapWatches.Match.Kind.SQUAWK, "7700"),
        )
    }

    @Test
    fun `a watch of several callsigns matches each of them`() {
        val callsigns = MapWatches.from(listOf(filterWatch(id = "lufthansa", filter = """{"callsign":["DLH453","DLH454"]}""")))

        callsigns.matching(callsign = "DLH453", squawk = null) shouldBe listOf(
            MapWatches.Match("lufthansa", MapWatches.Match.Kind.CALLSIGN, "DLH453"),
        )
        callsigns.matching(callsign = "DLH454", squawk = null) shouldBe listOf(
            MapWatches.Match("lufthansa", MapWatches.Match.Kind.CALLSIGN, "DLH454"),
        )
    }

    @Test
    fun `a watch with a second field matches nothing`() {
        val compound = MapWatches.from(
            listOf(
                filterWatch(
                    id = "area",
                    filter = """{"squawk":["7700"],"area":{"latitude":50.0,"longitude":8.0,"radiusKm":25.0}}""",
                ),
                filterWatch(id = "hexSquawk", filter = """{"hex":["3C65A3"],"squawk":["7700"]}"""),
                filterWatch(id = "hexes", filter = """{"hex":["3C65A3","4B1805"]}"""),
            )
        )

        compound.isEmpty shouldBe true
        compound.matches(plane(hex = "3C65A3", squawk = "7700")) shouldBe false
        compound.matching(callsign = null, squawk = "7700") shouldBe emptyList()
    }
}

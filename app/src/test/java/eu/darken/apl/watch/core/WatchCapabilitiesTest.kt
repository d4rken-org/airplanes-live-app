package eu.darken.apl.watch.core

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.access.AccessState.Companion.OPERATION_HISTORY_AREA_TRACKS
import eu.darken.apl.server.access.AccessState.Companion.OPERATION_HISTORY_TRACKS
import eu.darken.apl.server.access.AccessState.Companion.OPERATION_WATCHLIST_AIRCRAFT
import eu.darken.apl.server.access.AccessState.Companion.OPERATION_WATCHLIST_AIRCRAFT_ALL
import eu.darken.apl.server.access.replayPolicy
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import testhelper.BaseTest
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch
import testhelper.watch.flightWatch
import testhelper.watch.locationWatch
import testhelper.watch.squawkWatch

class WatchCapabilitiesTest : BaseTest() {

    private val aircraft = aircraftWatch(hex = "3C65A3")
    private val flight = flightWatch(callsign = "DLH453")
    private val squawk = squawkWatch(code = "7700")
    private val location = locationWatch(latitude = 50.0, longitude = 8.0, radiusInMeters = 25_000f)

    private val none: AccessState? = null
    private val noOperations = replayPolicy()
    private val historyTracks = replayPolicy(OPERATION_HISTORY_TRACKS)
    private val hourAircraft = replayPolicy(OPERATION_WATCHLIST_AIRCRAFT)
    private val hourAircraftAll = replayPolicy(OPERATION_WATCHLIST_AIRCRAFT_ALL)
    private val areaTracks = replayPolicy(OPERATION_HISTORY_AREA_TRACKS)
    private val everything = replayPolicy(
        OPERATION_HISTORY_TRACKS,
        OPERATION_WATCHLIST_AIRCRAFT,
        OPERATION_WATCHLIST_AIRCRAFT_ALL,
        OPERATION_HISTORY_AREA_TRACKS,
    )

    private val aircraftBase = WatchCapabilities(liveCheck = true, mapBadge = true)
    private val flightBase = WatchCapabilities(liveCheck = true, mapBadge = true)
    private val squawkBase = WatchCapabilities(liveCheck = true, counts = true, mapBadge = true)
    private val locationBase = WatchCapabilities(liveCheck = true, counts = true)

    private data class Case(val name: String, val watch: Watch, val access: AccessState?, val expected: WatchCapabilities)

    private val legacyCases = listOf(
        Case("aircraft, no policy", aircraft, none, aircraftBase),
        Case("aircraft, no operations", aircraft, noOperations, aircraftBase),
        Case("aircraft, history tracks", aircraft, historyTracks, aircraftBase.copy(directReplay = true)),
        Case("aircraft, hour aircraft", aircraft, hourAircraft, aircraftBase),
        Case("aircraft, hour aircraft of all", aircraft, hourAircraftAll, aircraftBase.copy(hourList = true)),
        Case("aircraft, area tracks", aircraft, areaTracks, aircraftBase),
        Case("aircraft, everything", aircraft, everything, aircraftBase.copy(hourList = true, directReplay = true)),

        Case("flight, no policy", flight, none, flightBase),
        Case("flight, no operations", flight, noOperations, flightBase),
        Case("flight, hour aircraft", flight, hourAircraft, flightBase),
        Case("flight, hour aircraft of all", flight, hourAircraftAll, flightBase.copy(hourList = true)),
        Case("flight, everything", flight, everything, flightBase.copy(hourList = true)),

        Case("squawk, no policy", squawk, none, squawkBase),
        Case("squawk, no operations", squawk, noOperations, squawkBase),
        Case("squawk, hour aircraft", squawk, hourAircraft, squawkBase),
        Case("squawk, hour aircraft of all", squawk, hourAircraftAll, squawkBase.copy(hourList = true)),
        Case("squawk, everything", squawk, everything, squawkBase.copy(hourList = true)),

        Case("location, no policy", location, none, locationBase),
        Case("location, no operations", location, noOperations, locationBase),
        Case("location, history tracks", location, historyTracks, locationBase),
        Case("location, hour aircraft", location, hourAircraft, locationBase.copy(hourList = true)),
        Case("location, hour aircraft of all", location, hourAircraftAll, locationBase),
        Case("location, area tracks", location, areaTracks, locationBase.copy(areaReplay = true)),
        Case(
            "location, everything",
            location,
            everything,
            locationBase.copy(hourList = true, areaReplay = true),
        ),
    )

    @TestFactory
    fun `the four kinds keep their capabilities`(): List<DynamicTest> = legacyCases.map { case ->
        DynamicTest.dynamicTest(case.name) {
            withClue(case.name) { case.watch.capabilities(case.access) shouldBe case.expected }
        }
    }

    private val filters = listOf(
        "squawk in an area" to """{"squawk":["7700"],"area":{"latitude":50.0,"longitude":8.0,"radiusKm":25.0}}""",
        "aircraft type alone" to """{"aircraftType":["A388"]}""",
        "two hexes" to """{"hex":["3C65A3","4B1805"]}""",
        "hex and squawk" to """{"hex":["3C65A3"],"squawk":["7700"]}""",
        "callsign and squawk" to """{"callsign":["DLH453"],"squawk":["7700"]}""",
    )

    @TestFactory
    fun `a filter without a legacy definition has only the hour list, where the server lists all`(): List<DynamicTest> =
        filters.flatMap { (name, json) ->
            listOf(
                none to false,
                noOperations to false,
                hourAircraft to false,
                hourAircraftAll to true,
                everything to true,
            ).mapIndexed { index, (access, lists) ->
                DynamicTest.dynamicTest("$name, policy $index") {
                    val watch = filterWatch(filter = json)
                    withClue(name) {
                        watch.decodedFilter.shouldNotBeNull()
                        watch.toDefinition().shouldBeNull()
                        watch.capabilities(access) shouldBe WatchCapabilities.NONE.copy(hourList = lists)
                    }
                }
            }
        }

    private val badgedFilters = listOf(
        "two squawks" to """{"squawk":["7600","7700"]}""",
        "two callsigns" to """{"callsign":["DLH453","SWR12"]}""",
    )

    @TestFactory
    fun `several callsigns or several squawks alone have only the map badge and the hour list`(): List<DynamicTest> =
        badgedFilters.flatMap { (name, json) ->
            listOf(none to false, noOperations to false, everything to true).mapIndexed { index, (access, lists) ->
                DynamicTest.dynamicTest("$name, policy $index") {
                    val watch = filterWatch(filter = json)
                    withClue(name) {
                        watch.toDefinition().shouldBeNull()
                        watch.capabilities(access) shouldBe WatchCapabilities.NONE.copy(hourList = lists, mapBadge = true)
                    }
                }
            }
        }

    @Test
    fun `an opaque filter has none, the hour list neither`() {
        val watch = filterWatch(filter = OPAQUE_FILTER)
        watch.decodedFilter.shouldBeNull()
        listOf(none, noOperations, everything).forEach { watch.capabilities(it) shouldBe WatchCapabilities.NONE }
    }
}

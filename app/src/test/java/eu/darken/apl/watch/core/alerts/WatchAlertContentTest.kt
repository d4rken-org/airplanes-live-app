package eu.darken.apl.watch.core.alerts

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.watch.core.db.types.AircraftWatchEntity
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.db.types.FlightWatchEntity
import eu.darken.apl.watch.core.db.types.LocationWatchEntity
import eu.darken.apl.watch.core.db.types.SquawkWatchEntity
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchAlertContentTest {

    private val resources: Resources = ApplicationProvider.getApplicationContext<Context>().resources
    private val aviation = UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.US)
    private val metric = UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)

    private val full = WatchAlertAircraft(
        registration = "D-AIBL",
        aircraftType = "A319",
        operator = "Lufthansa",
        squawk = "7700",
        altitudeFt = 35_000,
        onGround = false,
        groundSpeedKt = 451.0,
        verticalRateFpm = -1_200,
        trackDeg = 271.0,
    )

    private fun aircraftWatch(hex: String = "3c65a3", note: String = "", lastRegistration: String? = null) = AircraftWatch(
        BaseWatchEntity(id = "aircraft", watchType = AircraftWatchEntity.TYPE_KEY, userNote = note),
        AircraftWatchEntity(id = "aircraft", hexCode = hex, lastRegistration = lastRegistration),
    )

    private fun flightWatch(callsign: String = "dlh4ab", note: String = "") = FlightWatch(
        BaseWatchEntity(id = "flight", watchType = FlightWatchEntity.TYPE_KEY, userNote = note),
        FlightWatchEntity(id = "flight", callsign = callsign),
    )

    private fun squawkWatch(code: String = "7700", note: String = "") = SquawkWatch(
        BaseWatchEntity(id = "squawk", watchType = SquawkWatchEntity.TYPE_KEY, userNote = note),
        SquawkWatchEntity(id = "squawk", code = code),
    )

    private fun locationWatch(label: String = "Berlin", note: String = "") = LocationWatch(
        BaseWatchEntity(
            id = "location",
            watchType = LocationWatchEntity.TYPE_KEY,
            userNote = note,
            latitude = 52.5,
            longitude = 13.4,
            radius = 25_000f,
        ),
        LocationWatchEntity(id = "location", label = label),
    )

    private fun build(
        watch: Watch,
        aircraftIds: List<String> = listOf("3c65a3"),
        totalMatching: Int = aircraftIds.size,
        firstCallsign: String? = null,
        aircraft: WatchAlertAircraft? = null,
        photoCredit: String? = null,
        units: UnitFormatter = aviation,
        // What the card shows without a cached aircraft
        watchCardRegistration: String? = (watch as? AircraftWatch)?.lastRegistration,
    ) = WatchAlertContent.build(
        resources = resources,
        units = units,
        watch = watch,
        aircraftIds = aircraftIds,
        totalMatching = totalMatching,
        firstCallsign = firstCallsign,
        aircraft = aircraft,
        photoCredit = photoCredit,
        watchCardRegistration = watchCardRegistration,
    )

    @Test
    fun `an aircraft alert is titled by the registration`() {
        build(aircraftWatch(), aircraft = full).title shouldBe "D-AIBL spotted"
    }

    @Test
    fun `an aircraft alert without a registration is titled by the hex`() {
        build(aircraftWatch()).title shouldBe "3C65A3 spotted"
        build(aircraftWatch(), aircraftIds = emptyList()).title shouldBe "3C65A3 spotted"
    }

    @Test
    fun `the server's registration wins over the one the aircraft watch last saw`() {
        val content = build(aircraftWatch(lastRegistration = "D-AOLD"), aircraft = full)

        content.title shouldBe "D-AIBL spotted"
        content.subText shouldBe "D-AOLD"
        content.bigText!!.lines().first() shouldBe "A319 · D-AIBL · Lufthansa"
    }

    @Test
    fun `an aircraft watch without details uses the registration it last saw`() {
        build(aircraftWatch(lastRegistration = "D-AOLD")).title shouldBe "D-AOLD spotted"
    }

    @Test
    fun `a blank registration falls back to the hex`() {
        val content = build(aircraftWatch(lastRegistration = " "), aircraft = WatchAlertAircraft(registration = " "))

        content.title shouldBe "3C65A3 spotted"
        content.subText shouldBe "#3C65A3"
    }

    @Test
    fun `an aircraft alert's sub text is the card's registration, not the match's`() {
        val content = build(
            aircraftWatch(hex = "3c4b26", lastRegistration = "D-AOLD"),
            aircraftIds = listOf("3C4B26"),
            aircraft = WatchAlertAircraft(registration = "D-AIBL"),
        )

        content.title shouldBe "D-AIBL spotted"
        content.subText shouldBe "D-AOLD"
    }

    @Test
    fun `an aircraft watch without a card registration has its hex as sub text`() {
        val content = build(
            aircraftWatch(hex = "3c4b26"),
            aircraftIds = listOf("3C4B26"),
            aircraft = WatchAlertAircraft(registration = "D-AIBL"),
            watchCardRegistration = null,
        )

        content.title shouldBe "D-AIBL spotted"
        content.subText shouldBe "#3C4B26"
    }

    @Test
    fun `a callsign alert is titled by the watched callsign`() {
        build(flightWatch()).title shouldBe "DLH4AB is airborne"
    }

    @Test
    fun `a squawk alert names its first aircraft and counts the rest`() {
        build(squawkWatch(), firstCallsign = "DLH4AB").title shouldBe "Squawk 7700: DLH4AB"
        build(squawkWatch(), totalMatching = 3, firstCallsign = "DLH4AB").title shouldBe
                "Squawk 7700: DLH4AB and 2 more"
        build(squawkWatch(), aircraft = full).title shouldBe "Squawk 7700: D-AIBL"
        build(squawkWatch()).title shouldBe "Squawk 7700: 3C65A3"
    }

    @Test
    fun `a squawk alert without aircraft ids keeps the count`() {
        build(squawkWatch(), aircraftIds = emptyList(), totalMatching = 2).title shouldBe "Squawk 7700: 2 aircraft"
    }

    @Test
    fun `a location alert names its first aircraft and counts the rest`() {
        build(locationWatch(), firstCallsign = "DLH4AB").title shouldBe "DLH4AB near Berlin"
        build(locationWatch(), aircraftIds = listOf("3c65a3", "4b1814"), totalMatching = 4).title shouldBe
                "3C65A3 and 3 more near Berlin"
        build(locationWatch(), aircraft = full).title shouldBe "D-AIBL near Berlin"
    }

    @Test
    fun `a location alert without aircraft ids keeps the count`() {
        build(locationWatch(), aircraftIds = emptyList(), totalMatching = 2).title shouldBe
                "2 aircraft near Berlin"
    }

    @Test
    fun `a location alert's sub text is its label, even with a note`() {
        build(locationWatch(note = "Home")).subText shouldBe "Berlin"
    }

    @Test
    fun `the note wins as sub text`() {
        build(aircraftWatch(note = "Grandpa's plane"), aircraft = full).subText shouldBe "Grandpa's plane"
        build(flightWatch(note = "Holiday")).subText shouldBe "Holiday"
        build(squawkWatch(note = "Emergencies")).subText shouldBe "Emergencies"
    }

    @Test
    fun `without a note the sub text is what the watch list card shows`() {
        build(aircraftWatch(note = " "), aircraft = full).subText shouldBe "#3C65A3"
        build(aircraftWatch(note = " "), aircraft = full, watchCardRegistration = "D-ACARD").subText shouldBe "D-ACARD"
        build(aircraftWatch()).subText shouldBe "#3C65A3"
        build(flightWatch()).subText shouldBe "DLH4AB"
        build(squawkWatch()).subText shouldBe "Squawk 7700"
    }

    @Test
    fun `the collapsed line has type, registration, altitude and speed`() {
        build(flightWatch(), aircraft = full).text shouldBe "A319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `an aircraft alert's collapsed line names the callsign`() {
        build(aircraftWatch(), firstCallsign = "DLH4AB", aircraft = full).text shouldBe
                "A319 · DLH4AB · 35,000 ft · 451 kt"
    }

    @Test
    fun `the collapsed line leaves out the registration the title already names`() {
        build(squawkWatch(), aircraft = full).text shouldBe "A319 · 35,000 ft · 451 kt"
        build(locationWatch(), aircraft = full).text shouldBe "A319 · 35,000 ft · 451 kt"
    }

    @Test
    fun `an alert without aircraft ids keeps the registration in the collapsed line`() {
        build(locationWatch(), aircraftIds = emptyList(), totalMatching = 2, aircraft = full).text shouldBe
                "A319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `an aircraft on the ground shows Ground for its altitude`() {
        build(flightWatch(), aircraft = full.copy(onGround = true, altitudeFt = 0, groundSpeedKt = 12.0)).text shouldBe
                "A319 · D-AIBL · Ground · 12 kt"
    }

    @Test
    fun `missing details leave no empty parts`() {
        build(flightWatch(), aircraft = WatchAlertAircraft(groundSpeedKt = 451.0)).text shouldBe "451 kt"
        build(flightWatch(), aircraft = WatchAlertAircraft(aircraftType = "A319", altitudeFt = 35_000)).text shouldBe
                "A319 · 35,000 ft"
    }

    @Test
    fun `nothing known gives no collapsed line and no big text`() {
        build(flightWatch()).apply {
            text.shouldBeNull()
            bigText.shouldBeNull()
        }
        build(flightWatch(), aircraft = WatchAlertAircraft()).apply {
            text.shouldBeNull()
            bigText.shouldBeNull()
        }
    }

    @Test
    fun `metric units show meters and km per hour`() {
        build(flightWatch(), aircraft = full, units = metric).apply {
            // 35,000 ft is 10,668 m, 451 kt are 835 km/h
            text shouldBe "A319 · D-AIBL · 10,670 m · 835 km/h"
            bigText shouldBe """
                A319 · D-AIBL · Lufthansa
                10,670 m, descending 6.1 m/s
                835 km/h · track 271° · Squawk 7700
            """.trimIndent()
        }
    }

    @Test
    fun `the big text has identity, height and movement on three lines`() {
        build(flightWatch(), aircraft = full).bigText shouldBe """
            A319 · D-AIBL · Lufthansa
            35,000 ft, descending 1,200 ft/min
            451 kt · track 271° · Squawk 7700
        """.trimIndent()
    }

    @Test
    fun `a climb reads as climbing without a plus sign`() {
        build(flightWatch(), aircraft = full.copy(verticalRateFpm = 1_200)).bigText!!.lines()[1] shouldBe
                "35,000 ft, climbing 1,200 ft/min"
    }

    @Test
    fun `level flight shows no vertical rate`() {
        build(flightWatch(), aircraft = full.copy(verticalRateFpm = 0)).bigText!!.lines()[1] shouldBe "35,000 ft"
    }

    @Test
    fun `on the ground the vertical rate is left out`() {
        build(flightWatch(), aircraft = full.copy(onGround = true, verticalRateFpm = 64)).bigText!!.lines()[1] shouldBe
                "Ground"
    }

    @Test
    fun `a vertical rate without an altitude starts its line`() {
        build(flightWatch(), aircraft = WatchAlertAircraft(verticalRateFpm = -640)).bigText shouldBe
                "descending 640 ft/min"
    }

    @Test
    fun `an aircraft alert's big text names type, registration and operator`() {
        val content = build(
            aircraftWatch(hex = "3c4b26"),
            aircraftIds = listOf("3C4B26"),
            firstCallsign = "DLH400",
            aircraft = WatchAlertAircraft(
                registration = "D-ABYA",
                aircraftType = "B748",
                operator = "Lufthansa",
                altitudeFt = 35_000,
            ),
        )

        content.bigText!!.lines().first() shouldBe "B748 · D-ABYA · Lufthansa"
    }

    @Test
    fun `a location alert titled by the registration still has it in the big text`() {
        val content = build(locationWatch(), aircraft = full)

        content.title shouldBe "D-AIBL near Berlin"
        content.bigText!!.lines().first() shouldBe "A319 · D-AIBL · Lufthansa"
    }

    @Test
    fun `big text lines without details are skipped`() {
        build(flightWatch(), aircraft = WatchAlertAircraft(aircraftType = "A319", groundSpeedKt = 451.0)).bigText shouldBe
                "A319\n451 kt"
    }

    @Test
    fun `the picture summary credits the photo first, with the squawk`() {
        build(flightWatch(), aircraft = full, photoCredit = "Jane Doe").pictureSummary shouldBe
                "Photo: Jane Doe · Squawk 7700\nA319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `the picture summary credits the photo first, without a squawk`() {
        build(flightWatch(), aircraft = full.copy(squawk = null), photoCredit = "Jane Doe").pictureSummary shouldBe
                "Photo: Jane Doe\nA319 · D-AIBL · 35,000 ft · 451 kt"
    }

    @Test
    fun `a photo without details gives the credit line alone`() {
        build(flightWatch(), photoCredit = "Jane Doe").pictureSummary shouldBe "Photo: Jane Doe"
    }

    @Test
    fun `without a photo there is no picture summary`() {
        build(flightWatch(), aircraft = full).pictureSummary.shouldBeNull()
    }
}

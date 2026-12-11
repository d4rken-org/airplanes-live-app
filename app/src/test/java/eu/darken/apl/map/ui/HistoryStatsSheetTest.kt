package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class HistoryStatsSheetTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 10)
    private val day = ReplayDay.of(date, utc)

    private fun at(hour: Int, minute: Int): Long = day.start + hour * 3_600_000L + minute * 60_000L

    /** Airborne from 10:00 to 10:30, climbing from 5,000 ft by 1,000 ft a minute, heading north at 450 kt. */
    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, 5_000.0 + it * 1_000, at(10, it), onGround = false) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    private val rangeStart = at(9, 55)
    private val rangeEnd = at(10, 35)

    private fun flight(
        airborneMs: Long? = 30 * 60_000L,
        distanceMeters: Double? = 420_000.0,
        highestFeet: Double? = 35_000.0,
        fastestKnots: Double? = 450.0,
    ) = HistoryFlights.Flight(
        start = at(10, 0),
        end = at(10, 30),
        takeOff = FlightEnd.Seen(at(10, 0)),
        landing = FlightEnd.Seen(at(10, 30)),
        airborneMs = airborneMs,
        distanceMeters = distanceMeters,
        highestFeet = highestFeet,
        fastestKnots = fastestKnots,
        speeds = listOf(HistoryFlights.SpeedPiece(at(10, 0), at(10, 30), 420.0)),
    )

    private fun view(
        cursor: Long = at(10, 10),
        flight: HistoryFlights.Flight? = flight(),
        takeOff: StatsEnd = StatsEnd.Seen(at(10, 0)),
        landing: StatsEnd = StatsEnd.Seen(at(10, 30)),
    ) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = cursor,
        playing = false,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        hex = "3C6444",
        timeline = timeline,
        aircraftDay = timeline.day(date),
        callsign = "DLH4AB",
        aircraftCount = 1,
        statsOn = true,
        statsFlight = flight?.let { HistoryFlights.FlightAt(it, rangeStart, rangeEnd, cursorInRange = cursor in rangeStart..rangeEnd) },
        statsTakeOff = takeOff.takeIf { flight != null },
        statsLanding = landing.takeIf { flight != null },
    )

    private val seeks = mutableListOf<Long>()
    private val collapsedHeights = mutableListOf<Int>()
    private var progress by mutableFloatStateOf(1f)

    private fun setSheet(view: NativeMapViewModel.HistoryView) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.ENGLISH),
            ) {
                HistoryStatsSheetContent(
                    view = view,
                    details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N"),
                    progress = { progress },
                    onSeek = { seeks += it },
                    onCollapsedHeight = { collapsedHeights += it },
                )
            }
        }
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun graphs(): SemanticsNodeInteraction =
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))

    private fun SemanticsNodeInteraction.state(): String =
        fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /** The row of [label], merged with its value. */
    private fun row(label: String, value: String) = composeRule.onNode(hasText(label) and hasText(value, substring = true))

    @Test
    fun `the graphs are one slider over the flight that seeks`() {
        setSheet(view())

        graphs().assertContentDescriptionEquals(string(R.string.map_history_stats_graphs))
        graphs().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current shouldBe 0.375f

        graphs().performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }

        seeks shouldBe listOf(at(10, 15))
    }

    @Test
    fun `the slider states the time, altitude and speed at the cursor`() {
        setSheet(view(cursor = at(10, 10)))

        val state = graphs().state()
        state shouldContain "10:10"
        state shouldContain "15,000 ft"
        state shouldContain "420 kt"
    }

    @Test
    fun `outside the flight the slider says so`() {
        setSheet(view(cursor = at(11, 0)))

        graphs().state() shouldBe string(R.string.map_history_stats_outside)
    }

    @Test
    fun `the identity names the callsign, registration and type`() {
        setSheet(view())

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithText("D-AIAB · A20N").assertExists()
    }

    @Test
    fun `take-off seen on another day shows its weekday, a landing on its way shows loading`() {
        setSheet(view(takeOff = StatsEnd.Seen(day.start - 70 * 60_000L), landing = StatsEnd.Loading))

        row(string(R.string.map_history_stats_took_off), "(Wed)").assertExists()
        row(string(R.string.map_history_stats_landed), string(R.string.map_history_stats_loading)).assertExists()
    }

    @Test
    fun `ends not loaded or not seen say so`() {
        setSheet(view(takeOff = StatsEnd.NotLoaded(retryable = true), landing = StatsEnd.NotSeen))

        row(string(R.string.map_history_stats_took_off), string(R.string.map_history_stats_not_loaded)).assertExists()
        row(string(R.string.map_history_stats_landed), string(R.string.map_history_stats_not_seen)).assertExists()
    }

    @Test
    fun `airborne time and distance show loading while an end loads`() {
        setSheet(view(flight = flight(airborneMs = null, distanceMeters = null), landing = StatsEnd.Loading))

        val loading = string(R.string.map_history_stats_loading)
        row(string(R.string.map_history_stats_airborne), loading).assertExists()
        row(string(R.string.map_history_stats_distance), loading).assertExists()
    }

    @Test
    fun `airborne time and distance are left out when unknown and nothing loads`() {
        setSheet(view(flight = flight(airborneMs = null, distanceMeters = null), landing = StatsEnd.NotSeen))

        composeRule.onNodeWithText(string(R.string.map_history_stats_airborne)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_distance)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_highest)).assertExists()
    }

    @Test
    fun `highest and fastest are left out when unknown`() {
        setSheet(view(flight = flight(highestFeet = null, fastestKnots = null)))

        composeRule.onNodeWithText(string(R.string.map_history_stats_highest)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_fastest)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_airborne)).assertExists()
    }

    @Test
    fun `the figures show the flight's values in the shown units`() {
        setSheet(view())

        row(string(R.string.map_history_stats_distance), "420 km").assertExists()
        row(string(R.string.map_history_stats_highest), "35,000 ft").assertExists()
        row(string(R.string.map_history_stats_fastest), "450 kt").assertExists()
    }

    @Test
    fun `airborne time reads in hours and minutes`() {
        setSheet(view(flight = flight(airborneMs = (2 * 60 + 45) * 60_000L)))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_hours_minutes_x, 2, 45))
            .assertExists()
    }

    @Test
    fun `airborne time under an hour reads in minutes`() {
        setSheet(view(flight = flight(airborneMs = 45 * 60_000L)))

        row(string(R.string.map_history_stats_airborne), string(R.string.map_history_stats_minutes_x, 45)).assertExists()
    }

    @Test
    fun `without a flight on the day it says so and shows no graphs`() {
        setSheet(view(flight = null))

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithText(string(R.string.map_history_stats_no_flight)).assertExists()
        graphs().assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.map_history_stats_this_flight)).assertDoesNotExist()
    }

    @Test
    fun `the peek height stays while the graphs grow`() {
        progress = 0f
        setSheet(view())
        composeRule.waitForIdle()
        val peek = collapsedHeights.last()
        val compactGraphs = graphs().fetchSemanticsNode().size.height

        composeRule.runOnIdle { progress = 1f }
        composeRule.waitForIdle()

        graphs().fetchSemanticsNode().size.height shouldBeGreaterThan compactGraphs
        collapsedHeights.last() shouldBe peek
    }
}

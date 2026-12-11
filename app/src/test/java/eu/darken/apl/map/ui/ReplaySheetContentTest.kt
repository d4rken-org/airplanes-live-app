package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.server.api.TrailPoint
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class ReplaySheetContentTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 10)
    private val day = ReplayDay.of(date, utc)

    private fun at(hour: Int, minute: Int): Long = day.start + hour * 3_600_000L + minute * 60_000L

    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0 + it * 0.125, 8.0, 5_000.0 + it * 1_000, at(10, it), onGround = false) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    /** Without a flight at the cursor, the Stats content says so. */
    private fun view(statsOn: Boolean) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = at(12, 0),
        playing = false,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        hex = "3C6444",
        timeline = timeline,
        aircraftDay = timeline.day(date),
        callsign = "DLH4AB",
        aircraftCount = 1,
        statsOn = statsOn,
    )

    private val details = MapAircraftDetails(hex = "3C6444", registration = "D-AIAB", icaoType = "A20N")

    private fun setSheet(history: MutableState<NativeMapViewModel.HistoryView?>, details: MapAircraftDetails = this.details) =
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.ENGLISH),
                ) {
                    ReplaySheetContent(
                        history = history,
                        details = details,
                        progress = { 0f },
                        onSeek = {},
                        onCollapsedHeight = {},
                    ) {
                        AircraftDetailsSheetContent(
                            details = details,
                            loading = false,
                            note = null,
                            route = null,
                            routeProgress = RouteProgress.Unknown,
                            progress = { 0f },
                            topInset = 0,
                            maxPhotoHeight = 0,
                            onCollapsedHeight = {},
                            watched = false,
                            seen = null,
                            serverNow = { 0L },
                            placeAction = AircraftPlaceAction.ShowOnMap(onClick = {}),
                            onWatchAction = {},
                            onWatchWithNote = {},
                            onPhotoClick = {},
                            listState = LazyListState(),
                        )
                    }
                }
            }
        }

    private val noFlight: String get() = context.getString(R.string.map_history_stats_no_flight)

    private fun assertStats() {
        composeRule.onNodeWithText(noFlight).assertExists()
        composeRule.onNode(hasScrollToIndexAction()).assertDoesNotExist()
    }

    private fun assertDetails() {
        composeRule.onNode(hasScrollToIndexAction()).assertExists()
        composeRule.onNodeWithText(noFlight).assertDoesNotExist()
    }

    @Test
    fun `with Stats on the sheet shows the Stats content`() {
        setSheet(mutableStateOf(view(statsOn = true)))

        assertStats()
        composeRule.onNodeWithText("DLH4AB").assertExists()
    }

    @Test
    fun `with Stats off the sheet shows the aircraft's details`() {
        setSheet(mutableStateOf(view(statsOn = false)))

        assertDetails()
    }

    @Test
    fun `on the live map the sheet shows the aircraft's details`() {
        setSheet(mutableStateOf(null))

        assertDetails()
    }

    @Test
    fun `turning Stats on and off switches the content back and forth`() {
        val history = mutableStateOf<NativeMapViewModel.HistoryView?>(view(statsOn = false))
        setSheet(history)
        assertDetails()

        history.value = view(statsOn = true)
        composeRule.waitForIdle()
        assertStats()

        history.value = view(statsOn = false)
        composeRule.waitForIdle()
        assertDetails()

        history.value = view(statsOn = true)
        composeRule.waitForIdle()
        assertStats()
    }

    @Test
    fun `Stats names the highlighted aircraft's registration and type from its details`() {
        setSheet(mutableStateOf(view(statsOn = true)))

        composeRule.onNodeWithText("D-AIAB · A20N").assertExists()
    }

    @Test
    fun `Stats leaves out details of another aircraft`() {
        setSheet(
            mutableStateOf(view(statsOn = true)),
            details = MapAircraftDetails(hex = "ABCDEF", registration = "G-EUPT", icaoType = "A319"),
        )

        composeRule.onNodeWithText("DLH4AB").assertExists()
        composeRule.onNodeWithText("G-EUPT", substring = true).assertDoesNotExist()
    }
}

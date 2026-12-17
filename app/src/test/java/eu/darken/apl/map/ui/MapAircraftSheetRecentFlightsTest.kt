package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.ui.RecentFlightsActions
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.map.core.MapAircraftDetails
import eu.darken.apl.map.core.MapOptions
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.Instant

class MapAircraftSheetRecentFlightsTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val munich = Airport(icaoCode = "EDDM", iataCode = "MUC", name = "Munich Airport", countryName = "Germany")
    private val heathrow = Airport(icaoCode = "EGLL", iataCode = "LHR", name = "Heathrow Airport", countryName = "United Kingdom")

    private fun setSheet(
        placeAction: AircraftPlaceAction?,
        recentFlights: RecentFlightsUiState,
        actions: RecentFlightsActions = RecentFlightsActions.None,
    ) {
        composeRule.setContent {
            PreviewWrapper {
                AircraftDetailsSheetContent(
                    details = MapAircraftDetails(hex = "4CA2B1", callsign = "RYR1234", registration = "EI-ABC"),
                    loading = false,
                    note = null,
                    route = FlightRoute(callsign = "RYR1234", origin = munich, destination = heathrow, seenAt = Instant.EPOCH),
                    routeProgress = RouteProgress.Unknown,
                    progress = { 0f },
                    topInset = 0,
                    maxPhotoHeight = 0,
                    onCollapsedHeight = {},
                    watched = false,
                    seen = null,
                    serverNow = { 0L },
                    placeAction = placeAction,
                    onWatchAction = {},
                    onWatchWithNote = {},
                    onPhotoClick = {},
                    recentFlights = recentFlights,
                    recentFlightsActions = actions,
                )
            }
        }
        // The details are the list's second item, below the glance
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
    }

    private fun topOf(text: String): Float =
        composeRule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first().positionInRoot.y

    @Test
    fun `without a place action the sheet shows neither show in search nor show on map`() {
        setSheet(placeAction = null, recentFlights = RecentFlightsUiState.Hidden)

        composeRule.onAllNodesWithText("Show in search").assertCountEquals(0)
        composeRule.onAllNodesWithText(context.getString(R.string.common_show_on_map_action)).assertCountEquals(0)
    }

    @Test
    fun `show on map stays where it is passed`() {
        setSheet(placeAction = AircraftPlaceAction.ShowOnMap(onClick = {}), recentFlights = RecentFlightsUiState.Hidden)

        composeRule.onAllNodesWithText(context.getString(R.string.common_show_on_map_action)).assertCountEquals(1)
    }

    @Test
    fun `recent flights come right after the route`() {
        setSheet(placeAction = null, recentFlights = RecentFlightsUiState.Empty)

        val route = topOf(context.getString(R.string.map_aircraft_details_section_route))
        val flights = topOf(context.getString(R.string.aircraft_flights_section_title))
        val aircraft = topOf(context.getString(R.string.map_aircraft_details_section_aircraft))

        flights shouldBeGreaterThan route
        aircraft shouldBeGreaterThan flights
    }

    @Test
    fun `hidden recent flights leave no section`() {
        setSheet(placeAction = null, recentFlights = RecentFlightsUiState.Hidden)

        composeRule.onAllNodesWithText(context.getString(R.string.aircraft_flights_section_title)).assertCountEquals(0)
    }

    private val leg = FlightLeg(
        firstAt = 1_793_062_860_000L,
        lastAt = 1_793_066_400_000L,
        pointCount = 118,
        ongoing = false,
        departure = LegEnd(LegEvidence.OBSERVED, 1_793_062_800_000L, null),
        arrival = LegEnd(LegEvidence.OBSERVED, 1_793_066_460_000L, null),
        censoredStart = false,
        provisional = false,
        callsign = "EIN5KM",
    )

    private val flights = RecentFlightsUiState.Flights("4CA2B1", listOf(leg), revision = "r3", hasMore = false)

    @Test
    fun `in history the sheet shows no recent flights`() {
        setSheet(placeAction = null, recentFlights = sheetRecentFlights(flights, inHistory = true))

        composeRule.onAllNodesWithText(context.getString(R.string.aircraft_flights_section_title)).assertCountEquals(0)
        composeRule.onAllNodesWithText("EIN5KM", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `on the live map a flight row opens that flight`() {
        val opened = mutableListOf<MapOptions.ReplayLeg>()
        setSheet(
            placeAction = null,
            recentFlights = sheetRecentFlights(flights, inHistory = false),
            actions = RecentFlightsActions({}, { opened += it }, {}, {}),
        )

        composeRule.onNode(hasText("EIN5KM"), useUnmergedTree = true).performClick()

        opened shouldBe listOf(MapOptions.ReplayLeg.of("4CA2B1", "r3", leg))
    }
}

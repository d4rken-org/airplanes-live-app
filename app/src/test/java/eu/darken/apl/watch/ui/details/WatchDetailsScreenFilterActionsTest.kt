package eu.darken.apl.watch.ui.details

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch
import testhelper.watch.flightWatch
import testhelper.watch.locationWatch
import testhelper.watch.squawkWatch
import java.time.Instant
import java.util.Locale

class WatchDetailsScreenFilterActionsTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setScreen(status: Watch.Status) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)
            ) {
                WatchDetailsContent(
                    state = WatchDetailsViewModel.State(
                        status = status,
                        now = Instant.parse("2026-11-09T12:00:00Z"),
                        aircraft = null,
                        registration = null,
                        liveCount = 0,
                        distanceInMeter = null,
                    ),
                    progress = { 1f },
                    maxPhotoHeight = 0,
                    onPhotoClick = {},
                    onNoteChanged = {},
                    onNotificationsChanged = {},
                    onShowOnMap = {},
                    onShowInSearch = {},
                    onRemove = {},
                    onThumbnailClick = {},
                    onAircraftClick = {},
                    onLocationSaved = { _, _, _, onDone -> onDone(true) },
                    onExpand = {},
                )
            }
        }
    }

    private fun assertNoMapOrSearchAction() {
        val shown = listOf(R.string.map_page_label, R.string.search_page_label)
            .map { context.getString(it) }
            .filter { composeRule.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        withClue("actions shown for a FilterWatch.Status: $shown") {
            shown shouldBe emptyList()
        }
    }

    @Test
    fun `a filter watch's details offer neither map nor search`() {
        setScreen(FilterWatch.Status(filterWatch(), lastHit = null))

        assertNoMapOrSearchAction()
    }

    @Test
    fun `an opaque filter watch's details offer neither map nor search`() {
        setScreen(FilterWatch.Status(filterWatch(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED), lastHit = null))

        assertNoMapOrSearchAction()
    }

    private fun shownActions(): List<String> = listOf(R.string.map_page_label, R.string.search_page_label)
        .map { context.getString(it) }
        .filter { composeRule.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private val mapAndSearch: List<String>
        get() = listOf(context.getString(R.string.map_page_label), context.getString(R.string.search_page_label))

    @Test
    fun `an aircraft watch's details keep map and search`() {
        setScreen(AircraftWatch.Status(aircraftWatch(hex = "3C65A3"), lastHit = null))

        shownActions() shouldBe mapAndSearch
    }

    @Test
    fun `a flight watch's details keep map and search`() {
        setScreen(FlightWatch.Status(flightWatch(callsign = "DLH400"), lastHit = null))

        shownActions() shouldBe mapAndSearch
    }

    @Test
    fun `a squawk watch's details keep map and search`() {
        setScreen(SquawkWatch.Status(squawkWatch(code = "7700"), lastHit = null))

        shownActions() shouldBe mapAndSearch
    }

    @Test
    fun `a location watch's details keep the map`() {
        setScreen(LocationWatch.Status(locationWatch(latitude = 50.0, longitude = 8.5, radiusInMeters = 5_000f, label = "Home"), lastHit = null))

        shownActions() shouldBe listOf(context.getString(R.string.map_page_label))
    }
}

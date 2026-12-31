package eu.darken.apl.watch.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithText
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.details.WatchDetailsContent
import eu.darken.apl.watch.ui.details.WatchDetailsViewModel
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow
import java.time.Instant
import java.util.Locale

class WatchFilterTitleTest : BaseComposeTest() {

    private val now = Instant.parse("2026-11-09T12:00:00Z")

    private val status = FilterWatch.Status(
        watch = Watch.from(
            filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED, note = "")
                .copy(name = "Broken")
        ) as FilterWatch,
        lastHit = null,
    )

    private fun assertTitledBroken() {
        val questionMarks = composeRule.onAllNodesWithText("?", useUnmergedTree = true).fetchSemanticsNodes().size
        val named = composeRule.onAllNodesWithText("Broken", useUnmergedTree = true).fetchSemanticsNodes().size
        withClue("titles reading \"?\": $questionMarks, reading \"Broken\": $named") {
            questionMarks shouldBe 0
            (named > 0) shouldBe true
        }
    }

    @Test
    fun `a filter watch's list card is titled by its name`() {
        composeRule.setContent {
            PreviewWrapper {
                WatchListScreen(
                    state = WatchListViewModel.State(
                        items = listOf(WatchListViewModel.WatchItem.Multi(status = status, ourLocation = null)),
                        now = now,
                    ),
                    onRefresh = {},
                    onAddWatch = {},
                    onWatchClick = {},
                    onThumbnailClick = {},
                    onAircraftTap = {},
                    onShowAllTracked = {},
                    onDeleteSelected = {},
                    onSortModeSelected = {},
                )
            }
        }

        assertTitledBroken()
    }

    @Test
    fun `a filter watch's details are titled by its name`() {
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalUnitFormatter provides UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)
                ) {
                    WatchDetailsContent(
                        state = WatchDetailsViewModel.State(
                            status = status,
                            now = now,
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

        assertTitledBroken()
    }

    @Test
    fun `a filter watch without a name is titled by its note, without either by a question mark`() {
        fun titleOf(note: String) = (
                Watch.from(filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED, note = note))
                        as FilterWatch
                ).title

        titleOf(note = "Gate 5") shouldBe "Gate 5"
        titleOf(note = "") shouldBe "?"
    }
}

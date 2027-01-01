package eu.darken.apl.watch.ui.details

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.io.IOException
import java.time.Duration
import java.time.Instant

class HourAircraftSectionTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var replays = 0

    private fun selection(
        aircraft: HourAircraftState?,
        replayAll: Boolean = false,
        selected: Instant = HOUR,
    ) = WatchDetailsViewModel.HourSelection(
        range = HOUR.minus(Duration.ofDays(7))..HOUR.plus(Duration.ofHours(3)),
        selected = listOf(selected),
        aircraft = aircraft,
        replayAll = replayAll,
    )

    private fun aircraft(count: Int) = List(count) { index ->
        HourAircraft(
            hex = "3C%04X".format(index),
            lastSeenAt = HOUR.plusSeconds(index * 30L),
            callsign = "AC%02d".format(index),
            registration = "D-AI%02d".format(index),
        )
    }

    private fun complete(
        count: Int,
        provisional: Boolean = false,
        coverage: HourCoverage = HourCoverage.FULL,
        capped: Boolean = false,
    ) = HourAircraftState.Complete(aircraft(count), provisional = provisional, coverage = coverage, capped = capped)

    private fun setSection(selection: WatchDetailsViewModel.HourSelection) {
        composeRule.setContent {
            PreviewWrapper {
                // Scrolls so every row of a long list gets its full height
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    HourAircraftSection(
                        selection = selection,
                        grid = null,
                        onPreviousHour = {},
                        onNextHour = {},
                        onClose = {},
                        onRetry = {},
                        onAircraftClick = {},
                        onReplayAll = { replays++ },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun mapButton() =
        composeRule.onNodeWithContentDescription(context.getString(R.string.watch_details_hour_map_action))

    private fun count(count: Int) =
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.watch_details_hour_count_x, count, count))

    private fun text(id: Int) = composeRule.onNodeWithText(context.getString(id))

    private fun timelines() = composeRule.onAllNodesWithTag(HOUR_TIMELINE_TAG, useUnmergedTree = true)

    private val SemanticsNodeInteraction.node: SemanticsNode get() = fetchSemanticsNode()

    // Unlike boundsInRoot, not clipped to the window
    private val SemanticsNode.top: Float get() = positionInRoot.y
    private val SemanticsNode.bottom: Float get() = positionInRoot.y + size.height

    private fun assertBelow(
        upperName: String,
        upper: SemanticsNodeInteraction,
        lowerName: String,
        lower: SemanticsNodeInteraction,
    ) {
        val above = upper.node
        val below = lower.node
        withClue("$upperName bottom=${above.bottom} $lowerName top=${below.top}") {
            above.bottom shouldBeLessThanOrEqual below.top
        }
    }

    @Test
    fun `without area replay there is no Map button`() {
        setSection(selection(complete(3)))

        mapButton().assertDoesNotExist()
    }

    @Test
    fun `an hour picked for its area replay alone shows the Map button and no list`() {
        setSection(selection(aircraft = null, replayAll = true))

        mapButton().assertIsEnabled().performClick()
        text(R.string.watch_details_hour_note).assertDoesNotExist()
        timelines().assertCountEquals(0)

        replays shouldBe 1
    }

    @Test
    fun `the Map button is read out by its description, not its label`() {
        setSection(selection(complete(3), replayAll = true))

        mapButton()
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.map_page_label)).assertDoesNotExist()
    }

    @Test
    fun `the Map button for an hour no longer kept is disabled`() {
        setSection(selection(aircraft = null, replayAll = true, selected = HOUR.minus(Duration.ofDays(8))))

        mapButton().assertIsNotEnabled()
    }

    @Test
    fun `the count shows above a listed hour without area replay`() {
        setSection(selection(complete(4)))

        count(4).assertExists()
    }

    @Test
    fun `the count shows above a listed hour with area replay`() {
        setSection(selection(complete(4), replayAll = true))

        count(4).assertExists()
        mapButton().assertExists()
    }

    @Test
    fun `an empty hour shows no count`() {
        setSection(selection(complete(0), replayAll = true))

        text(R.string.watch_details_hour_empty).assertExists()
        count(0).assertDoesNotExist()
    }

    @Test
    fun `the notes come last, under the list and Show more`() {
        setSection(selection(complete(60, provisional = true), replayAll = true))

        val lastRow = composeRule.onNodeWithText("AC49", useUnmergedTree = true)
        val showMore = text(R.string.watch_details_hour_show_more_action)
        val note = text(R.string.watch_details_hour_note)
        val provisional = text(R.string.watch_details_hour_provisional)

        assertBelow("AC49", lastRow, "Show more", showMore)
        assertBelow("Show more", showMore, "note", note)
        assertBelow("note", note, "provisional", provisional)
    }

    @Test
    fun `an incomplete hour's notes come last, under its list`() {
        setSection(selection(complete(3, coverage = HourCoverage.PARTIAL)))

        val lastRow = composeRule.onNodeWithText("AC02", useUnmergedTree = true)
        val note = text(R.string.watch_details_hour_note)
        val coverage = text(R.string.watch_details_hour_coverage_incomplete)

        assertBelow("AC02", lastRow, "note", note)
        assertBelow("note", note, "coverage", coverage)
    }

    @Test
    fun `an empty provisional hour's notes come under its message`() {
        setSection(selection(complete(0, provisional = true)))

        val message = text(R.string.watch_details_hour_empty)
        val note = text(R.string.watch_details_hour_note)
        val provisional = text(R.string.watch_details_hour_provisional)

        assertBelow("message", message, "note", note)
        assertBelow("note", note, "provisional", provisional)
    }

    @Test
    fun `a failed hour's note comes under the retry button`() {
        setSection(selection(HourAircraftState.Failed(IOException("offline"))))

        val message = text(R.string.watch_details_hour_failed)
        val retry = text(R.string.watch_details_hour_retry_action)
        val note = text(R.string.watch_details_hour_note)

        assertBelow("message", message, "retry", retry)
        assertBelow("retry", retry, "note", note)
    }

    @Test
    fun `a capped hour counts what it lists and says more matched`() {
        setSection(selection(complete(3, capped = true)))

        count(3).assertExists()
        text(R.string.watch_details_hour_capped).assertExists()
    }

    @Test
    fun `a capped hour still loading says more matched`() {
        setSection(
            selection(HourAircraftState.Loading(aircraft(2), provisional = false, coverage = HourCoverage.FULL, capped = true))
        )

        text(R.string.watch_details_hour_capped).assertExists()
    }

    @Test
    fun `an uncapped hour does not say more matched`() {
        setSection(selection(complete(3, provisional = true, coverage = HourCoverage.PARTIAL)))

        count(3).assertExists()
        text(R.string.watch_details_hour_capped).assertDoesNotExist()
    }

    @Test
    fun `a single aircraft has no timeline`() {
        setSection(selection(complete(1)))

        composeRule.onNodeWithText("AC00", useUnmergedTree = true).assertExists()
        timelines().assertCountEquals(0)
    }

    @Test
    fun `two aircraft have a timeline each`() {
        setSection(selection(complete(2)))

        timelines().assertCountEquals(2)
    }

    companion object {
        private val HOUR = Instant.parse("2026-11-10T10:00:00Z")
    }
}

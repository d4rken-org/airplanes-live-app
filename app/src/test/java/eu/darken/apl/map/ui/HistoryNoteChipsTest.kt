package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.ReplayDay
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

class HistoryNoteChipsTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val day = ReplayDay.of(LocalDate.of(2026, 10, 14), utc)

    private val infos = mutableListOf<ReplayNote>()
    private val layouts = mutableListOf<Pair<Int, Int>>()

    private fun view(
        airborneOnly: Boolean = false,
        reducedDetail: Boolean = false,
    ) = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = day.start + 11 * 3_600_000L,
        playing = false,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        reducedDetail = reducedDetail,
        airborneOnly = airborneOnly,
    )

    private val airborneLabel get() = context.getString(R.string.map_history_airborne_only)
    private val airborneExplanation get() = context.getString(R.string.map_history_airborne_only_explanation)
    private val simplifiedLabel get() = context.getString(R.string.map_history_simplified_tracks)
    private val simplifiedExplanation get() = context.getString(R.string.map_history_simplified_tracks_explanation)

    private val gapPx get() = with(composeRule.density) { 8.dp.roundToPx() }

    /** The last (dateBarBottom, notesBottom) the overlay reported. */
    private val lastLayout get() = composeRule.runOnIdle { layouts.last() }

    private fun setChips(view: NativeMapViewModel.HistoryView) = composeRule.setContent {
        PreviewWrapper {
            HistoryNoteChips(view = view, onInfo = { infos += it })
        }
    }

    private fun setOverlay(
        view: MutableState<NativeMapViewModel.HistoryView>,
        scrubberTop: MutableState<Int?>,
        modifier: Modifier = Modifier,
    ) = composeRule.setContent {
        PreviewWrapper {
            Box(modifier) {
                HistoryTopOverlay(
                    view = view.value,
                    onPrevious = {},
                    onNext = {},
                    onClose = {},
                    onNoteInfo = { infos += it },
                    scrubberTop = { scrubberTop.value },
                    onLayout = { dateBarBottom, notesBottom -> layouts += dateBarBottom to notesBottom },
                )
            }
        }
    }

    private fun hasDescription(description: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(description))

    @Test
    fun `an area replay shows only the airborne chip`() {
        setChips(view(airborneOnly = true))

        composeRule.onNodeWithText(airborneLabel).assertIsDisplayed()
        composeRule.onNodeWithText(simplifiedLabel).assertDoesNotExist()
    }

    @Test
    fun `simplified tracks show only the simplified chip`() {
        setChips(view(reducedDetail = true))

        composeRule.onNodeWithText(simplifiedLabel).assertIsDisplayed()
        composeRule.onNodeWithText(airborneLabel).assertDoesNotExist()
    }

    @Test
    fun `both notes show both chips`() {
        setChips(view(airborneOnly = true, reducedDetail = true))

        composeRule.onNodeWithText(airborneLabel).assertIsDisplayed()
        composeRule.onNodeWithText(simplifiedLabel).assertIsDisplayed()
    }

    @Test
    fun `without a note there are no chips`() {
        setChips(view())

        composeRule.onNodeWithText(airborneLabel).assertDoesNotExist()
        composeRule.onNodeWithText(simplifiedLabel).assertDoesNotExist()
    }

    @Test
    fun `each chip is described by its explanation`() {
        setChips(view(airborneOnly = true, reducedDetail = true))

        composeRule.onNodeWithText(airborneLabel).assert(hasDescription(airborneExplanation))
        composeRule.onNodeWithText(simplifiedLabel).assert(hasDescription(simplifiedExplanation))
    }

    @Test
    fun `clicking a chip asks for its note`() {
        setChips(view(airborneOnly = true, reducedDetail = true))

        composeRule.onNodeWithText(airborneLabel).performClick()
        composeRule.onNodeWithText(simplifiedLabel).performClick()

        infos shouldBe listOf(ReplayNote.AIRBORNE_ONLY, ReplayNote.SIMPLIFIED)
    }

    @Test
    fun `notes coming and going leave the date bar where it is`() {
        val shown = mutableStateOf(view())
        val scrubberTop = mutableStateOf<Int?>(null)
        setOverlay(shown, scrubberTop)
        val (dateBarBottom, noNotes) = lastLayout
        dateBarBottom shouldBeGreaterThan 0
        noNotes shouldBe 0

        composeRule.runOnIdle { shown.value = view(reducedDetail = true) }
        lastLayout.first shouldBe dateBarBottom
        lastLayout.second shouldBeGreaterThan dateBarBottom + gapPx

        composeRule.runOnIdle { shown.value = view() }
        lastLayout shouldBe (dateBarBottom to 0)

        composeRule.runOnIdle { shown.value = view(airborneOnly = true) }
        val airborneBottom = lastLayout.second
        lastLayout.first shouldBe dateBarBottom
        airborneBottom shouldBeGreaterThan dateBarBottom + gapPx

        composeRule.runOnIdle { shown.value = view(airborneOnly = true, reducedDetail = true) }
        lastLayout.first shouldBe dateBarBottom
        lastLayout.second shouldBeGreaterThan dateBarBottom + gapPx

        composeRule.runOnIdle { shown.value = view(airborneOnly = true) }
        lastLayout shouldBe (dateBarBottom to airborneBottom)
    }

    @Test
    fun `a scrubber near the date bar hides the notes until it moves away`() {
        val shown = mutableStateOf(view(airborneOnly = true))
        val scrubberTop = mutableStateOf<Int?>(null)
        setOverlay(shown, scrubberTop)
        val (dateBarBottom, notesBottom) = lastLayout

        composeRule.runOnIdle { scrubberTop.value = notesBottom + gapPx - 1 }

        assertNoneDisplayed(airborneLabel)
        composeRule.onAllNodesWithContentDescription(airborneExplanation).assertCountEquals(0)
        composeRule.onAllNodesWithText(airborneLabel).assertCountEquals(0)
        lastLayout shouldBe (dateBarBottom to 0)

        composeRule.runOnIdle { scrubberTop.value = notesBottom + 10_000 }

        composeRule.onNodeWithText(airborneLabel)
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        infos shouldBe listOf(ReplayNote.AIRBORNE_ONLY)
        lastLayout shouldBe (dateBarBottom to notesBottom)
    }

    @Test
    fun `a row that drops to one line comes back without the scrubber moving`() {
        // Text widths depend on the graphics mode, so the narrow width comes from the measured single row
        var hostWidth by mutableStateOf(1000.dp)
        val shown = mutableStateOf(view(airborneOnly = true, reducedDetail = true))
        val scrubberTop = mutableStateOf<Int?>(null)
        setOverlay(
            shown,
            scrubberTop,
            Modifier.composed { Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(hostWidth) },
        )
        val oneRowBottom = lastLayout.second
        val rowEnd = composeRule.onNodeWithText(simplifiedLabel).getUnclippedBoundsInRoot().right
        composeRule.runOnIdle { hostWidth = rowEnd - 1.dp }
        val twoRowBottom = lastLayout.second
        twoRowBottom shouldBeGreaterThan oneRowBottom

        composeRule.runOnIdle { scrubberTop.value = oneRowBottom + gapPx }
        assertNoneDisplayed(airborneLabel)
        lastLayout.second shouldBe 0

        composeRule.runOnIdle { shown.value = view(airborneOnly = true) }

        composeRule.onNodeWithText(airborneLabel).assertIsDisplayed()
        lastLayout.second shouldBeGreaterThan 0
    }

    private fun assertNoneDisplayed(text: String) {
        val nodes = composeRule.onAllNodesWithText(text)
        repeat(nodes.fetchSemanticsNodes().size) { nodes[it].assertIsNotDisplayed() }
    }
}

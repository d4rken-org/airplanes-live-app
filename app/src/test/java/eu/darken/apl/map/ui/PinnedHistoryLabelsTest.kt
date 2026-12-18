package eu.darken.apl.map.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryAction
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest

class PinnedHistoryLabelsTest : BaseComposeTest() {

    private var historyClicks = 0

    private fun setChip(history: HistoryAction, pinned: Int) = composeRule.setContent {
        PreviewWrapper {
            SheetFloatingActions(
                sheetTop = { 0f },
                contentScroll = { 0 },
                progress = { 0f },
                safeTop = 0,
                sheetMaxWidth = with(LocalDensity.current) { 2_000.dp.roundToPx() },
                startInset = 0,
                endInset = 0,
                onRowHeight = {},
                follow = null,
                onToggleFollow = {},
                onShare = null,
                onClose = {},
                history = history,
                historyPinned = pinned,
                onHistory = { historyClicks++ },
            )
        }
    }

    private fun setButton(action: HistoryAction, count: Int) = composeRule.setContent {
        PreviewWrapper {
            PinnedHistoryButton(action = action, count = count, onClick = { historyClicks++ })
        }
    }

    // The chip is also composed unplaced to measure its width, so nodes are picked by placement
    private val isPlaced = SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }

    @Test
    fun `the history chip counts the pinned aircraft replayed along`() {
        setChip(HistoryAction.READY, pinned = 2)

        composeRule.onNode(hasText("History +2 pinned") and isPlaced).performClick()

        historyClicks shouldBe 1
    }

    @Test
    fun `the history chip with one pinned aircraft uses the singular`() {
        setChip(HistoryAction.READY, pinned = 1)

        composeRule.onNode(hasText("History +1 pinned") and isPlaced).assertIsDisplayed()
    }

    @Test
    fun `the history chip without other pins says History`() {
        setChip(HistoryAction.READY, pinned = 0)

        composeRule.onNode(hasText("History") and isPlaced).assertIsDisplayed()
        composeRule.onAllNodes(hasText("pinned", substring = true)).assertCountEquals(0)
    }

    @Test
    fun `a locked history chip with pins shows the Pro badge`() {
        setChip(HistoryAction.LOCKED, pinned = 3)

        composeRule.onNode(hasText("History +3 pinned") and isPlaced).assertIsDisplayed()
        composeRule.onNode(hasContentDescription("Requires upgrade, PRO") and isPlaced, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `the pinned history button counts the pins and opens their history`() {
        setButton(HistoryAction.READY, count = 4)

        composeRule.onNodeWithText("History of 4 pinned").performClick()

        historyClicks shouldBe 1
        composeRule.onAllNodes(hasContentDescription("Requires upgrade, PRO"), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `the pinned history button with one pin uses the singular`() {
        setButton(HistoryAction.READY, count = 1)

        composeRule.onNodeWithText("History of 1 pinned").assertIsDisplayed()
    }

    @Test
    fun `a locked pinned history button shows the Pro badge and still offers the upgrade`() {
        setButton(HistoryAction.LOCKED, count = 2)

        composeRule.onNodeWithContentDescription("Requires upgrade, PRO", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("History of 2 pinned").performClick()

        historyClicks shouldBe 1
    }

    @Test
    fun `a loading pinned history button can't be pressed again`() {
        setButton(HistoryAction.LOADING, count = 2)

        composeRule.onNodeWithText("History of 2 pinned").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "ru")
    fun `Russian labels take the plural form of the count`() {
        setButton(HistoryAction.READY, count = 2)

        composeRule.onNodeWithText("История 2 закреплённых").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "ru")
    fun `Russian chip labels take the form for one`() {
        setChip(HistoryAction.READY, pinned = 21)

        composeRule.onNode(hasText("История +21 закреплённое") and isPlaced).assertIsDisplayed()
    }
}

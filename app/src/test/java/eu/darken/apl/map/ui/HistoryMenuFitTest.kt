package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayTail
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.LocalDate
import java.time.ZoneId

/** The replay menu with both items on a 411dp phone, the scrubber placed as on the map. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryMenuFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val utc = ZoneId.of("UTC")
    private val day = ReplayDay.of(LocalDate.of(2026, 10, 14), utc)

    private val timeline = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..30).map { TrailPoint(50.0, 8.0, 35_000.0, day.start + 10 * 3_600_000L + it * 60_000L) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    /** Pinned aircraft with a highlight: Stats and Whole day, both on so their checks show. */
    private val view = NativeMapViewModel.HistoryView(
        zone = utc,
        day = day,
        cursor = day.start + 10 * 3_600_000L,
        playing = false,
        speed = 300,
        canGoBack = false,
        canGoForward = false,
        hex = "3C6444",
        timeline = timeline,
        aircraftDay = timeline.day(day.date),
        aircraftCount = 3,
        statsOn = true,
        wholeDay = true,
        wholeDayOffered = true,
    )

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    /** May wrap, but only between words, and not shortened or cut off. */
    private fun assertWhole(text: String) = withClue(text) {
        val layout = composeRule.onAllNodes(hasText(text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .single()
            .textLayout()
        layout.didOverflowHeight shouldBe false
        (0 until layout.lineCount).forEach { layout.isLineEllipsized(it) shouldBe false }
        layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) shouldBe text.length
        (0 until layout.lineCount - 1).forEach { line ->
            val end = layout.getLineEnd(line)
            val before = text[end - 1]
            val after = text.getOrNull(end)
            withClue("line $line ends after \"${text.substring(0, end)}\"") {
                // A hyphen at the end of a line is the text's own: the layout's text is the source text
                (before.isWhitespace() || after?.isWhitespace() == true || before == '-') shouldBe true
            }
        }
    }

    private val labels: List<String>
        get() = listOf(R.string.map_history_stats, R.string.map_history_whole_day).map { context.getString(it) }

    private val descriptions: List<String>
        get() = listOf(
            context.getString(R.string.map_history_stats_description),
            context.getString(R.string.map_history_whole_day_description, ReplayTail.TAIL_MS / 60_000),
        )

    private fun openMenu(fontScale: Float) {
        composeRule.setContent {
            PreviewWrapper {
                Box(Modifier.fillMaxSize()) {
                    HistoryScrubber(
                        view = view,
                        follow = false,
                        onSeek = {},
                        onTogglePlaying = {},
                        onCycleSpeed = {},
                        onToggleFollow = {},
                        onRetry = {},
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp)
                            .widthIn(max = BottomSheetDefaults.SheetMaxWidth - 24.dp)
                            .fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.density.fontScale shouldBe fontScale

        composeRule.onNodeWithContentDescription(context.getString(R.string.map_history_more_options)).performClick()
        composeRule.waitForIdle()
    }

    private fun assertFits(fontScale: Float) {
        openMenu(fontScale)

        // 411dp less the scrubber's 12dp on each side is wider than the menu's cap
        val itemWidth = with(composeRule.density) { 360.dp.roundToPx() }
        labels.forEach { text ->
            withClue(text) {
                composeRule.onAllNodes(hasText(text) and isToggleable()).fetchSemanticsNodes().single()
                    .size.width shouldBe itemWidth
            }
        }
        (labels + descriptions).forEach { assertWhole(it) }
    }

    /** At very large fonts the descriptions give way: labels whole, checks still shown. */
    private fun assertLabelsFit(fontScale: Float) {
        openMenu(fontScale)

        labels.forEach { assertWhole(it) }
        descriptions.forEach { text ->
            withClue(text) { composeRule.onAllNodes(hasText(text), useUnmergedTree = true).assertCountEquals(0) }
        }
        labels.forEach { text ->
            withClue(text) { composeRule.onNode(hasText(text) and isToggleable()).assertIsOn() }
        }
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-420dpi")
    fun `English menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `English menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi")
    fun `German menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `German menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "es-w411dp-h891dp-420dpi")
    fun `Spanish menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "es-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `Spanish menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "fr-w411dp-h891dp-420dpi")
    fun `French menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "fr-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `French menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "it-w411dp-h891dp-420dpi")
    fun `Italian menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "it-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `Italian menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "ru-w411dp-h891dp-420dpi")
    fun `Russian menu fits`() = assertFits(1f)

    @Test
    @Config(qualifiers = "ru-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `Russian menu fits at large font`() = assertFits(1.3f)

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-420dpi", fontScale = 1.5f)
    fun `English menu labels fit at 150 percent font`() = assertLabelsFit(1.5f)

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun `English menu labels fit at 200 percent font`() = assertLabelsFit(2.0f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi", fontScale = 1.5f)
    fun `German menu labels fit at 150 percent font`() = assertLabelsFit(1.5f)

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun `German menu labels fit at 200 percent font`() = assertLabelsFit(2.0f)
}

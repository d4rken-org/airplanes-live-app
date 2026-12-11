package eu.darken.apl.watch.ui.details

import android.content.Context
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.After
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

/** The hour card's header on a common phone, inside the details screen's side padding. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HourAircraftSectionFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val originalZone: TimeZone = TimeZone.getDefault()

    /** Lays a text out like the Map button's label, shortened with "…" to the given width. */
    private var labelFit: (String, Int) -> TextLayoutResult = { _, _ -> error("setCard() first") }

    @After
    fun restore() {
        TimeZone.setDefault(originalZone)
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
    }

    private fun setCard(use24Hour: Boolean): String {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, if (use24Hour) "24" else "12")
        DateFormat.is24HourFormat(context) shouldBe use24Hour

        val selection = WatchDetailsViewModel.HourSelection(
            range = HOUR.minus(Duration.ofDays(7))..HOUR.plus(Duration.ofHours(3)),
            selected = listOf(HOUR),
            aircraft = HourAircraftState.Complete(
                aircraft = listOf(
                    HourAircraft("3C65A3", HOUR.plusSeconds(600), "DLH4AB", "D-AIBC", "A319", "Lufthansa"),
                    HourAircraft("4CA2D5", HOUR.plusSeconds(1_800), registration = "EI-DCL", aircraftType = "B738"),
                ),
                provisional = false,
                coverage = HourCoverage.FULL,
            ),
            replayAll = true,
        )

        composeRule.setContent {
            PreviewWrapper {
                val measurer = rememberTextMeasurer()
                val style = MaterialTheme.typography.labelLarge
                labelFit = { text, maxWidth ->
                    measurer.measure(
                        text = text,
                        style = style,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        constraints = Constraints(maxWidth = maxWidth),
                    )
                }
                HourAircraftSection(
                    selection = selection,
                    grid = null,
                    onPreviousHour = {},
                    onNextHour = {},
                    onClose = {},
                    onRetry = {},
                    onAircraftClick = {},
                    onReplayAll = {},
                    // As inside the details screen's history section
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth(),
                )
            }
        }
        composeRule.waitForIdle()

        return hourRangeText(context, HOUR, HOUR, ZoneId.of("UTC"))
    }

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    private class Bounds(val name: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlapsVertically(other: Bounds) = top < other.bottom && other.top < bottom
        fun intersects(other: Bounds) = overlapsVertically(other) && left < other.right && other.left < right
        override fun toString() = "$name=[$left, $top, $right, $bottom]"
    }

    // Unlike boundsInRoot, not clipped to the window
    private fun SemanticsNode.boundsNamed(name: String) = Bounds(
        name = name,
        left = positionInRoot.x,
        top = positionInRoot.y,
        right = positionInRoot.x + size.width,
        bottom = positionInRoot.y + size.height,
    )

    private fun described(id: Int, name: String) = composeRule
        .onNodeWithContentDescription(context.getString(id))
        .fetchSemanticsNode()
        .boundsNamed(name)

    private fun stepper(): Bounds {
        val previous = described(R.string.watch_details_hour_previous_action, "previous")
        val next = described(R.string.watch_details_hour_next_action, "next")
        return Bounds("stepper", previous.left, previous.top, next.right, next.bottom)
    }

    private fun mapButton() = described(R.string.watch_details_hour_map_action, "map")

    private fun closeButton() = described(R.string.common_close_action, "close")

    private fun assertTitleWhole(title: String) = withClue("title \"$title\"") {
        val layout = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().textLayout()
        layout.isLineEllipsized(0) shouldBe false
        layout.getLineEnd(0, visibleEnd = true) shouldBe title.length
    }

    private fun assertLabelWhole() {
        val label = context.getString(R.string.map_page_label)
        val width = composeRule.onNodeWithTag(HOUR_MAP_LABEL_TAG, useUnmergedTree = true).fetchSemanticsNode().size.width
        withClue("label \"$label\" in $width px") {
            val layout = labelFit(label, width)
            layout.isLineEllipsized(0) shouldBe false
            layout.getLineEnd(0, visibleEnd = true) shouldBe label.length
        }
    }

    /** In the stepper's row or wholly below it, never under the close button. */
    private fun assertButtonPlaced() {
        val stepper = stepper()
        val button = mapButton()
        val close = closeButton()
        withClue("$stepper $button $close") {
            (stepper.overlapsVertically(button) || button.top >= stepper.bottom) shouldBe true
            stepper.intersects(button) shouldBe false
            button.intersects(close) shouldBe false
            stepper.intersects(close) shouldBe false
        }
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi")
    fun `German with a 24-hour clock fits the stepper and the button in one row`() {
        val title = setCard(use24Hour = true)

        assertTitleWhole(title)
        assertLabelWhole()
        val stepper = stepper()
        val button = mapButton()
        withClue("$stepper $button") {
            stepper.overlapsVertically(button) shouldBe true
        }
        assertButtonPlaced()
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-420dpi")
    fun `English with a 12-hour clock fits`() {
        val title = setCard(use24Hour = false)

        assertTitleWhole(title)
        assertLabelWhole()
        assertButtonPlaced()
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-420dpi", fontScale = 1.3f)
    fun `German at a large font fits`() {
        val title = setCard(use24Hour = true)
        composeRule.density.fontScale shouldBe 1.3f

        assertTitleWhole(title)
        assertLabelWhole()
        assertButtonPlaced()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h800dp-420dpi")
    fun `English with a 12-hour clock on a narrow phone keeps the stepper apart from the close button`() {
        val title = setCard(use24Hour = false)

        val layout = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().textLayout()
        val next = described(R.string.watch_details_hour_next_action, "next")
        val close = closeButton()
        val gap = close.left - next.right
        val minGap = with(composeRule.density) { 8.dp.toPx() }
        withClue("title \"$title\" $next $close gap=$gap px, min=$minGap px") {
            // The trigger: the stepper takes all the width it is given, its title is cut short
            layout.isLineEllipsized(0) shouldBe true
            next.overlapsVertically(close) shouldBe true
            (gap >= minGap) shouldBe true
        }
    }

    companion object {
        private val HOUR = Instant.parse("2026-11-10T10:00:00Z")
    }
}

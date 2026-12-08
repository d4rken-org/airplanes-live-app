package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.util.Locale

/** The legend on a small phone at the largest font size. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapLegendDialogFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    /** May wrap, but not shortened and not cut off. */
    private fun SemanticsNode.assertWhole(name: String, text: String) = withClue(name) {
        val layout = textLayout()
        layout.didOverflowHeight shouldBe false
        (0 until layout.lineCount).forEach { layout.isLineEllipsized(it) shouldBe false }
        layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) shouldBe text.length
    }

    private val SemanticsNode.left: Float get() = positionInRoot.x
    private val SemanticsNode.right: Float get() = positionInRoot.x + size.width

    private fun assertFits(units: AircraftUnits) {
        val formatter = UnitFormatter(units, DistanceUnit.KILOMETERS, Locale.ENGLISH)
        val labels = altitudeLegendStops().mapIndexed { index, (feet, _) ->
            val altitude = formatter.altitude(feet).text(context.resources)
            if (index == 0) context.getString(R.string.map_legend_altitude_and_above_x, altitude) else altitude
        }

        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides formatter) {
                    MapLegendDialog(militaryHighlight = true, watchHighlight = true, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.density.fontScale shouldBe 2f

        val inDialog = hasAnyAncestor(isDialog())
        val dialogNode = composeRule.onNode(isDialog()).fetchSemanticsNode()
        labels.forEach { label ->
            val node = composeRule.onAllNodes(hasText(label) and inDialog, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .single()
            node.assertWhole(label, label)
            withClue("$label=[${node.left}, ${node.right}] dialog=[${dialogNode.left}, ${dialogNode.right}]") {
                node.left shouldBeGreaterThanOrEqual dialogNode.left
                node.right shouldBeLessThanOrEqual dialogNode.right
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.map_legend_watched_area_title))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_close_action)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `feet labels fit at the largest font`() = assertFits(AircraftUnits.AVIATION)

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `metre labels fit at the largest font`() = assertFits(AircraftUnits.METRIC)
}

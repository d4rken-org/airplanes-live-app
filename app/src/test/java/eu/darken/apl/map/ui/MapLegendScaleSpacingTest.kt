package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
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
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.util.Locale
import kotlin.math.abs

@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapLegendScaleSpacingTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    private fun assertEqualSpacing(units: AircraftUnits, case: String) {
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
        val centers = labels.map { label ->
            val node = composeRule.onAllNodes(hasText(label) and inDialog, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .single()
            val layout = node.textLayout()
            val center = node.positionInRoot.y + node.size.height / 2f
            println(
                "[$case] label='$label' lineCount=${layout.lineCount} height=${node.size.height} " +
                    "top=${node.positionInRoot.y} centre=$center"
            )
            center
        }

        val diffs = centers.zipWithNext { a, b -> b - a }
        println("[$case] diffs=$diffs")
        val reference = diffs.first()
        diffs.forEachIndexed { index, diff ->
            val pair = "'${labels[index]}' -> '${labels[index + 1]}'"
            val refPair = "'${labels[0]}' -> '${labels[1]}'"
            withClue("$case: spacing $pair = $diff px vs $refPair = $reference px") {
                abs(diff - reference) shouldBeLessThanOrEqual 1.5f
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `feet stops are equally spaced`() = assertEqualSpacing(AircraftUnits.AVIATION, "w320 feet")

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `metre stops are equally spaced`() = assertEqualSpacing(AircraftUnits.METRIC, "w320 metre")
}

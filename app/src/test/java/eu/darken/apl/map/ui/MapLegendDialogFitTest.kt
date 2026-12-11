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
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetInfo
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetLegendItem
import eu.darken.apl.map.ui.NativeMapViewModel.WindBand
import eu.darken.apl.map.ui.NativeMapViewModel.WindInfo
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.After
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/** The legend on a small phone at the largest font size. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapLegendDialogFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val originalZone: TimeZone = TimeZone.getDefault()

    @After
    fun restoreZone() {
        TimeZone.setDefault(originalZone)
    }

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

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `the wind entry fits at the largest font`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val wind = WindInfo(
            levels = emptyList(),
            defaultLevel = null,
            // 2026-12-10T14:00:00Z
            validTime = 1_796_911_200_000L,
            bands = listOf(
                WindBand(minKt = 70, color = "#90caf9", opacity = 0.35),
                WindBand(minKt = 100, color = "#ffb74d", opacity = 0.45),
                WindBand(minKt = 130, color = "#e57373", opacity = 0.5),
                WindBand(minKt = 160, color = "#ba68c8", opacity = 0.55),
            ),
        )
        val locale = context.resources.configuration.locales[0]
        val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "EEEMMMdHm" else "EEEMMMdhm"
        val time = bestDateTimeFormatter(locale, skeleton)
            .format(Instant.ofEpochMilli(wind.validTime!!).atZone(ZoneId.of("UTC")))
        val keyLabels = listOf(
            context.getString(R.string.map_legend_wind_calm),
            context.getString(R.string.map_legend_wind_knots_x, 5),
            context.getString(R.string.map_legend_wind_knots_x, 10),
            context.getString(R.string.map_legend_wind_knots_x, 50),
        )
        val texts = listOf(
            context.getString(R.string.map_legend_wind_title),
            context.getString(R.string.map_legend_wind_text),
            context.getString(R.string.map_legend_wind_levels),
        ) + keyLabels + listOf(
            context.getString(R.string.map_legend_wind_jet_title),
            context.getString(R.string.map_legend_wind_jet_text),
            context.getString(R.string.map_legend_wind_jet_band_x_y, 70, 100),
            context.getString(R.string.map_legend_wind_jet_band_x_y, 100, 130),
            context.getString(R.string.map_legend_wind_jet_band_x_y, 130, 160),
            context.getString(R.string.map_legend_wind_jet_band_from_x, 160),
            context.getString(R.string.map_legend_wind_valid_x, time),
            context.getString(R.string.map_legend_wind_disclaimer),
        )

        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.ENGLISH),
                ) {
                    MapLegendDialog(militaryHighlight = true, watchHighlight = true, wind = wind, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.density.fontScale shouldBe 2f

        val inDialog = hasAnyAncestor(isDialog())
        val dialogNode = composeRule.onNode(isDialog()).fetchSemanticsNode()
        texts.forEach { text ->
            val interaction = composeRule.onNode(hasText(text) and inDialog, useUnmergedTree = true)
            interaction.performScrollTo().assertIsDisplayed()
            val node = interaction.fetchSemanticsNode()
            node.assertWhole(text, text)
            withClue("$text=[${node.left}, ${node.right}] dialog=[${dialogNode.left}, ${dialogNode.right}]") {
                node.left shouldBeGreaterThanOrEqual dialogNode.left
                node.right shouldBeLessThanOrEqual dialogNode.right
            }
        }
        // Four in a row, a label broken inside a word would still count as whole
        keyLabels.forEach { label ->
            withClue(label) {
                composeRule.onNode(hasText(label) and inDialog, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .textLayout()
                    .lineCount shouldBe 1
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h480dp-420dpi", fontScale = 2f)
    fun `the SIGMETs entry fits at the largest font`() {
        val sigmets = SigmetInfo(
            fillOpacity = 0.2,
            items = listOf(
                SigmetLegendItem(id = "ts", title = null, color = "#e53935"),
                SigmetLegendItem(id = "turb", title = null, color = "#fb8c00"),
                SigmetLegendItem(id = "ice", title = null, color = "#1e88e5"),
                SigmetLegendItem(id = "va", title = null, color = "#6d4c41"),
                SigmetLegendItem(id = "mtw", title = null, color = "#8e24aa"),
                SigmetLegendItem(id = "tc", title = null, color = "#00897b"),
                SigmetLegendItem(id = "dust", title = null, color = "#fdd835"),
                SigmetLegendItem(id = "xx", title = "Other hazard", color = "#a1887f"),
            ),
        )
        val texts = listOf(
            context.getString(R.string.map_legend_sigmets_title),
            context.getString(R.string.map_legend_sigmets_text),
            context.getString(R.string.map_legend_sigmets_hazard_ts),
            context.getString(R.string.map_legend_sigmets_hazard_turb),
            context.getString(R.string.map_legend_sigmets_hazard_ice),
            context.getString(R.string.map_legend_sigmets_hazard_va),
            context.getString(R.string.map_legend_sigmets_hazard_mtw),
            context.getString(R.string.map_legend_sigmets_hazard_tc),
            context.getString(R.string.map_legend_sigmets_hazard_dust),
            "Other hazard",
            context.getString(R.string.map_legend_sigmets_validity),
            context.getString(R.string.map_legend_sigmets_disclaimer),
        )

        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalUnitFormatter provides UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.ENGLISH),
                ) {
                    MapLegendDialog(militaryHighlight = true, watchHighlight = true, sigmets = sigmets, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.density.fontScale shouldBe 2f

        val inDialog = hasAnyAncestor(isDialog())
        val dialogNode = composeRule.onNode(isDialog()).fetchSemanticsNode()
        texts.forEach { text ->
            val interaction = composeRule.onNode(hasText(text) and inDialog, useUnmergedTree = true)
            interaction.performScrollTo().assertIsDisplayed()
            val node = interaction.fetchSemanticsNode()
            node.assertWhole(text, text)
            withClue("$text=[${node.left}, ${node.right}] dialog=[${dialogNode.left}, ${dialogNode.right}]") {
                node.left shouldBeGreaterThanOrEqual dialogNode.left
                node.right shouldBeLessThanOrEqual dialogNode.right
            }
        }
    }
}

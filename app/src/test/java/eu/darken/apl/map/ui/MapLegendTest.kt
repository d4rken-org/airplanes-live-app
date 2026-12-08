package eu.darken.apl.map.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.util.Locale

private const val MILITARY_OFF = "Highlight military is off"
private const val WATCH_OFF = "Highlight watched is off"

class MapLegendTest : BaseComposeTest() {

    @Test
    fun `the scale lists every altitude colour but ground, highest first`() {
        val stops = altitudeLegendStops()

        stops.map { it.first } shouldBe listOf(40_000, 30_000, 20_000, 10_000, 5_000, 0)
        stops.toSet() shouldBe ALTITUDE_COLORS.filter { it.first != GROUND_ALTITUDE }.toSet()
    }

    @Test
    fun `the ground swatch has the map's ground colour`() {
        altitudeLegendGroundColor() shouldBe altitudeColor(GROUND_ALTITUDE)
        altitudeLegendGroundColor() shouldBe ALTITUDE_COLORS.single { it.first == GROUND_ALTITUDE }.second
        altitudeLegendStops().map { it.second } shouldNotContain altitudeLegendGroundColor()
    }

    @Test
    fun `dashes scale with the line width`() {
        dashIntervalsDp(GAP_DASH, GAP_LINE_WIDTH) shouldBe listOf(6f, 4f)
        dashIntervalsDp(WATCH_ZONE_DASH, WATCH_ZONE_OUTLINE_WIDTH) shouldBe listOf(4.5f, 3f)
    }

    private fun setLegend(
        militaryHighlight: Boolean = true,
        watchHighlight: Boolean = true,
        units: AircraftUnits = AircraftUnits.AVIATION,
    ) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(units, DistanceUnit.KILOMETERS, Locale.ENGLISH),
            ) {
                MapLegendContent(militaryHighlight = militaryHighlight, watchHighlight = watchHighlight)
            }
        }
    }

    private fun note(text: String, entryTag: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(entryTag)))

    @Test
    fun `with military highlighting off only the military entry says so`() {
        setLegend(militaryHighlight = false)

        note(MILITARY_OFF, MAP_LEGEND_MILITARY_TAG).assertExists()
        composeRule.onNodeWithText(WATCH_OFF).assertDoesNotExist()
    }

    @Test
    fun `with watch highlighting off both watched entries say so`() {
        setLegend(watchHighlight = false)

        note(WATCH_OFF, MAP_LEGEND_WATCHED_TAG).assertExists()
        note(WATCH_OFF, MAP_LEGEND_WATCHED_AREA_TAG).assertExists()
        composeRule.onNodeWithText(MILITARY_OFF).assertDoesNotExist()
    }

    @Test
    fun `with both on no entry is noted as off`() {
        setLegend()

        composeRule.onNodeWithText("is off", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the top of the scale is in the user's units`() {
        setLegend(units = AircraftUnits.METRIC)

        composeRule.onNodeWithText("12,190 m and above").assertExists()
    }

    @Test
    fun `the top of the scale in feet`() {
        setLegend(units = AircraftUnits.AVIATION)

        composeRule.onNodeWithText("40,000 ft and above").assertExists()
    }
}

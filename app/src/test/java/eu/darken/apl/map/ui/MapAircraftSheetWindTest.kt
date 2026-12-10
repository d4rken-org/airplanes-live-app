package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.common.units.text
import eu.darken.apl.map.core.MapAircraftDetails
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.util.Locale

class MapAircraftSheetWindTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val aviation = UnitFormatter(AircraftUnits.AVIATION, DistanceUnit.KILOMETERS, Locale.US)
    private val metric = UnitFormatter(AircraftUnits.METRIC, DistanceUnit.KILOMETERS, Locale.US)

    // No callsign and no squawk, so only the wind can explain flight data
    private val details = MapAircraftDetails(
        hex = "4CA2B1",
        tempC = -59,
        windFromDegrees = 322.0,
        windSpeedKt = 75.0,
        headwindKt = -64.3,
    )

    private fun setSheet(
        details: () -> MapAircraftDetails = { this.details },
        units: UnitFormatter = aviation,
    ) {
        composeRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalUnitFormatter provides units) {
                    AircraftDetailsSheetContent(
                        details = details(),
                        loading = false,
                        note = null,
                        route = null,
                        routeProgress = RouteProgress.Unknown,
                        progress = { 0f },
                        topInset = 0,
                        maxPhotoHeight = 0,
                        onCollapsedHeight = {},
                        watched = false,
                        seen = null,
                        serverNow = { 0L },
                        placeAction = AircraftPlaceAction.ShowOnMap(onClick = {}),
                        onWatchAction = {},
                        onWatchWithNote = {},
                        onPhotoClick = {},
                    )
                }
            }
        }
        // The details are the list's second item, below the glance
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
    }

    private fun setSheet(details: MapAircraftDetails, units: UnitFormatter = aviation) =
        setSheet(details = { details }, units = units)

    private fun clickLabel(label: String) = SemanticsMatcher("click label is '$label'") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private val inDialog = hasAnyAncestor(isDialog())
    private val inDialogScroll = hasAnyAncestor(hasScrollAction() and hasAnyAncestor(isDialog()))

    private fun string(id: Int) = context.getString(id)

    private val flightHeader get() = string(R.string.map_aircraft_details_section_flight_data)
    private val explainFlight get() = string(R.string.map_aircraft_details_explain_flight)
    private val windLabel get() = string(R.string.map_aircraft_details_wind_label)
    private val tempLabel get() = string(R.string.map_aircraft_details_temp_label)
    private val windExplanation get() = string(R.string.aircraft_wind_explanation)
    private val headwindPrefix get() = context.getString(R.string.map_aircraft_details_headwind_x, "")
    private val tailwindPrefix get() = context.getString(R.string.map_aircraft_details_tailwind_x, "")

    private fun speed(units: UnitFormatter, knots: Double) = units.speed(knots).text(context.resources)

    private fun windValue(units: UnitFormatter, fromDegrees: Double, knots: Double) = context.getString(
        R.string.map_aircraft_details_wind_value_x_y,
        units.degrees(fromDegrees).text(context.resources),
        speed(units, knots),
    )

    private fun headwind(units: UnitFormatter, knots: Double) =
        context.getString(R.string.map_aircraft_details_headwind_x, speed(units, knots))

    private fun tailwind(units: UnitFormatter, knots: Double) =
        context.getString(R.string.map_aircraft_details_tailwind_x, speed(units, knots))

    private fun node(text: String): SemanticsNodeInteraction =
        composeRule.onNode(hasText(text), useUnmergedTree = true).performScrollTo()

    private fun assertNoText(text: String, substring: Boolean = false) {
        composeRule.onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).assertCountEquals(0)
    }

    private fun assertNoSecondLine() {
        assertNoText(headwindPrefix, substring = true)
        assertNoText(tailwindPrefix, substring = true)
    }

    private fun assertNoFlightExplanation() {
        composeRule.onAllNodes(clickLabel(explainFlight)).assertCountEquals(0)
    }

    private fun openFlightData() {
        composeRule.onNode(hasText(flightHeader) and hasClickAction() and inDialog.not()).performScrollTo().performClick()
        composeRule.onNode(hasText(flightHeader) and inDialog).assertExists()
    }

    /** The texts of the dialog's scrolling body, in order. */
    private fun dialogBody(): List<String> = composeRule
        .onAllNodes(inDialogScroll and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }

    @Test
    fun `wind shows direction and speed over the tailwind, before the temperature`() {
        setSheet()

        node(windValue(aviation, 322.0, 75.0)).assertExists()
        node(tailwind(aviation, 64.3)).assertExists()

        // Both read after the last scroll, so their positions compare
        node(tempLabel)
        val windTop = composeRule.onNode(hasText(windLabel), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        val tempTop = composeRule.onNode(hasText(tempLabel), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

        windTop shouldBeLessThan tempTop
    }

    @Test
    fun `a positive component is a headwind`() {
        setSheet(details.copy(headwindKt = 30.2))

        node(windValue(aviation, 322.0, 75.0)).assertExists()
        node(headwind(aviation, 30.2)).assertExists()
        assertNoText(tailwindPrefix, substring = true)
    }

    @Test
    fun `no component leaves the wind on one line`() {
        setSheet(details.copy(headwindKt = null))

        node(windValue(aviation, 322.0, 75.0)).assertExists()
        assertNoSecondLine()
    }

    @Test
    fun `a component below half a knot leaves the wind on one line`() {
        setSheet(details.copy(headwindKt = 0.4))

        node(windValue(aviation, 322.0, 75.0)).assertExists()
        assertNoSecondLine()
    }

    @Test
    fun `no wind shows no wind row and no flight data explanation`() {
        setSheet(details.copy(windFromDegrees = null, windSpeedKt = null, headwindKt = null))

        node(tempLabel).assertExists()
        assertNoText(windLabel)
        assertNoFlightExplanation()
    }

    @Test
    fun `a direction without a speed shows nothing of the wind`() {
        setSheet(details.copy(windSpeedKt = null))

        node(tempLabel).assertExists()
        assertNoText(windLabel)
        assertNoSecondLine()
        assertNoFlightExplanation()
    }

    @Test
    fun `a speed without a direction shows nothing of the wind`() {
        setSheet(details.copy(windFromDegrees = null))

        node(tempLabel).assertExists()
        assertNoText(windLabel)
        assertNoSecondLine()
        assertNoFlightExplanation()
    }

    @Test
    fun `calm wind shows only its speed`() {
        setSheet(details.copy(windSpeedKt = 0.3))

        node(windLabel).assertExists()
        node(speed(aviation, 0.3)).assertExists()
        assertNoText(aviation.degrees(322.0).text(context.resources), substring = true)
        assertNoSecondLine()
        composeRule.onAllNodes(clickLabel(explainFlight)).assertCountEquals(1)
    }

    @Test
    fun `metric units show both lines in km per hour`() {
        setSheet(details, units = metric)

        node(windValue(metric, 322.0, 75.0)).assertExists()
        node(tailwind(metric, 64.3)).assertExists()
        assertNoText(windValue(aviation, 322.0, 75.0))
    }

    @Test
    fun `wind alone explains flight data until it becomes half a pair`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openFlightData()
        dialogBody() shouldBe listOf(windLabel, windExplanation)

        current.value = current.value.copy(windSpeedKt = null)
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertNoFlightExplanation()
    }

    @Test
    fun `wind is explained after the callsign and the squawk`() {
        setSheet(details.copy(callsign = "RYR1234", squawk = "7700"))

        openFlightData()

        dialogBody() shouldBe listOf(
            string(R.string.map_aircraft_details_callsign_label),
            string(R.string.aircraft_callsign_explanation),
            string(R.string.common_squawk_label),
            string(R.string.aircraft_squawk_explanation_intro),
            "7700: " + string(R.string.aircraft_squawk_meaning_7700),
            windLabel,
            windExplanation,
        )
    }
}

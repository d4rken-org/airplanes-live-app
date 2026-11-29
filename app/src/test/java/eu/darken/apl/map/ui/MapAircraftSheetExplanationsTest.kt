package eu.darken.apl.map.ui

import android.content.Context
import androidx.activity.ComponentDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.main.core.aircraft.AircraftSourceType
import eu.darken.apl.map.core.MapAircraftDetails
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.shadows.ShadowDialog
import testhelper.BaseComposeTest
import java.time.Instant

class MapAircraftSheetExplanationsTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val details = MapAircraftDetails(
        hex = "4CA2B1",
        callsign = "RYR1234",
        altitudeFt = 35_000,
        vertRateFpm = 1_200,
        squawk = "1000",
        position = "51.5000, -0.1000",
        sourceType = AircraftSourceType.ADSB,
        source = "adsb_icao",
    )

    private val route = FlightRoute(
        callsign = "RYR1234",
        origin = Airport(icaoCode = "EDDM", iataCode = "MUC", name = "Munich", countryName = "Germany"),
        destination = Airport(icaoCode = "EGLL", iataCode = "LHR", name = "Heathrow", countryName = "United Kingdom"),
        seenAt = Instant.EPOCH,
    )

    private val squawkSearches = mutableListOf<String>()
    private val copies = mutableListOf<String>()

    private fun setSheet(
        details: () -> MapAircraftDetails = { this.details },
        route: FlightRoute? = null,
        squawkLinks: Boolean = true,
        copying: Boolean = true,
        scrollToDetails: Boolean = true,
        expanded: Boolean = false,
    ) {
        composeRule.setContent {
            PreviewWrapper {
                AircraftDetailsSheetContent(
                    details = details(),
                    loading = false,
                    note = null,
                    route = route,
                    routeProgress = RouteProgress.Unknown,
                    progress = { if (expanded) 1f else 0f },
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
                    onSquawkClick = if (squawkLinks) { squawk -> squawkSearches.add(squawk) } else null,
                    onCopy = if (copying) { text -> copies.add(text) } else null,
                )
            }
        }
        // The details are the list's second item, below the glance
        if (scrollToDetails) composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
    }

    private fun setSheet(
        details: MapAircraftDetails,
        route: FlightRoute? = null,
        squawkLinks: Boolean = true,
        expanded: Boolean = false,
    ) = setSheet(details = { details }, route = route, squawkLinks = squawkLinks, expanded = expanded)

    private fun clickLabel(label: String) = SemanticsMatcher("click label is '$label'") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val inDialog = hasAnyAncestor(isDialog())
    private val inDialogScroll = hasAnyAncestor(hasScrollAction() and hasAnyAncestor(isDialog()))

    private fun string(id: Int) = context.getString(id)

    private val routeHeader get() = string(R.string.map_aircraft_details_section_route)
    private val aircraftHeader get() = string(R.string.map_aircraft_details_section_aircraft)
    private val flightHeader get() = string(R.string.map_aircraft_details_section_flight_data)
    private val positionHeader get() = string(R.string.map_aircraft_details_section_position)

    private val explainAircraft get() = string(R.string.map_aircraft_details_explain_aircraft)
    private val explainFlight get() = string(R.string.map_aircraft_details_explain_flight)
    private val explainPosition get() = string(R.string.map_aircraft_details_explain_position)
    private val explainSquawk get() = string(R.string.map_aircraft_details_explain_squawk)

    private val squawkLabel get() = string(R.string.common_squawk_label)
    private val sourceLabel get() = string(R.string.map_aircraft_details_source_label)
    private val callsignLabel get() = string(R.string.map_aircraft_details_callsign_label)
    private val hexLabel get() = string(R.string.common_hex_label)

    private val squawkIntro get() = string(R.string.aircraft_squawk_explanation_intro)
    private val sourceIntro get() = string(R.string.aircraft_source_explanation_intro)
    private val hexExplanation get() = string(R.string.aircraft_hex_explanation)
    private val callsignExplanation get() = string(R.string.aircraft_callsign_explanation)

    private val squawk1000Lines
        get() = listOf(
            "1000 (Europe): " + string(R.string.aircraft_squawk_meaning_1000_europe),
            "1000 (United States): " + string(R.string.aircraft_squawk_meaning_1000_us),
            "1000 (Canada): " + string(R.string.aircraft_squawk_meaning_1000_canada),
        )

    private fun node(text: String) = composeRule.onNode(hasText(text), useUnmergedTree = true).performScrollTo()

    /** A section header outside of the dialog. */
    private fun header(text: String): SemanticsNodeInteraction =
        composeRule.onNode(hasText(text) and inDialog.not()).performScrollTo()

    private fun assertHeaderButton(text: String, label: String) {
        header(text).assert(clickLabel(label)).assert(isButton).assert(isHeading)
    }

    private fun assertPlainHeader(text: String) {
        header(text).assert(hasClickAction().not()).assert(isHeading)
    }

    private fun openSection(text: String) {
        composeRule.onNode(hasText(text) and hasClickAction() and inDialog.not()).performScrollTo().performClick()
        composeRule.onNode(hasText(text) and inDialog).assertExists()
    }

    /** The texts of the dialog's scrolling body, in order. */
    private fun dialogBody(): List<String> = composeRule
        .onAllNodes(inDialogScroll and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }

    private fun assertDialog() = composeRule.onNode(isDialog()).assertExists()

    private fun assertNoDialog() = composeRule.onNode(isDialog()).assertDoesNotExist()

    private fun closeDialog() {
        composeRule.onNode(hasText(string(R.string.common_close_action)) and inDialog).performClick()
        assertNoDialog()
    }

    private fun pressBack() {
        composeRule.runOnIdle {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
    }

    @Test
    fun `full details explain aircraft, flight and position from their headers, never the route`() {
        // The route pushes position below the fold. Collapsed, the sheet takes scrolls down to open itself
        // (rememberSheetOpeningDrag), so performScrollTo would never get there.
        setSheet(details, route = route, expanded = true)

        assertPlainHeader(routeHeader)
        assertHeaderButton(aircraftHeader, explainAircraft)
        assertHeaderButton(flightHeader, explainFlight)
        assertHeaderButton(positionHeader, explainPosition)
    }

    @Test
    fun `no callsign and a blank squawk leave flight data without an explanation`() {
        setSheet(details.copy(callsign = null, squawk = "  "))

        assertPlainHeader(flightHeader)
        composeRule.onAllNodes(clickLabel(explainFlight)).assertCountEquals(0)
    }

    @Test
    fun `a callsign alone explains flight data`() {
        setSheet(details.copy(squawk = null))

        assertHeaderButton(flightHeader, explainFlight)
    }

    @Test
    fun `a squawk alone explains flight data`() {
        setSheet(details.copy(callsign = null))

        assertHeaderButton(flightHeader, explainFlight)
    }

    @Test
    fun `a source type without a raw source leaves position without an explanation`() {
        setSheet(details.copy(source = null))

        node(sourceLabel).assertExists()
        assertPlainHeader(positionHeader)
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)
    }

    @Test
    fun `a blank raw source leaves position without an explanation`() {
        setSheet(details.copy(sourceType = AircraftSourceType.OTHER, source = "  "))

        node(sourceLabel).assertExists()
        assertPlainHeader(positionHeader)
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)
    }

    @Test
    fun `a raw source without a source type leaves position without an explanation`() {
        setSheet(details.copy(sourceType = null))

        assertPlainHeader(positionHeader)
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)
    }

    @Test
    fun `minimal details explain only the hex code`() {
        setSheet(MapAircraftDetails(hex = "4CA2B1"))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(hexLabel, hexExplanation)
        closeDialog()
    }

    @Test
    fun `registration and airframe are explained around the hex code in field order`() {
        setSheet(details.copy(registration = "D-AIBL", icaoType = "A320"))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(
            string(R.string.common_registration_label),
            string(R.string.aircraft_registration_explanation),
            hexLabel,
            hexExplanation,
            string(R.string.common_airframe_label),
            string(R.string.aircraft_airframe_explanation),
        )
    }

    @Test
    fun `only the flags present are explained`() {
        setSheet(details.copy(ladd = true))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(
            hexLabel,
            hexExplanation,
            string(R.string.map_aircraft_details_flag_ladd),
            string(R.string.aircraft_flag_ladd_explanation),
        )
    }

    @Test
    fun `all flags are explained in order, PIA also explains the hex code`() {
        setSheet(details.copy(military = true, ladd = true, pia = true))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(
            hexLabel,
            hexExplanation,
            string(R.string.aircraft_hex_explanation_pia),
            string(R.string.map_aircraft_details_flag_military),
            string(R.string.aircraft_flag_military_explanation),
            string(R.string.map_aircraft_details_flag_ladd),
            string(R.string.aircraft_flag_ladd_explanation),
            string(R.string.map_aircraft_details_flag_pia),
            string(R.string.aircraft_flag_pia_explanation),
        )
    }

    @Test
    fun `a non-ICAO hex code is explained as temporary`() {
        setSheet(details.copy(hex = "~2C1A3F"))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(hexLabel, hexExplanation, string(R.string.aircraft_hex_explanation_non_icao))
    }

    @Test
    fun `a non-ICAO hex code with PIA explains non-ICAO before PIA`() {
        setSheet(details.copy(hex = "~2C1A3F", pia = true))

        openSection(aircraftHeader)

        dialogBody() shouldBe listOf(
            hexLabel,
            hexExplanation,
            string(R.string.aircraft_hex_explanation_non_icao),
            string(R.string.aircraft_hex_explanation_pia),
            string(R.string.map_aircraft_details_flag_pia),
            string(R.string.aircraft_flag_pia_explanation),
        )
    }

    @Test
    fun `flight data explains the callsign, then the squawk with every regional meaning in order`() {
        setSheet()

        openSection(flightHeader)

        dialogBody() shouldBe listOf(callsignLabel, callsignExplanation, squawkLabel, squawkIntro) + squawk1000Lines
        closeDialog()
    }

    @Test
    fun `a worldwide squawk names no region`() {
        setSheet(details.copy(squawk = "7700"))

        openSection(flightHeader)

        dialogBody() shouldBe listOf(
            callsignLabel,
            callsignExplanation,
            squawkLabel,
            squawkIntro,
            "7700: " + string(R.string.aircraft_squawk_meaning_7700),
        )
    }

    @Test
    fun `an unlisted squawk has no known meaning`() {
        setSheet(details.copy(squawk = "1234"))

        openSection(flightHeader)

        dialogBody() shouldBe listOf(
            callsignLabel,
            callsignExplanation,
            squawkLabel,
            squawkIntro,
            "1234: " + string(R.string.aircraft_squawk_meaning_unknown),
        )
    }

    @Test
    fun `position explains ADS-B`() {
        setSheet()

        openSection(positionHeader)

        dialogBody() shouldBe listOf(sourceLabel, sourceIntro, "ADS-B: " + string(R.string.aircraft_source_meaning_adsb))
    }

    @Test
    fun `a TIS-B source shows as other and its explanation names TIS-B`() {
        setSheet(details.copy(sourceType = AircraftSourceType.OTHER, source = "tisb_icao"))

        node(string(R.string.aircraft_source_other_label)).assertExists()
        openSection(positionHeader)

        dialogBody() shouldBe listOf(sourceLabel, sourceIntro, "TIS-B: " + string(R.string.aircraft_source_meaning_tisb))
    }

    @Test
    fun `the explanation scrolls inside the dialog`() {
        setSheet()

        openSection(flightHeader)

        composeRule.onNode(hasText(squawk1000Lines.last()) and inDialogScroll, useUnmergedTree = true).assertExists()
    }

    @Test
    fun `labels offer no click`() {
        setSheet()

        // Not unique, the glance may label its altitude too
        composeRule.onAllNodes(hasText(string(R.string.common_altitude_label)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .shouldNotBeEmpty()
        node(squawkLabel).assertExists()
        node(sourceLabel).assertExists()
        node(callsignLabel).assertExists()
        listOf(squawkLabel, sourceLabel, callsignLabel, string(R.string.common_altitude_label)).forEach { label ->
            composeRule.onAllNodes(hasText(label) and hasClickAction()).assertCountEquals(0)
        }
        composeRule.onAllNodes(clickLabel(explainSquawk)).assertCountEquals(0)
    }

    @Test
    fun `the squawk value searches for the trimmed code`() {
        setSheet(details.copy(squawk = " 7700 "))

        composeRule.onNode(clickLabel(context.getString(R.string.map_aircraft_details_search_squawk_x, "7700")))
            .performScrollTo()
            .assert(isButton)
            .performClick()

        squawkSearches shouldBe listOf("7700")
        assertNoDialog()
    }

    @Test
    fun `the squawk value keeps leading zeros and copies on a long press`() {
        setSheet(details.copy(squawk = "0021"))

        node("0021")
            .assert(clickLabel(context.getString(R.string.map_aircraft_details_search_squawk_x, "0021")))
            .performClick()
            .performTouchInput { longClick() }

        squawkSearches shouldBe listOf("0021")
        copies shouldBe listOf("0021")
    }

    @Test
    fun `the squawk value is plain text without squawk links`() {
        setSheet(details, squawkLinks = false)

        node("1000").assert(hasClickAction().not())
    }

    @Test
    fun `a blank squawk offers no search link`() {
        setSheet(details.copy(squawk = "  "))

        node(squawkLabel).assertExists()
        composeRule.onAllNodes(
            SemanticsMatcher("searches for a squawk") {
                val prefix = context.getString(R.string.map_aircraft_details_search_squawk_x, "")
                it.config.getOrNull(SemanticsActions.OnClick)?.label?.startsWith(prefix) == true
            },
        ).assertCountEquals(0)
    }

    @Test
    fun `the emergency banner explains only the squawk`() {
        setSheet(details = { details.copy(squawk = "7700") }, scrollToDetails = false)

        val banner = context.getString(
            R.string.map_aircraft_details_squawk_banner,
            "7700",
            string(R.string.map_aircraft_details_squawk_7700),
        )
        composeRule.onNode(hasText(banner))
            .assert(clickLabel(explainSquawk))
            .assert(isButton)
            .performClick()

        composeRule.onNode(hasText(squawkLabel) and inDialog).assertExists()
        dialogBody() shouldBe listOf(squawkIntro, "7700: " + string(R.string.aircraft_squawk_meaning_7700))
    }

    @Test
    fun `the open dialog follows the aircraft's values`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(flightHeader)
        current.value = current.value.copy(squawk = "7700")
        dialogBody() shouldBe listOf(
            callsignLabel,
            callsignExplanation,
            squawkLabel,
            squawkIntro,
            "7700: " + string(R.string.aircraft_squawk_meaning_7700),
        )
        closeDialog()

        current.value = current.value.copy(sourceType = AircraftSourceType.OTHER, source = "tisb_icao")
        openSection(positionHeader)
        dialogBody() shouldBe listOf(sourceLabel, sourceIntro, "TIS-B: " + string(R.string.aircraft_source_meaning_tisb))
        current.value = current.value.copy(source = "adsr_icao")
        dialogBody() shouldBe listOf(sourceLabel, sourceIntro, "ADS-R: " + string(R.string.aircraft_source_meaning_adsr))
        closeDialog()

        openSection(aircraftHeader)
        dialogBody() shouldBe listOf(hexLabel, hexExplanation)
        current.value = current.value.copy(pia = true)
        dialogBody() shouldBe listOf(
            hexLabel,
            hexExplanation,
            string(R.string.aircraft_hex_explanation_pia),
            string(R.string.map_aircraft_details_flag_pia),
            string(R.string.aircraft_flag_pia_explanation),
        )
        closeDialog()
    }

    @Test
    fun `flight data stays open while only the squawk goes away`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(flightHeader)
        current.value = current.value.copy(squawk = null)

        assertDialog()
        dialogBody() shouldBe listOf(callsignLabel, callsignExplanation)
    }

    @Test
    fun `flight data stays open while only the callsign goes away`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(flightHeader)
        current.value = current.value.copy(callsign = null)

        assertDialog()
        dialogBody() shouldBe listOf(squawkLabel, squawkIntro) + squawk1000Lines
    }

    @Test
    fun `flight data closes for good once callsign and squawk are gone`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(flightHeader)
        current.value = current.value.copy(callsign = null)
        assertDialog()

        current.value = current.value.copy(squawk = null)
        assertNoDialog()
        composeRule.onAllNodes(clickLabel(explainFlight)).assertCountEquals(0)

        current.value = current.value.copy(callsign = "RYR1234", squawk = "1000")
        composeRule.waitForIdle()
        assertNoDialog()
    }

    @Test
    fun `a source that goes blank closes the dialog for good`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(positionHeader)

        current.value = current.value.copy(source = "")
        assertNoDialog()
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)

        current.value = current.value.copy(source = "  ")
        assertNoDialog()
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)

        current.value = current.value.copy(source = "adsb_icao")
        composeRule.waitForIdle()
        assertNoDialog()
    }

    @Test
    fun `a source type that goes away closes the dialog for good`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(positionHeader)

        current.value = current.value.copy(sourceType = null)
        assertNoDialog()
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(0)

        current.value = current.value.copy(sourceType = AircraftSourceType.ADSB)
        composeRule.waitForIdle()
        assertNoDialog()
        composeRule.onAllNodes(clickLabel(explainPosition)).assertCountEquals(1)
    }

    @Test
    fun `a squawk that goes away closes the banner's dialog for good`() {
        val current = mutableStateOf(details.copy(squawk = "7700"))
        setSheet(details = { current.value }, scrollToDetails = false)

        composeRule.onNode(clickLabel(explainSquawk)).performClick()
        assertDialog()

        current.value = current.value.copy(squawk = null)
        assertNoDialog()

        current.value = current.value.copy(squawk = "7700")
        composeRule.waitForIdle()
        assertNoDialog()
    }

    @Test
    fun `another aircraft closes the dialog`() {
        val current = mutableStateOf(details)
        setSheet(details = { current.value })

        openSection(aircraftHeader)

        current.value = current.value.copy(hex = "3C6444")

        assertNoDialog()
    }

    @Test
    fun `back closes the dialog`() {
        setSheet()

        openSection(flightHeader)

        pressBack()

        assertNoDialog()
    }
}

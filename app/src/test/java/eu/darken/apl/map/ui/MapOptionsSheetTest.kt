package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.MapLabelField
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.ui.NativeMapViewModel.OverlayOption
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetInfo
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetLegendItem
import eu.darken.apl.map.ui.NativeMapViewModel.WindInfo
import eu.darken.apl.map.ui.NativeMapViewModel.WindLevelOption
import eu.darken.apl.server.api.OverlayDto
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest

class MapOptionsSheetTest : BaseComposeTest() {

    private val toggled = mutableListOf<MapLabelField>()
    private val toggledOverlays = mutableListOf<String>()
    private var upgradeClicks = 0
    private var predictedPathToggles = 0
    private var dismissals = 0
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun setSheet(
        toggles: NativeMapViewModel.Toggles,
        overlays: List<OverlayOption> = emptyList(),
        legendWind: WindInfo? = null,
        legendSigmets: SigmetInfo? = null,
    ) = composeRule.setContent {
        PreviewWrapper {
            MapOptionsSheet(
                toggles = toggles,
                overlays = overlays,
                legendWind = legendWind,
                legendSigmets = legendSigmets,
                onToggleLabelField = { toggled.add(it) },
                onToggleAllTracks = {},
                onTogglePredictedPath = { predictedPathToggles++ },
                onToggleMilitaryHighlight = {},
                onToggleWatchHighlight = {},
                onToggleOverlay = { toggledOverlays.add(it) },
                onUpgrade = { upgradeClicks++ },
                onToggleMultiSelect = {},
                onOpenWebsite = {},
                onResetMap = {},
                onDismiss = { dismissals++ },
            )
        }
    }

    /** A locked row is a plain button, not a switch. */
    private fun lockedRow(tag: String) = composeRule.onNode(
        hasTestTag(tag) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
            SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState),
    )

    private fun fieldSwitch(field: MapLabelField) =
        composeRule.onNode(isToggleable() and hasTestTag(labelFieldTag(field)))

    @Test
    fun `there is no show labels switch`() {
        setSheet(NativeMapViewModel.Toggles())

        composeRule.onNodeWithText("Labels").assertExists()
        composeRule.onNodeWithText("Show labels").assertDoesNotExist()
    }

    private val allPro = MapLabelField.entries.filter { it.isPro }.toSet()

    @Test
    fun `with all fields off every field can be switched on`() {
        setSheet(NativeMapViewModel.Toggles(labelFields = MapLabelFields(), labelFieldAccess = allPro))

        MapLabelField.entries.forEach { fieldSwitch(it).assertIsOff().assertIsEnabled() }
    }

    @Test
    fun `the only enabled field can be switched off`() {
        setSheet(NativeMapViewModel.Toggles(labelFields = MapLabelFields(callsign = true)))

        fieldSwitch(MapLabelField.CALLSIGN).assertIsOn().assertIsEnabled()
        fieldSwitch(MapLabelField.TYPE).assertIsEnabled()
        fieldSwitch(MapLabelField.ALTITUDE).assertIsEnabled()
        fieldSwitch(MapLabelField.SPEED).assertIsEnabled()
    }

    @Test
    fun `tapping a field toggles it`() {
        setSheet(NativeMapViewModel.Toggles())

        // Injected touches don't reach rows inside the sheet's dialog window under Robolectric.
        // OnClick runs the row's own click handler, the one a tap triggers.
        composeRule.onNodeWithText("Altitude").performSemanticsAction(SemanticsActions.OnClick)

        toggled shouldBe listOf(MapLabelField.ALTITUDE)
    }

    @Test
    fun `without the server's list the Pro fields are not offered`() {
        setSheet(NativeMapViewModel.Toggles(labelFields = MapLabelFields(flag = true, registration = true, airline = true)))

        listOf(MapLabelField.FLAG, MapLabelField.REGISTRATION, MapLabelField.AIRLINE).forEach {
            composeRule.onNodeWithTag(labelFieldTag(it)).assertDoesNotExist()
        }
        composeRule.onNodeWithText("Country flag").assertDoesNotExist()
        fieldSwitch(MapLabelField.CALLSIGN).assertIsOff().assertIsEnabled()
    }

    @Test
    fun `Pro fields missing from the list that are still on turn off, the others open the upgrade`() {
        setSheet(
            NativeMapViewModel.Toggles(
                labelFields = MapLabelFields(flag = true, registration = true, airline = false),
                labelFieldAccess = setOf(MapLabelField.FLAG),
            ),
        )

        fieldSwitch(MapLabelField.FLAG).assertIsOn()
        fieldSwitch(MapLabelField.REGISTRATION).assertIsOn().performSemanticsAction(SemanticsActions.OnClick)
        lockedRow(labelFieldTag(MapLabelField.AIRLINE)).performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 1
        toggled shouldBe listOf(MapLabelField.REGISTRATION)
    }

    @Test
    fun `Pro fields missing from the list and off open the upgrade`() {
        setSheet(NativeMapViewModel.Toggles(labelFieldAccess = setOf(MapLabelField.FLAG)))

        lockedRow(labelFieldTag(MapLabelField.REGISTRATION)).performSemanticsAction(SemanticsActions.OnClick)
        lockedRow(labelFieldTag(MapLabelField.AIRLINE)).performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 2
        toggled shouldBe emptyList()
    }

    @Test
    fun `a Pro field in the list toggles`() {
        setSheet(NativeMapViewModel.Toggles(labelFieldAccess = setOf(MapLabelField.FLAG)))

        fieldSwitch(MapLabelField.FLAG).assertIsOff().assertIsEnabled()
        composeRule.onNodeWithText("Country flag").performSemanticsAction(SemanticsActions.OnClick)

        toggled shouldBe listOf(MapLabelField.FLAG)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `the sheet has no filters`() {
        setSheet(NativeMapViewModel.Toggles())

        composeRule.onNodeWithText("Filter").assertDoesNotExist()
        composeRule.onNodeWithText("Military").assertDoesNotExist()
        composeRule.onNodeWithText("Category").assertDoesNotExist()
        composeRule.onNodeWithText("Selected & pinned").assertDoesNotExist()
    }

    private fun predictedPathSwitch() =
        composeRule.onNode(isToggleable() and hasTestTag(PREDICTED_PATH_TAG))

    @Test
    fun `a locked predicted path that is off opens the upgrade`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = false, predictedPathLocked = true))

        lockedRow(PREDICTED_PATH_TAG).performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 1
        predictedPathToggles shouldBe 0
    }

    @Test
    fun `a locked predicted path that is still on shows on and turns off`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = true, predictedPathLocked = true))

        predictedPathSwitch().assertIsOn().performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 0
        predictedPathToggles shouldBe 1
    }

    @Test
    fun `an unlocked predicted path toggles and shows the stored choice`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = true, predictedPathLocked = false))

        predictedPathSwitch().assertIsOn().assertIsEnabled()
        composeRule.onNodeWithText("Predict flight path").performSemanticsAction(SemanticsActions.OnClick)

        predictedPathToggles shouldBe 1
        upgradeClicks shouldBe 0
    }

    @Test
    fun `an unlocked predicted path that is off shows off`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = false, predictedPathLocked = false))

        predictedPathSwitch().assertIsOff().assertIsEnabled()
    }

    private fun openLegend() =
        composeRule.onNodeWithText("Map legend").performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun `the legend row opens the legend`() {
        setSheet(NativeMapViewModel.Toggles())

        composeRule.onNodeWithText("What the colours and symbols mean").assertExists()
        composeRule.onNodeWithText("Altitude colours").assertDoesNotExist()

        openLegend()

        composeRule.onNodeWithText("Altitude colours").assertExists()
    }

    @Test
    fun `closing the legend returns to the sheet`() {
        setSheet(NativeMapViewModel.Toggles())
        openLegend()

        composeRule.onNodeWithText("Close").performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithText("Altitude colours").assertDoesNotExist()
        composeRule.onNodeWithText("Map legend").assertExists()
        dismissals shouldBe 0
    }

    @Test
    fun `the legend follows the highlight switches`() {
        setSheet(NativeMapViewModel.Toggles(militaryHighlight = false, watchHighlight = true))
        openLegend()

        composeRule.onNodeWithText("Highlight military is off").assertExists()
        composeRule.onNodeWithText("Highlight watched is off").assertDoesNotExist()
    }

    @Test
    fun `the legend shows predicted paths off while the switch is locked`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = true, predictedPathLocked = true))
        openLegend()

        composeRule.onNodeWithText("Predict flight path is off").assertExists()
    }

    @Test
    fun `the legend shows predicted paths off while the switch is off`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = false, predictedPathLocked = false))
        openLegend()

        composeRule.onNodeWithText("Predict flight path is off").assertExists()
    }

    @Test
    fun `the legend shows predicted paths on while the unlocked switch is on`() {
        setSheet(NativeMapViewModel.Toggles(predictedPath = true, predictedPathLocked = false))
        openLegend()

        composeRule.onNodeWithText("Predicted path").assertExists()
        composeRule.onNodeWithText("Predict flight path is off").assertDoesNotExist()
    }

    @Test
    fun `without wind passed for the legend it has no wind entry`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_WIND, checked = true)), legendWind = null)
        openLegend()

        composeRule.onNodeWithText("Altitude colours").assertExists()
        composeRule.onNodeWithTag(MAP_LEGEND_WIND_TAG).assertDoesNotExist()
    }

    @Test
    fun `wind passed for the legend gets its wind entry`() {
        setSheet(
            NativeMapViewModel.Toggles(),
            listOf(overlay(OverlayDto.ID_WIND, checked = true)),
            legendWind = WindInfo(
                levels = listOf(WindLevelOption(id = "fl340", title = "FL340")),
                defaultLevel = "fl340",
                validTime = 1_794_225_600_000L,
                bands = emptyList(),
            ),
        )
        openLegend()

        composeRule.onNodeWithTag(MAP_LEGEND_WIND_TAG).assertExists()
    }

    @Test
    fun `without SIGMETs passed for the legend it has no SIGMETs entry`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_SIGMETS, checked = true)), legendSigmets = null)
        openLegend()

        composeRule.onNodeWithText("Altitude colours").assertExists()
        composeRule.onNodeWithTag(MAP_LEGEND_SIGMETS_TAG).assertDoesNotExist()
    }

    @Test
    fun `SIGMETs passed for the legend get their SIGMETs entry`() {
        setSheet(
            NativeMapViewModel.Toggles(),
            listOf(overlay(OverlayDto.ID_SIGMETS, checked = true)),
            legendSigmets = SigmetInfo(
                fillOpacity = 0.2,
                items = listOf(SigmetLegendItem(id = "ts", title = "Thunderstorm", color = "#e53935")),
            ),
        )
        openLegend()

        composeRule.onNodeWithTag(MAP_LEGEND_SIGMETS_TAG).assertExists()
    }

    private fun overlay(
        id: String,
        title: String = id,
        checked: Boolean = false,
        locked: Boolean = false,
        available: Boolean = true,
    ) = OverlayOption(
        id = id,
        title = title,
        checked = checked,
        locked = locked,
        available = available,
    )

    private fun overlayRow(id: String) = composeRule.onNodeWithTag(overlayTag(id))

    private fun overlaySwitch(id: String) =
        composeRule.onNode(isToggleable() and hasTestTag(overlayTag(id)))

    @Test
    fun `without overlays there is no overlay section`() {
        setSheet(NativeMapViewModel.Toggles())

        composeRule.onNodeWithText("Overlays").assertDoesNotExist()
    }

    @Test
    fun `the overlay section notes limited coverage once instead of per overlay`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_RADAR), overlay(OverlayDto.ID_AIRSPACE)))

        composeRule.onNodeWithText("Not available everywhere. Coverage grows over time.").assertExists()
        composeRule.onNodeWithText("Covers", substring = true).assertDoesNotExist()
    }

    @Test
    fun `tapping a locked overlay opens the upgrade instead of switching it`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_RADAR, locked = true)))

        lockedRow(overlayTag(OverlayDto.ID_RADAR)).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 1
        toggledOverlays shouldBe emptyList()
    }

    @Test
    fun `a free tier switches airspace while the locked overlays open the upgrade`() {
        setSheet(
            NativeMapViewModel.Toggles(),
            listOf(
                overlay(OverlayDto.ID_RADAR, locked = true),
                overlay(OverlayDto.ID_AIRSPACE),
                overlay(OverlayDto.ID_MILITARY, locked = true),
            ),
        )

        overlayRow(OverlayDto.ID_AIRSPACE).performSemanticsAction(SemanticsActions.OnClick)
        overlayRow(OverlayDto.ID_MILITARY).performSemanticsAction(SemanticsActions.OnClick)

        toggledOverlays shouldBe listOf(OverlayDto.ID_AIRSPACE)
        upgradeClicks shouldBe 1
    }

    @Test
    fun `an overlay without data can not be switched`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_RESTRICTIONS, checked = true, available = false)))

        overlaySwitch(OverlayDto.ID_RESTRICTIONS).assertIsNotEnabled()
        composeRule.onNodeWithText("No data right now", substring = true).assertExists()

        toggledOverlays shouldBe emptyList()
        upgradeClicks shouldBe 0
    }

    @Test
    fun `tapping an available overlay switches it`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_MILITARY)))

        overlayRow(OverlayDto.ID_MILITARY).performSemanticsAction(SemanticsActions.OnClick)

        toggledOverlays shouldBe listOf(OverlayDto.ID_MILITARY)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `the SIGMETs overlay shows its translated title and summary instead of the catalog title`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_SIGMETS, title = "Catalog SIGMET title")))

        composeRule.onNodeWithText(context.getString(R.string.map_overlay_sigmets_title)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.map_overlay_sigmets_summary)).assertExists()
        composeRule.onNodeWithText("Catalog SIGMET title").assertDoesNotExist()
    }

    @Test
    fun `a locked SIGMETs overlay that is still on turns off instead of opening the upgrade`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay(OverlayDto.ID_SIGMETS, checked = true, locked = true)))

        composeRule.onNode(
            hasText("Requires upgrade, PRO") and hasAnyAncestor(hasTestTag(overlayTag(OverlayDto.ID_SIGMETS))),
            useUnmergedTree = true,
        ).assertExists()
        // Still on: it stays a switch, so it can be turned off
        overlaySwitch(OverlayDto.ID_SIGMETS).assertIsOn().performSemanticsAction(SemanticsActions.OnClick)

        upgradeClicks shouldBe 0
        toggledOverlays shouldBe listOf(OverlayDto.ID_SIGMETS)
    }

    @Test
    fun `an overlay the app doesn't know shows the server's title`() {
        setSheet(NativeMapViewModel.Toggles(), listOf(overlay("volcanic_ash", title = "Volcanic ash")))

        composeRule.onNodeWithText("Volcanic ash").assertExists()
    }
}

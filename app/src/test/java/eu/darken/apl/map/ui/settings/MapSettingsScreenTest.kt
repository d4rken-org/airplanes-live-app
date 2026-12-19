package eu.darken.apl.map.ui.settings

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizeSteps
import eu.darken.apl.map.ui.RadarOpacitySteps
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest

class MapSettingsScreenTest : BaseComposeTest() {

    private var upgradeClicks = 0
    private val reportedStyles = mutableListOf<NativeMapStyle>()
    private val reportedTextScales = mutableListOf<Float>()
    private val reportedIconScales = mutableListOf<Float>()
    private val reportedRadarOpacities = mutableListOf<Float>()
    private val previewRadarOpacities = mutableListOf<Float>()

    private fun setScreen(
        isUpgraded: Boolean = false,
        style: NativeMapStyle = NativeMapStyle.AUTO,
    ) = composeRule.setContent {
        PreviewWrapper {
            MapSettingsScreen(
                state = MapSettingsViewModel.State(
                    nativeMapStyle = style,
                    isRestoreLastViewEnabled = false,
                    isUpgraded = isUpgraded,
                    textScaleStep = MapSizeSteps.defaultIndex,
                    iconScaleStep = MapSizeSteps.defaultIndex,
                    radarOpacityStep = RadarOpacitySteps.defaultIndex,
                ),
                onBack = {},
                onSetNativeMapStyle = { reportedStyles += it },
                onToggleRestoreLastView = {},
                onUpgrade = { upgradeClicks++ },
                onSetTextScale = { reportedTextScales += it },
                onSetIconScale = { reportedIconScales += it },
                onSetRadarOpacity = { reportedRadarOpacities += it },
                preview = { _, _, radar -> previewRadarOpacities += radar },
            )
        }
    }

    private fun slider(title: String) = composeRule.onNode(
        hasContentDescription(title) and SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    )

    private fun openStyleDialog() {
        composeRule.onNodeWithText("Map style").performClick()
    }

    private fun inDialog(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private val proChip = hasText("Requires upgrade, PRO")

    private fun chipsInDialog() = composeRule.onAllNodes(proChip and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    @Test
    fun `not upgraded, a fixed style opens the upgrade screen and reports no style`() {
        setScreen(isUpgraded = false)

        openStyleDialog()
        chipsInDialog().assertCountEquals(5)
        inDialog("OpenFreeMap Liberty").performScrollTo().performClick()

        upgradeClicks shouldBe 1
        reportedStyles shouldBe emptyList()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `not upgraded, an upgrade chip opens the upgrade screen and reports no style`() {
        setScreen(isUpgraded = false)

        openStyleDialog()
        chipsInDialog()[0].performScrollTo().performClick()

        upgradeClicks shouldBe 1
        reportedStyles shouldBe emptyList()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `not upgraded, automatic is reported`() {
        setScreen(isUpgraded = false, style = NativeMapStyle.LIBERTY)

        openStyleDialog()
        inDialog("Automatic (light or dark)").performScrollTo().performClick()

        reportedStyles shouldBe listOf(NativeMapStyle.AUTO)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `a locked style shown as selected, while Pro isn't known, opens the upgrade`() {
        setScreen(isUpgraded = false, style = NativeMapStyle.LIBERTY)

        openStyleDialog()
        inDialog("OpenFreeMap Liberty").performScrollTo().performClick()

        upgradeClicks shouldBe 1
        reportedStyles shouldBe emptyList()
    }

    @Test
    fun `the selected style closes the dialog without storing it, so a stored Pro style is kept`() {
        setScreen(isUpgraded = false)

        openStyleDialog()
        inDialog("Automatic (light or dark)").performScrollTo().performClick()

        reportedStyles shouldBe emptyList()
        upgradeClicks shouldBe 0
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `upgraded, fixed styles carry no chip and are reported`() {
        setScreen(isUpgraded = true)

        openStyleDialog()
        chipsInDialog().assertCountEquals(0)
        inDialog("OpenFreeMap Liberty").performScrollTo().performClick()

        reportedStyles shouldBe listOf(NativeMapStyle.LIBERTY)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `not upgraded, a tap on a fixed style's radio opens the upgrade screen and reports no style`() {
        setScreen(isUpgraded = false)

        openStyleDialog()
        inDialog("OpenFreeMap Liberty").performScrollTo().performTouchInput {
            // The radio sits at the row's start and is 24dp wide
            click(Offset(12.dp.toPx(), centerY))
        }

        upgradeClicks shouldBe 1
        reportedStyles shouldBe emptyList()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = TALL)
    fun `both sizes show 100 percent by default`() {
        setScreen()

        composeRule.onAllNodesWithText("100%").assertCountEquals(2)
    }

    @Test
    @Config(qualifiers = TALL)
    fun `moving the text slider to 125 percent reports exactly 1_25`() {
        setScreen()

        slider("Map text size").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }

        reportedTextScales shouldBe listOf(1.25f)
        reportedIconScales shouldBe emptyList()
        composeRule.onNodeWithText("125%").assertExists()
    }

    @Test
    @Config(qualifiers = TALL)
    fun `moving the icon slider to 110 percent reports exactly 1_1`() {
        setScreen()

        slider("Map icon size").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }

        reportedIconScales shouldBe listOf(1.1f)
        reportedTextScales shouldBe emptyList()
        composeRule.onNodeWithText("110%").assertExists()
    }

    @Test
    @Config(qualifiers = TALL)
    fun `the radar opacity shows 70 percent by default`() {
        setScreen()

        composeRule.onNodeWithText("70%").performScrollTo().assertExists()
    }

    @Test
    @Config(qualifiers = TALL)
    fun `not upgraded, the radar slider is enabled and carries no chip`() {
        setScreen(isUpgraded = false)

        slider(RADAR_TITLE).performScrollTo().assertIsEnabled()
        composeRule.onAllNodes(proChip, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = TALL)
    fun `a held radar drag updates the preview and reports once on release`() {
        setScreen(isUpgraded = false)
        val target = RadarOpacitySteps.factors[RadarOpacitySteps.lastIndex]

        slider(RADAR_TITLE).performScrollTo().performTouchInput {
            down(center)
            // Past the end, the slider stops at its last step
            moveTo(Offset(width * 2f, centerY))
        }
        composeRule.waitForIdle()

        previewRadarOpacities.last() shouldBe target
        reportedRadarOpacities shouldBe emptyList()

        slider(RADAR_TITLE).performTouchInput { up() }
        composeRule.waitForIdle()

        reportedRadarOpacities shouldBe listOf(target)
        reportedTextScales shouldBe emptyList()
        reportedIconScales shouldBe emptyList()
    }

    companion object {
        private const val RADAR_TITLE = "Rain radar opacity"

        // Tall enough that the list composes all slider rows
        private const val TALL = "h800dp"
    }
}

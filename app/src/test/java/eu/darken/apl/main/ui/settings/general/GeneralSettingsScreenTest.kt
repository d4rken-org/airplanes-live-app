package eu.darken.apl.main.ui.settings.general

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.theming.ThemeColor
import eu.darken.apl.common.theming.ThemeMode
import eu.darken.apl.common.theming.ThemePalette
import eu.darken.apl.common.theming.ThemeStyle
import eu.darken.apl.main.core.BackgroundSyncLevel
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest

class GeneralSettingsScreenTest : BaseComposeTest() {

    private var upgradeClicks = 0
    private val reportedLevels = mutableListOf<BackgroundSyncLevel>()
    private val reportedModes = mutableListOf<ThemeMode>()

    private fun setScreen(
        isUpgraded: Boolean,
        isUpgradeSettled: Boolean = true,
        themeMode: ThemeMode = ThemeMode.SYSTEM,
        themeStyle: ThemeStyle = ThemeStyle.DEFAULT,
        backgroundSyncLevel: BackgroundSyncLevel = BackgroundSyncLevel.BALANCED,
    ) = composeRule.setContent {
        PreviewWrapper {
            GeneralSettingsScreen(
                state = GeneralSettingsViewModel.State(
                    themeMode = themeMode,
                    themeStyle = themeStyle,
                    themeColor = ThemeColor.BLUE,
                    customSeed = null,
                    customPalette = ThemePalette.TONAL_SPOT,
                    isUpdateCheckEnabled = false,
                    isUpdateCheckSupported = false,
                    isUpgraded = isUpgraded,
                    isUpgradeSettled = isUpgradeSettled,
                    isDebugBuild = false,
                    isFakeUpgradeEnabled = false,
                    backgroundSyncLevel = backgroundSyncLevel,
                ),
                onBack = {},
                onThemeModeChange = { reportedModes += it },
                onThemeStyleChange = {},
                onThemeColorChange = { _, _ -> },
                onCustomThemeApply = { _, _, _ -> },
                onUpgrade = { upgradeClicks++ },
                onToggleUpdateCheck = {},
                onToggleFakeUpgrade = {},
                onBackgroundSyncLevelChange = { reportedLevels += it },
            )
        }
    }

    @Test
    fun `theme rows open the upgrade screen when not upgraded`() {
        setScreen(isUpgraded = false)

        composeRule.onAllNodes(proChip, useUnmergedTree = true).assertCountEquals(3)

        composeRule.onNodeWithText("Theme mode").performClick()
        composeRule.onNodeWithText("Dark").assertDoesNotExist()
        composeRule.onNodeWithText("Theme style").performClick()
        composeRule.onNodeWithText("Theme color").performClick()
        composeRule.onNodeWithText("AMOLED").assertDoesNotExist()

        upgradeClicks shouldBe 3
    }

    @Test
    fun `without Pro a theme mode left on a Pro choice goes back to the default instead of the upgrade`() {
        setScreen(isUpgraded = false, themeMode = ThemeMode.DARK)

        composeRule.onNodeWithText("Theme mode").performClick()

        reportedModes shouldBe listOf(ThemeMode.SYSTEM)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `while Pro isn't known yet a theme mode on a Pro choice is kept and the row opens the upgrade`() {
        setScreen(isUpgraded = false, isUpgradeSettled = false, themeMode = ThemeMode.DARK)

        composeRule.onNodeWithText("Theme mode").performClick()

        reportedModes shouldBe emptyList()
        upgradeClicks shouldBe 1
    }

    @Test
    fun `theme rows open their pickers when upgraded`() {
        setScreen(isUpgraded = true)

        composeRule.onAllNodes(proChip, useUnmergedTree = true).assertCountEquals(0)

        composeRule.onNodeWithText("Theme mode").performClick()
        composeRule.onNodeWithText("Dark").assertExists()

        upgradeClicks shouldBe 0
    }

    @Test
    @Config(sdk = [34])
    fun `color row disabled by Material You carries no upgrade chip`() {
        setScreen(isUpgraded = false, themeStyle = ThemeStyle.MATERIAL_YOU)

        composeRule.onAllNodes(proChip, useUnmergedTree = true).assertCountEquals(2)

        composeRule.onNodeWithText("Theme color").performClick()

        upgradeClicks shouldBe 0
    }

    private fun backgroundSyncRow(): SemanticsNodeInteraction {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Background sync"))
        return composeRule.onNodeWithText("Background sync")
    }

    private val proChip = hasText("Requires upgrade, PRO")

    private fun inDialog(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun `background sync shows the level in effect`() {
        setScreen(isUpgraded = false, backgroundSyncLevel = BackgroundSyncLevel.SLOW)

        backgroundSyncRow().assert(hasText("Slow"))
    }

    @Test
    fun `background sync dialog lists the levels with their descriptions`() {
        setScreen(isUpgraded = true)

        backgroundSyncRow().performClick()

        inDialog("Fast").assertExists()
        inDialog("About every 15 minutes. Uses more battery.").assertExists()
        inDialog("Balanced").assertExists()
        inDialog("About every hour.").assertExists()
        inDialog("Slow").assertExists()
        inDialog("About every 6 hours. Saves battery, but alerts arrive late.").assertExists()
    }

    @Test
    fun `not upgraded, the fast chip opens the upgrade screen and reports no level`() {
        setScreen(isUpgraded = false)

        backgroundSyncRow().performClick()
        composeRule.onNode(proChip and hasAnyAncestor(isDialog())).performClick()

        upgradeClicks shouldBe 1
        reportedLevels shouldBe emptyList()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `not upgraded, a tap on the fast radio opens the upgrade screen and reports no level`() {
        setScreen(isUpgraded = false)

        backgroundSyncRow().performClick()
        inDialog("Fast").performTouchInput {
            // The radio sits at the row's start and is 24dp wide
            click(Offset(12.dp.toPx(), centerY))
        }

        upgradeClicks shouldBe 1
        reportedLevels shouldBe emptyList()
    }

    @Test
    fun `not upgraded, the fast option opens the upgrade screen and reports no level`() {
        setScreen(isUpgraded = false)

        backgroundSyncRow().performClick()
        inDialog("Fast").performClick()

        upgradeClicks shouldBe 1
        reportedLevels shouldBe emptyList()
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `upgraded, fast carries no chip and is reported`() {
        setScreen(isUpgraded = true)

        backgroundSyncRow().performClick()
        composeRule.onNode(proChip and hasAnyAncestor(isDialog())).assertDoesNotExist()
        inDialog("Fast").performClick()

        reportedLevels shouldBe listOf(BackgroundSyncLevel.FAST)
        upgradeClicks shouldBe 0
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `picking slow reports slow`() {
        setScreen(isUpgraded = false)

        backgroundSyncRow().performClick()
        inDialog("Slow").performClick()

        reportedLevels shouldBe listOf(BackgroundSyncLevel.SLOW)
        upgradeClicks shouldBe 0
    }

    @Test
    fun `slow stays reachable by scrolling the dialog`() {
        setScreen(isUpgraded = false)

        backgroundSyncRow().performClick()
        inDialog("Slow").performScrollTo().performClick()

        reportedLevels shouldBe listOf(BackgroundSyncLevel.SLOW)
    }
}

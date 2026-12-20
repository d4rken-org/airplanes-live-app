package eu.darken.apl.common.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Notifications
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import eu.darken.apl.common.compose.PreviewWrapper
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelper.BaseComposeTest

class SettingsSwitchItemTest : BaseComposeTest() {

    private val changes = mutableListOf<Boolean>()
    private var upgradeClicks = 0

    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
    private val buttonRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val proChip = hasText("Requires upgrade, PRO")

    private fun setContent(
        checked: Boolean,
        enabled: Boolean = true,
        requiresUpgrade: Boolean = false,
        withUpgrade: Boolean = true,
    ) {
        composeRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    title = "Problem alerts",
                    summary = "Notify when a receiver stops feeding",
                    checked = checked,
                    icon = Icons.TwoTone.Notifications,
                    enabled = enabled,
                    requiresUpgrade = requiresUpgrade,
                    onUpgrade = if (withUpgrade) ({ upgradeClicks++ }) else null,
                    onCheckedChange = { changes += it },
                )
            }
        }
    }

    @Test
    fun `tapping an off row turns it on once`() {
        setContent(checked = false)

        composeRule.onNode(isToggleable()).assertIsOff().performClick()

        composeRule.runOnIdle { changes shouldBe listOf(true) }
    }

    @Test
    fun `tapping an on row turns it off once`() {
        setContent(checked = true)

        composeRule.onNode(isToggleable()).assertIsOn().performClick()

        composeRule.runOnIdle { changes shouldBe listOf(false) }
    }

    @Test
    fun `tapping the summary toggles the row`() {
        setContent(checked = false)

        composeRule.onNodeWithText("Notify when a receiver stops feeding", useUnmergedTree = true).performClick()

        composeRule.runOnIdle { changes shouldBe listOf(true) }
    }

    @Test
    fun `the whole row is the single switch`() {
        setContent(checked = true)

        composeRule.onAllNodes(isToggleable()).assertCountEquals(1)
        composeRule.onNode(
            isToggleable() and switchRole and hasText("Problem alerts") and hasText("Notify when a receiver stops feeding"),
        ).assertExists()
    }

    @Test
    fun `a disabled row ignores taps`() {
        setContent(checked = false, enabled = false)

        composeRule.onNode(isToggleable())
            .assertIsNotEnabled()
            .performTouchInput { click() }

        composeRule.runOnIdle { changes.shouldBeEmpty() }
    }

    @Test
    fun `a locked row that is off is a plain button that opens the upgrade`() {
        setContent(checked = false, requiresUpgrade = true)

        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeRule.onNode(buttonRole and hasText("Problem alerts") and hasText("Notify when a receiver stops feeding"))
            .assert(proChip)
            .performClick()

        composeRule.runOnIdle {
            upgradeClicks shouldBe 1
            changes.shouldBeEmpty()
        }
    }

    @Test
    @Config(fontScale = 2f)
    fun `at a large font the chip is a star that still announces the upgrade`() {
        setContent(checked = false, requiresUpgrade = true)

        // The pill is about three times as wide as tall, the lone star square
        val star = composeRule.onNode(proChip, useUnmergedTree = true).fetchSemanticsNode().size
        star.width shouldBe star.height
        composeRule.onNode(buttonRole and proChip).performClick()

        composeRule.runOnIdle {
            upgradeClicks shouldBe 1
            changes.shouldBeEmpty()
        }
    }

    @Test
    fun `a locked row never switches, also without an upgrade to open`() {
        setContent(checked = true, requiresUpgrade = true, withUpgrade = false)

        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeRule.onNodeWithText("Problem alerts", useUnmergedTree = true).performClick()

        composeRule.runOnIdle { changes.shouldBeEmpty() }
    }

    @Test
    fun `a locked row that shows on is still a button that opens the upgrade`() {
        setContent(checked = true, requiresUpgrade = true)

        composeRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeRule.onNode(buttonRole and proChip).performClick()

        composeRule.runOnIdle {
            upgradeClicks shouldBe 1
            changes.shouldBeEmpty()
        }
    }

    @Test
    fun `a locked row reads its title, then the upgrade note, then its description`() {
        setContent(checked = false, requiresUpgrade = true)

        val texts = composeRule.onNode(buttonRole).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        texts shouldBe listOf("Problem alerts", "Requires upgrade, PRO", "Notify when a receiver stops feeding")
    }

    @Test
    fun `a locked row says the state it is in, also when that is on`() {
        setContent(checked = true, requiresUpgrade = true)
        composeRule.onNode(buttonRole).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
    }

    @Test
    fun `a locked row that is off says off`() {
        setContent(checked = false, requiresUpgrade = true)
        composeRule.onNode(buttonRole).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
    }

    @Test
    fun `an unlocked row leaves its state to the switch`() {
        setContent(checked = true)
        composeRule.onNode(switchRole).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }
}

package eu.darken.apl.common.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Palette
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import eu.darken.apl.common.compose.PreviewWrapper
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import org.junit.Test
import testhelper.BaseComposeTest

class SettingsBaseItemTest : BaseComposeTest() {

    private fun setRow(
        showValueArrow: Boolean = true,
        enabled: Boolean = true,
        requiresUpgrade: Boolean = false,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                SettingsBaseItem(
                    title = "Theme mode",
                    summary = "Light, dark, or follow the system",
                    icon = Icons.TwoTone.Palette,
                    value = "Dark",
                    showValueArrow = showValueArrow,
                    enabled = enabled,
                    requiresUpgrade = requiresUpgrade,
                    onUpgrade = {},
                    onClick = {},
                )
            }
        }
    }

    private fun node(text: String): SemanticsNode =
        composeRule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()

    private val SemanticsNode.top get() = positionInRoot.y
    private val SemanticsNode.bottom get() = positionInRoot.y + size.height
    private val SemanticsNode.centerX get() = positionInRoot.x + size.width / 2f

    private fun arrow() = composeRule.onNodeWithTag(SETTINGS_VALUE_ARROW_TAG, useUnmergedTree = true)

    @Test
    fun `the value sits below the description at the end edge`() {
        setRow()

        val description = node("Light, dark, or follow the system")
        val value = node("Dark")
        val rootWidth = composeRule.onRoot().fetchSemanticsNode().size.width.toFloat()

        value.top shouldBeGreaterThan description.bottom - 1f
        value.centerX shouldBeGreaterThan rootWidth / 2f
        arrow().assertExists()
    }

    @Test
    fun `right to left puts the value at the start edge`() {
        setRow(layoutDirection = LayoutDirection.Rtl)

        val rootWidth = composeRule.onRoot().fetchSemanticsNode().size.width.toFloat()
        node("Dark").centerX shouldBeLessThan rootWidth / 2f
    }

    @Test
    fun `no arrow on a disabled row`() {
        setRow(enabled = false)
        arrow().assertDoesNotExist()
    }

    @Test
    fun `no arrow on a locked row`() {
        setRow(requiresUpgrade = true)
        arrow().assertDoesNotExist()
    }

    @Test
    fun `no arrow on a value that isn't picked`() {
        setRow(showValueArrow = false)
        arrow().assertDoesNotExist()
    }
}

package eu.darken.apl.map.ui.settings

import android.content.Context
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizeSteps
import eu.darken.apl.map.ui.RadarOpacitySteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest

/** The upgrade chips next to the fixed styles on a 360dp phone. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapStyleDialogFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val SemanticsNode.left: Float get() = positionInRoot.x
    private val SemanticsNode.right: Float get() = positionInRoot.x + size.width
    private val SemanticsNode.top: Float get() = positionInRoot.y
    private val SemanticsNode.bottom: Float get() = positionInRoot.y + size.height

    private fun assertChipsFit(fontScale: Float = 1f) {
        val chip = "${context.getString(R.string.upgrade_required_label)}, ${context.getString(R.string.upgrade_chip_label)}"
        val title = context.getString(R.string.map_settings_layer_title)

        composeRule.setContent {
            PreviewWrapper {
                MapSettingsScreen(
                    state = MapSettingsViewModel.State(
                        nativeMapStyle = NativeMapStyle.AUTO,
                        isRestoreLastViewEnabled = false,
                        isUpgraded = false,
                        textScaleStep = MapSizeSteps.defaultIndex,
                        iconScaleStep = MapSizeSteps.defaultIndex,
                        radarOpacityStep = RadarOpacitySteps.defaultIndex,
                    ),
                    onBack = {},
                    onSetNativeMapStyle = {},
                    onToggleRestoreLastView = {},
                    onUpgrade = {},
                    onSetTextScale = {},
                    onSetIconScale = {},
                    onSetRadarOpacity = {},
                )
            }
        }
        composeRule.onNodeWithText(title).performClick()
        composeRule.waitForIdle()

        composeRule.density.fontScale shouldBe fontScale

        val inDialog = hasAnyAncestor(isDialog())
        val dialogNode = composeRule.onNode(isDialog()).fetchSemanticsNode()
        val rows = composeRule.onAllNodes(isSelectable() and inDialog).fetchSemanticsNodes()
        val chipNodes = composeRule.onAllNodes(hasContentDescription(chip) and inDialog, useUnmergedTree = true)
            .fetchSemanticsNodes()

        rows shouldHaveSize NativeMapStyle.entries.size
        chipNodes shouldHaveSize NativeMapStyle.entries.count { it.requiresPro }

        chipNodes.forEachIndexed { index, chipNode ->
            val centerY = (chipNode.top + chipNode.bottom) / 2
            val row = rows.single { centerY >= it.top && centerY <= it.bottom }
            withClue(
                "chip $index=[${chipNode.left}, ${chipNode.right}] row=[${row.left}, ${row.right}] " +
                    "dialog=[${dialogNode.left}, ${dialogNode.right}] density=${composeRule.density.density}"
            ) {
                chipNode.left shouldBeGreaterThanOrEqual row.left
                chipNode.right shouldBeLessThanOrEqual row.right
                row.right shouldBeLessThanOrEqual dialogNode.right
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `English chips fit`() = assertChipsFit()

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `English chips fit at large font`() = assertChipsFit(fontScale = 1.3f)

    @Test
    @Config(qualifiers = "fr-w360dp-h800dp-420dpi")
    fun `French chips fit`() = assertChipsFit()

    @Test
    @Config(qualifiers = "fr-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `French chips fit at large font`() = assertChipsFit(fontScale = 1.3f)

    @Test
    @Config(qualifiers = "it-w360dp-h800dp-420dpi")
    fun `Italian chips fit`() = assertChipsFit()

    @Test
    @Config(qualifiers = "it-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `Italian chips fit at large font`() = assertChipsFit(fontScale = 1.3f)
}

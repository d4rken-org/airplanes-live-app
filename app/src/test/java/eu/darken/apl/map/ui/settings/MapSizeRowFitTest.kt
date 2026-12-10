package eu.darken.apl.map.ui.settings

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizeSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest

/** The widest size value next to the slider titles on a 360dp phone. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapSizeRowFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    /** Not shortened and not cut off, on as many lines as it takes. */
    private fun SemanticsNode.assertWhole(name: String, text: String, oneLine: Boolean) = withClue(name) {
        val layout = textLayout()
        if (oneLine) layout.lineCount shouldBe 1
        layout.didOverflowHeight shouldBe false
        (0 until layout.lineCount).forEach { layout.isLineEllipsized(it) shouldBe false }
        layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) shouldBe text.length
    }

    private val SemanticsNode.left: Float get() = positionInRoot.x
    private val SemanticsNode.right: Float get() = positionInRoot.x + size.width

    private fun assertValuesFit(fontScale: Float = 1f) {
        val largest = MapSizeSteps.lastIndex
        val value = MapSizeSteps.label(MapSizeSteps.factors[largest], context.resources.configuration.locales[0])
        val titles = listOf(
            context.getString(R.string.map_settings_text_size_title),
            context.getString(R.string.map_settings_icon_size_title),
        )

        composeRule.setContent {
            PreviewWrapper {
                MapSettingsScreen(
                    state = MapSettingsViewModel.State(
                        nativeMapStyle = NativeMapStyle.AUTO,
                        isRestoreLastViewEnabled = false,
                        isUpgraded = false,
                        textScaleStep = largest,
                        iconScaleStep = largest,
                    ),
                    onBack = {},
                    onSetNativeMapStyle = {},
                    onToggleRestoreLastView = {},
                    onUpgrade = {},
                    onSetTextScale = {},
                    onSetIconScale = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.density.fontScale shouldBe fontScale

        val rootRight = composeRule.onRoot().fetchSemanticsNode().size.width.toFloat()
        val values = composeRule.onAllNodes(hasText(value), useUnmergedTree = true).fetchSemanticsNodes()
        values shouldHaveSize titles.size

        titles.forEachIndexed { index, title ->
            val titleNode = composeRule.onAllNodes(hasText(title), useUnmergedTree = true).fetchSemanticsNodes().single()
            val valueNode = values[index]
            titleNode.assertWhole("title $index", title, oneLine = false)
            valueNode.assertWhole("value $index", value, oneLine = true)
            withClue("title $index=[${titleNode.left}, ${titleNode.right}] value=[${valueNode.left}, ${valueNode.right}]") {
                titleNode.right shouldBeLessThanOrEqual valueNode.left
                valueNode.right shouldBeLessThanOrEqual rootRight
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `English values fit`() = assertValuesFit()

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `English values fit at large font`() = assertValuesFit(fontScale = 1.3f)

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi")
    fun `German values fit`() = assertValuesFit()

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `German values fit at large font`() = assertValuesFit(fontScale = 1.3f)
}

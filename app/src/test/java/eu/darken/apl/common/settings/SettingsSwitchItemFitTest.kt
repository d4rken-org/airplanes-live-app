package eu.darken.apl.common.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Flag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.math.absoluteValue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest

/** Locked switch rows (title, Pro chip, switch) on a 360dp phone. Needs real text metrics. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsSwitchItemFitTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    // Long single words next to the chip, e.g. "Länderflagge", "Beobachtete hervorheben"
    private val titles
        get() = listOf(
            R.string.map_control_label_flag,
            R.string.map_control_label_registration,
            R.string.map_control_label_airline,
            R.string.map_control_predicted_path,
            R.string.map_control_watch_highlight,
        ).map { context.getString(it) }

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    /** Hyphenated where needed, but never shortened or cut off. */
    private fun SemanticsNode.assertWhole(text: String) {
        val layout = textLayout()
        (0 until layout.lineCount).forEach { layout.isLineEllipsized(it) shouldBe false }
        layout.didOverflowHeight shouldBe false
        layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) shouldBe text.length
    }

    private fun assertRowsFit(starOnly: Boolean) {
        composeRule.setContent {
            PreviewWrapper {
                Column {
                    titles.forEach { title ->
                        SettingsSwitchItem(
                            title = title,
                            summary = "Summary",
                            checked = false,
                            icon = Icons.TwoTone.Flag,
                            requiresUpgrade = true,
                            onUpgrade = {},
                            onCheckedChange = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val rootRight = composeRule.onRoot().fetchSemanticsNode().size.width.toFloat()
        val description = "${context.getString(R.string.upgrade_required_label)}, ${context.getString(R.string.upgrade_chip_label)}"
        val chips = composeRule.onAllNodes(hasText(description), useUnmergedTree = true).fetchSemanticsNodes()
        chips shouldHaveSize titles.size
        titles.forEachIndexed { index, title ->
            withClue(title) {
                val titleNode = composeRule.onAllNodes(hasText(title), useUnmergedTree = true).fetchSemanticsNodes().single()
                titleNode.assertWhole(title)
                val chip = chips[index]
                (chip.positionInRoot.x + chip.size.width) shouldBeLessThanOrEqual rootRight
                // Centered on the title's first line, also when the title wraps
                val firstLine = titleNode.textLayout()
                val firstLineCenter = titleNode.positionInRoot.y + (firstLine.getLineTop(0) + firstLine.getLineBottom(0)) / 2
                (chip.positionInRoot.y + chip.size.height / 2f - firstLineCenter).absoluteValue shouldBeLessThanOrEqual 1.5f
                // The pill is wider than tall, the lone star square
                if (starOnly) chip.size.width shouldBe chip.size.height else chip.size.width shouldBeGreaterThan chip.size.height
            }
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi")
    fun `English rows fit`() = assertRowsFit(starOnly = false)

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `English rows fit at a large font`() = assertRowsFit(starOnly = false)

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-420dpi", fontScale = 2f)
    fun `English rows fit at the largest font`() = assertRowsFit(starOnly = true)

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi")
    fun `German rows fit`() = assertRowsFit(starOnly = false)

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi", fontScale = 1.3f)
    fun `German rows fit at a large font`() = assertRowsFit(starOnly = false)

    @Test
    @Config(qualifiers = "de-w360dp-h800dp-420dpi", fontScale = 2f)
    fun `German rows fit at the largest font`() = assertRowsFit(starOnly = true)

    @Test
    @Config(qualifiers = "ru-w360dp-h800dp-420dpi", fontScale = 2f)
    fun `Russian rows fit at the largest font`() = assertRowsFit(starOnly = true)
}

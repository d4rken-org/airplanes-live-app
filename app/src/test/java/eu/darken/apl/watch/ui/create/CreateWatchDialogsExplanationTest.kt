package eu.darken.apl.watch.ui.create

import android.content.Context
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.watch.core.WatchLimit
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.shadows.ShadowDialog
import testhelper.BaseComposeTest

class CreateWatchDialogsExplanationTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun string(id: Int) = context.getString(id)

    private val canAdd = WatchLimit(count = 0, max = null)

    private var dismissals = 0
    private val creations = mutableListOf<Pair<String, String>>()

    private val noteLabel get() = string(R.string.watchlist_note_label)
    private val typedNote = "Seen over the lake"

    private fun setDialog(content: @Composable () -> Unit) = composeRule.setContent {
        PreviewWrapper { content() }
    }

    private fun dialogWithTitle(title: String) = isDialog() and hasAnyDescendant(hasText(title))

    private fun field(label: String) = composeRule.onNode(hasSetTextAction() and hasText(label))

    /** The texts of the explanation's scrolling body, in order. */
    private fun explanationBody(title: String): List<String> = composeRule
        .onAllNodes(
            hasAnyAncestor(hasScrollAction() and hasAnyAncestor(dialogWithTitle(title))) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        )
        .fetchSemanticsNodes()
        .map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }

    private fun pressBack() {
        composeRule.runOnIdle {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun checkExplanation(
        createTitle: String,
        fieldLabel: String,
        typedValue: String,
        explainLabel: String,
        explanationTitle: String,
        paragraphs: List<String>,
    ) {
        field(fieldLabel).performTextInput(typedValue)
        field(noteLabel).performTextInput(typedNote)

        fun openExplanation() {
            composeRule.onNode(hasContentDescription(explainLabel)).performClick()
            composeRule.onNode(dialogWithTitle(explanationTitle)).assertExists()
            explanationBody(explanationTitle) shouldBe paragraphs
        }

        fun assertCreateDialogKept() {
            composeRule.onNode(dialogWithTitle(explanationTitle)).assertDoesNotExist()
            composeRule.onNode(dialogWithTitle(createTitle)).assertExists()
            field(fieldLabel).assert(hasText(typedValue))
            field(noteLabel).assert(hasText(typedNote))
            dismissals shouldBe 0
            creations shouldBe emptyList()
        }

        openExplanation()
        composeRule.onNode(
            hasText(string(R.string.common_close_action)) and hasAnyAncestor(dialogWithTitle(explanationTitle)),
        ).performClick()
        assertCreateDialogKept()

        openExplanation()
        pressBack()
        assertCreateDialogKept()
    }

    @Test
    fun `the hex code field explains hex codes and where to find them, closing keeps the input`() {
        setDialog {
            CreateAircraftWatchDialog(
                initialHex = "",
                initialNote = "",
                limit = canAdd,
                onCreate = { hex, note -> creations.add(hex to note) },
                onUpgrade = {},
                onDismiss = { dismissals++ },
            )
        }

        checkExplanation(
            createTitle = string(R.string.watch_list_add_aircraft_title),
            fieldLabel = string(R.string.watch_list_add_watch_type_label_aircraft),
            typedValue = "3C6444",
            explainLabel = string(R.string.watch_create_explain_hex),
            explanationTitle = string(R.string.common_hex_label),
            paragraphs = listOf(
                string(R.string.aircraft_hex_explanation),
                string(R.string.watch_create_hex_explanation_where),
            ),
        )
    }

    @Test
    fun `the squawk field explains squawks and the worldwide codes, closing keeps the input`() {
        setDialog {
            CreateSquawkWatchDialog(
                initialSquawk = "",
                initialNote = "",
                isAllowed = true,
                onCreate = { squawk, note -> creations.add(squawk to note) },
                onDismiss = { dismissals++ },
            )
        }

        checkExplanation(
            createTitle = string(R.string.watch_list_add_squawk_title),
            fieldLabel = string(R.string.watch_list_add_watch_type_label_squawk),
            typedValue = "7700",
            explainLabel = string(R.string.map_aircraft_details_explain_squawk),
            explanationTitle = string(R.string.common_squawk_label),
            paragraphs = listOf(
                string(R.string.aircraft_squawk_explanation_intro),
                string(R.string.watch_create_squawk_explanation_worldwide),
                "7500: " + string(R.string.aircraft_squawk_meaning_7500),
                "7600: " + string(R.string.aircraft_squawk_meaning_7600),
                "7700: " + string(R.string.aircraft_squawk_meaning_7700),
            ),
        )
    }

    @Test
    fun `the callsign field explains callsigns, closing keeps the input`() {
        setDialog {
            CreateFlightWatchDialog(
                initialCallsign = "",
                initialNote = "",
                limit = canAdd,
                onCreate = { callsign, note -> creations.add(callsign to note) },
                onUpgrade = {},
                onDismiss = { dismissals++ },
            )
        }

        checkExplanation(
            createTitle = string(R.string.watch_list_add_flight_title),
            fieldLabel = string(R.string.watch_list_add_watch_type_label_flight),
            typedValue = "RYR74MH",
            explainLabel = string(R.string.watch_create_explain_callsign),
            explanationTitle = string(R.string.map_aircraft_details_callsign_label),
            paragraphs = listOf(string(R.string.aircraft_callsign_explanation)),
        )
    }
}

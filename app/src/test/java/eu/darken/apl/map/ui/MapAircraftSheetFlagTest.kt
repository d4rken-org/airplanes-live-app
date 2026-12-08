package eu.darken.apl.map.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.map.core.MapAircraftDetails
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest

class MapAircraftSheetFlagTest : BaseComposeTest() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val irishFlag = "🇮🇪"

    private val details = MapAircraftDetails(
        hex = "4CA2B1",
        callsign = "RYR1234",
        registration = "EI-ABC",
        country = "Ireland",
        icaoType = "B738",
        typeLong = "Boeing 737-800",
    )

    private val copies = mutableListOf<String>()
    private val listState = LazyListState()

    private fun setSheet(details: MapAircraftDetails = this.details) {
        composeRule.setContent {
            PreviewWrapper {
                AircraftDetailsSheetContent(
                    details = details,
                    loading = false,
                    note = null,
                    route = null,
                    routeProgress = RouteProgress.Unknown,
                    progress = { 0f },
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
                    onCopy = { text -> copies.add(text) },
                    listState = listState,
                )
            }
        }
    }

    private fun scrollToDetails() {
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
    }

    private val anyNode = SemanticsMatcher("any node") { true }

    private fun SemanticsNode.texts(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.exposedStrings(): List<String> =
        texts() + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun String.hasRegionalIndicator() = codePoints().anyMatch { it in 0x1F1E6..0x1F1FF }

    private val hasRegionalIndicator = SemanticsMatcher("text or description has a regional indicator") { node ->
        node.exposedStrings().any { it.hasRegionalIndicator() }
    }

    /** Unmerged nodes within the glance, the list's first item. */
    private fun glanceNodes(): List<SemanticsNode> {
        val glance = composeRule.runOnIdle { listState.layoutInfo.visibleItemsInfo.first { it.key == "glance" } }
        val listTop = composeRule.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot.top
        val top = listTop + glance.offset
        val bottom = top + glance.size
        return composeRule.onAllNodes(anyNode, useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.top >= top - 0.5f && it.boundsInRoot.bottom <= bottom + 0.5f }
    }

    private val copyLabel get() = context.getString(R.string.common_copy_action)
    private val copyLongClick
        get() = SemanticsMatcher("long click label is '$copyLabel'") {
            it.config.getOrNull(SemanticsActions.OnLongClick)?.label == copyLabel
        }

    @Test
    fun `the glance reads the country without its flag`() {
        setSheet()

        composeRule.onNodeWithContentDescription("EI-ABC · Ireland").assertExists()
        val glance = glanceNodes()
        glance.flatMap { it.texts() } shouldContain "RYR1234"
        glance.flatMap { it.exposedStrings() } shouldContain "EI-ABC · Ireland"
        glance.filter { node -> node.exposedStrings().any { it.hasRegionalIndicator() } }.shouldBeEmpty()
    }

    @Test
    fun `the country row shows the flag hidden from accessibility and copies only the name`() {
        setSheet()
        scrollToDetails()

        composeRule.onNode(hasText(irishFlag), useUnmergedTree = true)
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))

        val name = composeRule.onNode(hasText("Ireland"), useUnmergedTree = true).performScrollTo()
        name.assert(copyLongClick).performSemanticsAction(SemanticsActions.OnLongClick)
        copies shouldBe listOf("Ireland")

        name.performTouchInput { longClick() }
        copies shouldBe listOf("Ireland", "Ireland")
    }

    @Test
    fun `without a country there is no flag`() {
        assertNoFlag(details.copy(country = null))
    }

    @Test
    fun `a non-ICAO address without a country has no flag`() {
        assertNoFlag(details.copy(hex = "~4CA2B1", country = null))
    }

    private fun assertNoFlag(details: MapAircraftDetails) {
        setSheet(details)

        composeRule.onAllNodes(hasRegionalIndicator, useUnmergedTree = true).assertCountEquals(0)
        glanceNodes().filter { it.texts() == listOf("EI-ABC") } shouldHaveSize 1

        scrollToDetails()
        composeRule.onAllNodes(hasRegionalIndicator, useUnmergedTree = true).assertCountEquals(0)
    }
}

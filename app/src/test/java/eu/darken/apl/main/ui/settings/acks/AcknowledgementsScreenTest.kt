package eu.darken.apl.main.ui.settings.acks

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollToNode
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.LicenceDto
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest

class AcknowledgementsScreenTest : BaseComposeTest() {

    private val opened = mutableListOf<String>()

    private var state by mutableStateOf<DataSourcesState>(DataSourcesState.Loading)

    private fun setScreen(initial: DataSourcesState) {
        state = initial
        composeRule.setContent {
            PreviewWrapper {
                AcknowledgementsScreen(
                    dataSources = state,
                    onBack = {},
                    onOpenUrl = { opened += it },
                )
            }
        }
    }

    private fun switchTo(next: DataSourcesState) {
        composeRule.runOnUiThread { state = next }
        composeRule.waitForIdle()
    }

    private fun scrollTo(text: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    }

    private fun source(
        id: String,
        name: String = id,
        url: String = "https://$id.example/",
        licence: LicenceDto? = null,
        notice: String? = null,
    ) = DataSourceDto(
        id = id,
        name = name,
        url = url,
        licence = licence,
        notice = notice,
        supplies = "Supplies of $name",
    )

    private fun titleTop(text: String): Float =
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

    @Test
    fun `entries keep the server's order`() {
        setScreen(
            DataSourcesState.Listed(listOf(source("zulu", "Zulu"), source("alpha", "Alpha"), source("mike", "Mike")))
        )

        titleTop("Zulu") shouldBeLessThan titleTop("Alpha")
        titleTop("Alpha") shouldBeLessThan titleTop("Mike")
    }

    @Test
    fun `name opens the entry and the licence link opens the licence`() {
        setScreen(
            DataSourcesState.Listed(
                listOf(
                    source(
                        id = "zulu",
                        name = "Zulu",
                        url = "https://zulu.example/",
                        licence = LicenceDto(name = "CC BY 4.0", url = "https://licence.example/by/4.0/"),
                    ),
                )
            )
        )

        composeRule.onNodeWithText("Zulu").performClick()
        opened shouldBe listOf("https://zulu.example/")

        composeRule.onNodeWithText("CC BY 4.0", useUnmergedTree = true).performFirstLinkClick()
        opened shouldBe listOf("https://zulu.example/", "https://licence.example/by/4.0/")
    }

    @Test
    fun `licence without url is plain text`() {
        setScreen(
            DataSourcesState.Listed(listOf(source("zulu", "Zulu", licence = LicenceDto(name = "Custom terms"))))
        )

        composeRule.onNodeWithText("Custom terms", useUnmergedTree = true).assertExists().performClick()

        opened.shouldBeEmpty()
    }

    @Test
    fun `entry without licence shows no licence`() {
        composeRule.setContent {
            PreviewWrapper {
                DataSourceItem(source = source("zulu", "Zulu"), onOpenUrl = {}, modifier = Modifier.testTag("item"))
            }
        }

        val texts = composeRule.onAllNodes(hasAnyAncestor(hasTestTag("item")), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

        texts shouldBe listOf("Zulu", "Supplies of Zulu")
    }

    @Test
    fun `notice is its own text, verbatim`() {
        setScreen(
            DataSourcesState.Listed(
                listOf(
                    source(
                        id = "zulu",
                        name = "Zulu",
                        licence = LicenceDto(name = "CC BY 4.0", url = "https://licence.example/"),
                        notice = "Line one.\nLine two.",
                    ),
                )
            )
        )

        val node = composeRule.onNodeWithText("Line one.\nLine two.", useUnmergedTree = true).fetchSemanticsNode()
        node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } shouldBe listOf("Line one.\nLine two.")
    }

    @Test
    fun `entry with a non-web url opens nothing`() {
        setScreen(DataSourcesState.Listed(listOf(source("evil", "Evil", url = "javascript:alert(1)"))))

        composeRule.onNodeWithText("Evil").assertHasNoClickAction().performClick()

        opened.shouldBeEmpty()
    }

    @Test
    fun `loading shows no entries and no unavailable line`() {
        setScreen(DataSourcesState.Loading)

        composeRule.onNodeWithText("Data sources").assertExists()
        composeRule.onNodeWithText("Supplies of", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Data sources are currently unavailable.").assertDoesNotExist()
    }

    @Test
    fun `unavailable shows the unavailable line`() {
        setScreen(DataSourcesState.Unavailable)

        composeRule.onNodeWithText("Data sources are currently unavailable.").assertExists()
    }

    @Test
    fun `airplanes live row shows only when the server does not list it`() {
        val thanks = "Thanks for making all of this possible."

        setScreen(DataSourcesState.Unavailable)
        scrollTo(thanks)
        composeRule.onNodeWithText(thanks).assertExists()

        switchTo(DataSourcesState.Listed(listOf(source("zulu", "Zulu"))))
        scrollTo(thanks)
        composeRule.onNodeWithText(thanks).assertExists()

        switchTo(DataSourcesState.Listed(listOf(source("zulu", "Zulu"), source(AIRPLANES_LIVE_ID, "airplanes.live"))))
        scrollTo("planespotters.net")
        composeRule.onNodeWithText(thanks).assertDoesNotExist()

        switchTo(DataSourcesState.Loading)
        scrollTo("planespotters.net")
        composeRule.onNodeWithText(thanks).assertDoesNotExist()
    }

    @Test
    fun `fixed rows show in every state and removed rows never`() {
        val states = listOf(
            DataSourcesState.Loading,
            DataSourcesState.Unavailable,
            DataSourcesState.Listed(emptyList()),
            DataSourcesState.Listed(listOf(source("zulu", "Zulu"), source(AIRPLANES_LIVE_ID, "airplanes.live"))),
        )
        val kept = listOf(
            "planespotters.net",
            "OpenFreeMap",
            "Licenses",
            "MapLibre Native",
            "tar1090",
            "Mictronics aircraft database",
            "TinySDF",
            "Material Design Icons",
            "Lottie",
            "Kotlin",
            "Dagger",
            "Android Open Source Project (APACHE 2.0)",
            ANDROID_ROBOT_DESC,
        )
        val removed = listOf("adsbdb.com", "hexdb.io", "OpenFlights", "VRS standing data", "OurAirports", "GeoNames")
        setScreen(states.first())

        states.forEach { next ->
            switchTo(next)

            kept.forEach { text ->
                scrollTo(text)
                composeRule.onNodeWithText(text).assertExists()
            }
            removed.forEach { title ->
                shouldThrow<AssertionError> {
                    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))
                }
            }
        }
    }

    companion object {
        private const val ANDROID_ROBOT_DESC = "The Android robot is reproduced or modified from work created and " +
            "shared by Google and used according to terms described in the Creative Commons 3.0 Attribution License."
    }
}

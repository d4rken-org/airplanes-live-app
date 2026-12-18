package eu.darken.apl.watch.ui

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.watch.core.WatchLimit
import eu.darken.apl.watch.ui.create.WatchLimitNotice
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelper.BaseComposeTest
import java.time.Instant

class WatchListUpgradeTest : BaseComposeTest() {

    private val added = mutableListOf<WatchListViewModel.WatchType>()
    private var upgrades = 0

    private fun setScreen(gated: Set<WatchListViewModel.WatchType>) = composeRule.setContent {
        PreviewWrapper {
            WatchListScreen(
                state = WatchListViewModel.State(items = emptyList(), now = Instant.EPOCH, gatedWatchTypes = gated),
                onRefresh = {},
                onAddWatch = { added += it },
                onWatchClick = {},
                onThumbnailClick = {},
                onAircraftTap = {},
                onShowAllTracked = {},
                onDeleteSelected = {},
                onSortModeSelected = {},
                onUpgrade = { upgrades++ },
            )
        }
    }

    @Test
    fun `a gated watch type opens the upgrade instead of adding`() {
        setScreen(gated = setOf(WatchListViewModel.WatchType.SQUAWK))

        composeRule.onNodeWithContentDescription("Add").performClick()
        composeRule.onNodeWithText("Transponder code (SQUAWK)").performClick()

        added shouldBe emptyList()
        upgrades shouldBe 1
    }

    @Test
    fun `an open watch type adds`() {
        setScreen(gated = emptySet())

        composeRule.onNodeWithContentDescription("Add").performClick()
        composeRule.onNodeWithText("Transponder code (SQUAWK)").performClick()

        added shouldBe listOf(WatchListViewModel.WatchType.SQUAWK)
        upgrades shouldBe 0
    }

    @Test
    fun `a shown watch limit is the upgrade target`() {
        composeRule.setContent {
            PreviewWrapper {
                WatchLimitNotice(limit = WatchLimit(count = 5, max = 5), onUpgrade = { upgrades++ })
            }
        }

        composeRule.onNodeWithContentDescription("Requires upgrade, PRO", useUnmergedTree = true).performClick()

        upgrades shouldBe 1
    }
}

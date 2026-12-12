package eu.darken.apl.map.ui

import androidx.compose.material3.SheetValue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class SnackbarLiftTest : BaseTest() {

    @Test
    fun `the live map's resting sheet lifts them above the floating actions`() {
        snackbarLiftPx(SheetValue.PartiallyExpanded, inHistory = false, actionsSpace = 60, historyBarSpace = 0) shouldBe 60
    }

    @Test
    fun `a replay's resting sheet lifts them above the scrubber`() {
        snackbarLiftPx(SheetValue.PartiallyExpanded, inHistory = true, actionsSpace = 0, historyBarSpace = 120) shouldBe 120
    }

    @Test
    fun `a replay without a sheet lifts them above the scrubber`() {
        snackbarLiftPx(SheetValue.Hidden, inHistory = true, actionsSpace = 0, historyBarSpace = 120) shouldBe 120
    }

    @Test
    fun `the live map without a sheet leaves them at the bottom`() {
        snackbarLiftPx(SheetValue.Hidden, inHistory = false, actionsSpace = 60, historyBarSpace = 0) shouldBe 0
    }

    @Test
    fun `an expanded sheet leaves them at the bottom`() {
        snackbarLiftPx(SheetValue.Expanded, inHistory = false, actionsSpace = 60, historyBarSpace = 0) shouldBe 0
        snackbarLiftPx(SheetValue.Expanded, inHistory = true, actionsSpace = 0, historyBarSpace = 120) shouldBe 0
    }
}

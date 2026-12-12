package eu.darken.apl.map.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapCreditTopTest : BaseTest() {

    private val density = Density(2f)

    private fun creditTop(
        inHistory: Boolean,
        dateBarBottomPx: Int = 0,
        notesBottomPx: Int = 0,
        liveChipsHeightPx: Int = 0,
    ) = mapCreditTop(
        inHistory = inHistory,
        dateBarBottomPx = dateBarBottomPx,
        notesBottomPx = notesBottomPx,
        insetTopPx = 20,
        liveChipsHeightPx = liveChipsHeightPx,
        density = density,
    )

    @Test
    fun `the live map without chips keeps the default top`() {
        creditTop(inHistory = false) shouldBe 16.dp
    }

    @Test
    fun `the live map's chips push the credit below them`() {
        // 16dp + 96px / 2 + 8dp
        creditTop(inHistory = false, liveChipsHeightPx = 96) shouldBe 72.dp
    }

    @Test
    fun `the live map ignores the history's bottoms`() {
        creditTop(inHistory = false, dateBarBottomPx = 220, notesBottomPx = 300) shouldBe 16.dp
    }

    @Test
    fun `a replay without notes keeps below the date bar`() {
        // (220 - 20) px / 2 + 8dp
        creditTop(inHistory = true, dateBarBottomPx = 220) shouldBe 108.dp
    }

    @Test
    fun `a replay with notes keeps below them`() {
        // (300 - 20) px / 2 + 8dp
        creditTop(inHistory = true, dateBarBottomPx = 220, notesBottomPx = 300) shouldBe 148.dp
    }

    @Test
    fun `a replay not measured yet keeps the default top`() {
        creditTop(inHistory = true) shouldBe 16.dp
    }
}

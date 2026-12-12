package eu.darken.apl.map.ui

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class HistoryNotesShownTest : BaseTest() {

    // A row from 100 to 140, 8 px of room below it
    private fun shown(scrubberTop: Int?) = historyNotesShown(rowTop = 100, rowHeight = 40, scrubberTop = scrubberTop, gap = 8)

    @Test
    fun `a scrubber over the row hides it`() {
        shown(120) shouldBe false
    }

    @Test
    fun `a scrubber exactly the gap below the row shows it`() {
        shown(148) shouldBe true
    }

    @Test
    fun `a scrubber one px closer hides it`() {
        shown(147) shouldBe false
    }

    @Test
    fun `a scrubber well below shows it`() {
        shown(600) shouldBe true
    }

    @Test
    fun `without a measured scrubber the row shows`() {
        shown(null) shouldBe true
    }
}

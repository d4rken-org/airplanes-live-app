package eu.darken.apl.map.ui

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class HistoryFitPaddingTest : BaseTest() {

    private fun padding(
        dateBarBottom: Int = 100,
        notesBottom: Int = 0,
        coveredBottom: Int = 300,
        restingCoveredBottom: Int = coveredBottom,
        rtl: Boolean = false,
    ) = historyFitPadding(
        dateBarBottom = dateBarBottom,
        notesBottom = notesBottom,
        coveredBottom = coveredBottom,
        restingCoveredBottom = restingCoveredBottom,
        coveredEnd = 80,
        mapHeight = 1000,
        margin = 16,
        minRoom = 96,
        rtl = rtl,
    )

    @Test
    fun `without notes the top keeps below the date bar`() {
        padding() shouldBe NativeMapController.Padding(left = 16, top = 116, right = 96, bottom = 316)
    }

    @Test
    fun `shown notes move the top below them`() {
        padding(notesBottom = 160) shouldBe NativeMapController.Padding(left = 16, top = 176, right = 96, bottom = 316)
    }

    @Test
    fun `the rail's side is the left in right-to-left layouts`() {
        padding(rtl = true) shouldBe NativeMapController.Padding(left = 96, top = 116, right = 16, bottom = 316)
        padding(notesBottom = 160, rtl = true) shouldBe
                NativeMapController.Padding(left = 96, top = 176, right = 16, bottom = 316)
    }

    @Test
    fun `too little room above the sheet uses where it rests`() {
        // 1000 - 116 - 816 = 68 is below 96, 1000 - 116 - 316 = 568 is not
        padding(coveredBottom = 800, restingCoveredBottom = 300) shouldBe
                NativeMapController.Padding(left = 16, top = 116, right = 96, bottom = 316)
    }

    @Test
    fun `too little room either way falls back to the margin all round`() {
        // 1000 - 116 - 806 = 78
        padding(coveredBottom = 800, restingCoveredBottom = 790) shouldBe NativeMapController.Padding(16)
        padding(notesBottom = 160, coveredBottom = 800, restingCoveredBottom = 790) shouldBe
                NativeMapController.Padding(16)
    }

    @Test
    fun `notes that take the room above the sheet leave where it rests`() {
        // Without notes 1000 - 116 - 716 = 168 fits
        padding(coveredBottom = 700, restingCoveredBottom = 600) shouldBe
                NativeMapController.Padding(left = 16, top = 116, right = 96, bottom = 716)
        // With them 1000 - 216 - 716 = 68 doesn't, 1000 - 216 - 616 = 168 does
        padding(notesBottom = 200, coveredBottom = 700, restingCoveredBottom = 600) shouldBe
                NativeMapController.Padding(left = 16, top = 216, right = 96, bottom = 616)
    }

    @Test
    fun `notes that take the room both ways fall back to the margin all round`() {
        padding(coveredBottom = 700) shouldBe NativeMapController.Padding(left = 16, top = 116, right = 96, bottom = 716)
        padding(notesBottom = 200, coveredBottom = 700) shouldBe NativeMapController.Padding(16)
    }
}

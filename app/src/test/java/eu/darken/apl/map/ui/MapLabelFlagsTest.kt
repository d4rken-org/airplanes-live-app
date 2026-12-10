package eu.darken.apl.map.ui

import eu.darken.apl.map.core.MapLabel
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapLabelFlagsTest : BaseTest() {

    @Test
    fun `a flag goes before a one-line label with one space`() {
        labelProperties(MapLabel(flag = "de", text = "DLH4TK"), flagPx = 33) shouldBe LabelProperties(
            text = "DLH4TK",
            flagImage = FlagImage("de", 33),
            flagText = " DLH4TK",
        )
    }

    @Test
    fun `the space only goes before the first line`() {
        labelProperties(MapLabel(flag = "de", text = "DLH4TK\nA320"), flagPx = 33) shouldBe LabelProperties(
            text = "DLH4TK\nA320",
            flagImage = FlagImage("de", 33),
            flagText = " DLH4TK\nA320",
        )
    }

    @Test
    fun `a flag without text has no text after it`() {
        labelProperties(MapLabel(flag = "de", text = ""), flagPx = 33) shouldBe LabelProperties(
            text = "",
            flagImage = FlagImage("de", 33),
            flagText = null,
        )
    }

    @Test
    fun `text without a flag has no flag properties`() {
        labelProperties(MapLabel(flag = null, text = "DLH4TK"), flagPx = 33) shouldBe LabelProperties(
            text = "DLH4TK",
            flagImage = null,
            flagText = null,
        )
    }

    @Test
    fun `a code that is no country has no flag`() {
        labelProperties(MapLabel(flag = "d1", text = "DLH4TK"), flagPx = 33).flagImage shouldBe null
    }

    @Test
    fun `image ids carry the lowercase country and the pixel size`() {
        labelProperties(MapLabel(flag = "DE", text = "DLH4TK"), flagPx = 33).flagImage?.id shouldBe "apl-flag-de-33"
        FlagImage("de", 36).id shouldBe "apl-flag-de-36"
        FlagImage("de", 33).id shouldNotBe FlagImage("de", 36).id
    }

    @Test
    fun `a flag is drawn at one em of its layer's text`() {
        flagImagePx(textSize = 11f, density = 3f) shouldBe 33
        flagImagePx(textSize = SELECTED_LABEL_SIZE, density = 3f) shouldBe 36
        flagImagePx(textSize = 11f, density = 2.625f) shouldBe 29
    }

    @Test
    fun `a scaled text size grows the flag`() {
        flagImagePx(textSize = MapScales(text = 1.5f).textSize(11f), density = 3f) shouldBe 50
        flagImagePx(textSize = MapScales(text = 2f).textSize(11f), density = 3f) shouldBe 66
    }
}

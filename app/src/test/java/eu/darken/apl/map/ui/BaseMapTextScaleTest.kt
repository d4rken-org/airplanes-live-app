package eu.darken.apl.map.ui

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class BaseMapTextScaleTest : BaseTest() {

    private val linear = MapScales(text = 1.5f, fontScale = 1.3f, spToDp = { it * 1.3f })

    /** Linear 1.3 up to 12 sp, half as steep above, so each size converts differently. */
    private val flattening = MapScales(
        text = 1.5f,
        fontScale = 1.3f,
        spToDp = { sp -> if (sp <= 12f) sp * 1.3f else 12f * 1.3f + (sp - 12f) * 0.5f },
    )

    private fun json(text: String): JsonElement = JsonParser.parseString(text)

    private fun textSize(original: Any?, scales: MapScales): JsonElement? =
        BaseSymbolSizes(textSize = original, iconSize = null, textOnIcon = false).scaled(scales).textSize

    private fun JsonElement?.number(): Float = (this as JsonPrimitive).asFloat

    private fun JsonElement?.at(index: Int): JsonElement = (this as JsonArray)[index]

    @Test
    fun `constant size converts per size`() {
        textSize(12f, linear).number() shouldBe (linear.textSize(12f) plusOrMinus TOLERANCE)
        textSize(12f, flattening).number() shouldBe (flattening.textSize(12f) plusOrMinus TOLERANCE)
        textSize(20f, flattening).number() shouldBe (flattening.textSize(20f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `unset size scales the style-spec default`() {
        textSize(null, linear).number() shouldBe (linear.textSize(16f) plusOrMinus TOLERANCE)
        textSize(null, flattening).number() shouldBe (flattening.textSize(16f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `linear zoom curve scales each stop and keeps the zoom input`() {
        val scaled = textSize(json("""["interpolate", ["linear"], ["zoom"], 3, 10, 8, 14]"""), flattening)

        scaled.at(0) shouldBe JsonPrimitive("interpolate")
        scaled.at(1) shouldBe json("""["linear"]""")
        scaled.at(2) shouldBe json("""["zoom"]""")
        scaled.at(3).number() shouldBe 3f
        scaled.at(4).number() shouldBe (flattening.textSize(10f) plusOrMinus TOLERANCE)
        scaled.at(5).number() shouldBe 8f
        scaled.at(6).number() shouldBe (flattening.textSize(14f) plusOrMinus TOLERANCE)
        (scaled as JsonArray).size() shouldBe 7
    }

    @Test
    fun `exponential zoom curve scales each stop and keeps its base`() {
        val scaled = textSize(json("""["interpolate", ["exponential", 1.2], ["zoom"], 4, 9, 10, 13, 16, 18]"""), linear)

        scaled.at(1) shouldBe json("""["exponential", 1.2]""")
        scaled.at(2) shouldBe json("""["zoom"]""")
        listOf(3 to 4f, 5 to 10f, 7 to 16f).forEach { (index, zoom) -> scaled.at(index).number() shouldBe zoom }
        scaled.at(4).number() shouldBe (linear.textSize(9f) plusOrMinus TOLERANCE)
        scaled.at(6).number() shouldBe (linear.textSize(13f) plusOrMinus TOLERANCE)
        scaled.at(8).number() shouldBe (linear.textSize(18f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `step scales its default and every output`() {
        val scaled = textSize(json("""["step", ["zoom"], 10, 6, 12, 9, 14]"""), flattening)

        scaled.at(1) shouldBe json("""["zoom"]""")
        scaled.at(2).number() shouldBe (flattening.textSize(10f) plusOrMinus TOLERANCE)
        scaled.at(3).number() shouldBe 6f
        scaled.at(4).number() shouldBe (flattening.textSize(12f) plusOrMinus TOLERANCE)
        scaled.at(5).number() shouldBe 9f
        scaled.at(6).number() shouldBe (flattening.textSize(14f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `nested branches scale per branch`() {
        val original = json(
            """["interpolate", ["linear"], ["zoom"], 3, 10, 8, ["match", ["get", "class"], "city", 16, 12]]""",
        )
        val match = textSize(original, flattening).at(6)

        match.at(1) shouldBe json("""["get", "class"]""")
        match.at(2) shouldBe JsonPrimitive("city")
        match.at(3).number() shouldBe (flattening.textSize(16f) plusOrMinus TOLERANCE)
        match.at(4).number() shouldBe (flattening.textSize(12f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `case scales its outputs, not its conditions`() {
        val case = textSize(json("""["case", ["==", ["get", "rank"], 1], 16, 12]"""), flattening)
        case.at(1) shouldBe json("""["==", ["get", "rank"], 1]""")
        case.at(2).number() shouldBe (flattening.textSize(16f) plusOrMinus TOLERANCE)
        case.at(3).number() shouldBe (flattening.textSize(12f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `coalesce stays whole inside the product so a missing value falls through`() {
        val coalesce = textSize(json("""["coalesce", ["get", "size"], 12]"""), linear)

        coalesce.at(0) shouldBe JsonPrimitive("*")
        coalesce.at(1) shouldBe json("""["coalesce", ["get", "size"], 12]""")
        coalesce.at(2).number() shouldBe (linear.textSize(16f) / 16f plusOrMinus TOLERANCE)
        (coalesce as JsonArray).size() shouldBe 3
    }

    @Test
    fun `other expressions get multiplied by the default size's factor`() {
        val scaled = textSize(json("""["get", "size"]"""), flattening)

        scaled.at(0) shouldBe JsonPrimitive("*")
        scaled.at(1) shouldBe json("""["get", "size"]""")
        scaled.at(2).number() shouldBe (flattening.textSize(16f) / 16f plusOrMinus TOLERANCE)
    }

    @Test
    fun `malformed or unknown shapes stay as they are`() {
        textSize(json("""["interpolate", ["linear"]]"""), linear).shouldBeNull()
        textSize(json("""["interpolate", ["linear"], ["zoom"], 3, 10, 8]"""), linear).shouldBeNull()
        textSize(json("""["step", ["zoom"], 10, "x", 12]"""), linear).shouldBeNull()
        textSize(json("""["match", ["get", "class"], "city", 16]"""), linear).shouldBeNull()
        textSize(json("""["interpolate", ["linear"], ["zoom"], 3, "big", 8, 14]"""), linear).shouldBeNull()
        textSize(json("""["let", "s", ["interpolate", ["linear"], ["zoom"], 3, 10, 8, 14], ["var", "s"]]"""), linear)
            .shouldBeNull()
        textSize(json("[]"), linear).shouldBeNull()
        textSize("16", linear).shouldBeNull()
    }

    @Test
    fun `scaling the original again does not compound`() {
        val original = json("""["interpolate", ["linear"], ["zoom"], 3, 10, 8, 14]""")
        val first = textSize(original, linear)
        val second = textSize(original, flattening)

        first.at(4).number() shouldBe (linear.textSize(10f) plusOrMinus TOLERANCE)
        second.at(4).number() shouldBe (flattening.textSize(10f) plusOrMinus TOLERANCE)
        second.at(6).number() shouldBe (flattening.textSize(14f) plusOrMinus TOLERANCE)
        original shouldBe json("""["interpolate", ["linear"], ["zoom"], 3, 10, 8, 14]""")
        textSize(12f, flattening).number() shouldBe (flattening.textSize(12f) plusOrMinus TOLERANCE)
    }

    @Test
    fun `text on an icon grows the icon with the text`() {
        val factor = flattening.textSize(16f) / 16f
        val ownFactor = flattening.textSize(10f) / 10f
        (ownFactor - factor > TOLERANCE) shouldBe true
        val shield = BaseSymbolSizes(textSize = 10f, iconSize = null, textOnIcon = true).scaled(flattening)
        shield.textSize.number() shouldBe (flattening.textSize(10f) plusOrMinus TOLERANCE)
        shield.iconSize.number() shouldBe (ownFactor plusOrMinus TOLERANCE)

        val jsonConstant = BaseSymbolSizes(textSize = JsonPrimitive(10), iconSize = null, textOnIcon = true)
        jsonConstant.scaled(flattening).iconSize.number() shouldBe (ownFactor plusOrMinus TOLERANCE)

        val textCurve = json("""["interpolate", ["linear"], ["zoom"], 3, 10, 8, 14]""")
        val curvedText = BaseSymbolSizes(textSize = textCurve, iconSize = null, textOnIcon = true).scaled(flattening)
        curvedText.iconSize.number() shouldBe (factor plusOrMinus TOLERANCE)

        val sized = BaseSymbolSizes(textSize = null, iconSize = 0.8f, textOnIcon = true).scaled(flattening)
        sized.iconSize.number() shouldBe (0.8f * factor plusOrMinus TOLERANCE)

        val curve = json("""["interpolate", ["linear"], ["zoom"], 3, 0.5, 8, 1]""")
        val curved = BaseSymbolSizes(textSize = null, iconSize = curve, textOnIcon = true).scaled(flattening)
        curved.iconSize.at(4).number() shouldBe (0.5f * factor plusOrMinus TOLERANCE)
        curved.iconSize.at(6).number() shouldBe (1f * factor plusOrMinus TOLERANCE)
    }

    @Test
    fun `icons beside their text keep their size`() {
        BaseSymbolSizes(textSize = 12f, iconSize = 0.8f, textOnIcon = false).scaled(linear).iconSize.shouldBeNull()
    }

    @Test
    fun `text centred on an icon counts as text on it`() {
        val field = "{ref}"
        isTextOnIcon("road_{ref_length}", field, textAnchor = null, textOffset = null) shouldBe true
        isTextOnIcon("road_2", field, textAnchor = "center", textOffset = arrayOf(0f, 0f)) shouldBe true
        isTextOnIcon(json("""["concat", "road_", ["get", "ref_length"]]"""), field, null, json("[0, 0]")) shouldBe true
    }

    @Test
    fun `labels beside an icon or without one do not count`() {
        val field = "{name}"
        isTextOnIcon("{class}_11", field, textAnchor = "top", textOffset = arrayOf(0f, 0.6f)) shouldBe false
        isTextOnIcon("circle_11", field, textAnchor = "bottom", textOffset = null) shouldBe false
        isTextOnIcon("circle_11", field, textAnchor = null, textOffset = arrayOf(0f, 0.6f)) shouldBe false
        isTextOnIcon(null, field, textAnchor = null, textOffset = null) shouldBe false
        isTextOnIcon("", field, textAnchor = null, textOffset = null) shouldBe false
        isTextOnIcon("road_2", null, textAnchor = null, textOffset = null) shouldBe false
        isTextOnIcon("road_2", field, json("""["get", "anchor"]"""), null) shouldBe false
    }

    @Test
    fun `app layers are told apart by their id`() {
        isAppLayer("apl-traffic") shouldBe true
        isAppLayer("apl-overlay-x") shouldBe true
        isAppLayer("place_city") shouldBe false
        isAppLayer("highway-shield-non-us") shouldBe false
    }

    companion object {
        private const val TOLERANCE = 0.001f
    }
}

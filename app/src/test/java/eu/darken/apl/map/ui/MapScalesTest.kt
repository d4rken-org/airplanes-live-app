package eu.darken.apl.map.ui

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import java.util.Locale
import testhelper.BaseTest

class MapScalesTest : BaseTest() {

    private val linear13: (Float) -> Float = { it * 1.3f }

    /** Linear 1.3 up to 12 sp, half as steep above, like the platform's curves for large text. */
    private val flattening: (Float) -> Float = { sp -> if (sp <= 12f) sp * 1.3f else 12f * 1.3f + (sp - 12f) * 0.5f }

    @Test
    fun `default scales keep base sizes`() {
        val scales = MapScales()

        scales.textSize(11f) shouldBe (11f plusOrMinus TOLERANCE)
        scales.textSize(14f) shouldBe (14f plusOrMinus TOLERANCE)
        scales.em(1.2f, 11f) shouldBe (1.2f plusOrMinus TOLERANCE)
        scales.em(-0.8f, 14f) shouldBe (-0.8f plusOrMinus TOLERANCE)
    }

    @Test
    fun `system font scale converts the base size`() {
        val scales = MapScales(fontScale = 1.3f, spToDp = linear13)

        scales.textSize(11f) shouldBe (14.3f plusOrMinus TOLERANCE)
    }

    @Test
    fun `text factor multiplies on top of the system font`() {
        val scales = MapScales(text = 1.5f, fontScale = 1.3f, spToDp = linear13)

        scales.textSize(11f) shouldBe (21.45f plusOrMinus TOLERANCE)
    }

    @Test
    fun `text size follows the converter per size`() {
        val scales = MapScales(fontScale = 1.3f, spToDp = flattening)

        scales.textSize(11f) shouldBe (14.3f plusOrMinus TOLERANCE)
        scales.textSize(14f) shouldBe (16.6f plusOrMinus TOLERANCE)
        scales.textSize(14f) shouldBeLessThan 14f * 1.3f - 1f
    }

    @Test
    fun `icon factor does not change text size`() {
        val plain = MapScales(text = 1.25f, fontScale = 1.3f, spToDp = linear13)
        val bigIcons = MapScales(text = 1.25f, icon = 1.75f, fontScale = 1.3f, spToDp = linear13)

        bigIcons.textSize(11f) shouldBe plain.textSize(11f)
        bigIcons.textSize(14f) shouldBe plain.textSize(14f)
    }

    @Test
    fun `em offset follows the icon factor only`() {
        val scales = MapScales(text = 1.25f, icon = 1.5f, fontScale = 1.3f, spToDp = linear13)

        scales.em(1.2f, 11f) shouldBe (1.2f * 11f * 1.5f / scales.textSize(11f) plusOrMinus TOLERANCE)
        // 1.2 em of an 11 sp label is 13.2 dp at default; with icons at 1.5 it is 19.8 dp.
        (scales.em(1.2f, 11f) * scales.textSize(11f)) shouldBe (19.8f plusOrMinus TOLERANCE)
    }

    @Test
    fun `equality ignores the converter`() {
        val a = MapScales(text = 1.25f, icon = 0.8f, fontScale = 1.3f, spToDp = linear13)
        val b = MapScales(text = 1.25f, icon = 0.8f, fontScale = 1.3f, spToDp = flattening)

        a shouldBe b
        a.hashCode() shouldBe b.hashCode()
    }

    @Test
    fun `equality covers every factor`() {
        val base = MapScales(text = 1.25f, icon = 0.8f, fontScale = 1.3f)

        base shouldNotBe MapScales(text = 1.5f, icon = 0.8f, fontScale = 1.3f)
        base shouldNotBe MapScales(text = 1.25f, icon = 1f, fontScale = 1.3f)
        base shouldNotBe MapScales(text = 1.25f, icon = 0.8f, fontScale = 1f)
    }

    @Test
    fun `steps are ordered by factor`() {
        MapSizeSteps.factors shouldBe listOf(0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f)
        MapSizeSteps.factors[MapSizeSteps.defaultIndex] shouldBe 1.0f
        MapSizeSteps.lastIndex shouldBe 10
    }

    @Test
    fun `nearest step`() {
        MapSizeSteps.nearest(1.0f) shouldBe 1.0f
        MapSizeSteps.nearest(1.3f) shouldBe 1.25f
        MapSizeSteps.nearest(0.1f) shouldBe 0.5f
        MapSizeSteps.nearest(9f) shouldBe 2.0f
        MapSizeSteps.nearestIndex(1.5f) shouldBe 8
    }

    @Test
    fun `between two equally near steps the one nearer to default wins`() {
        // As a float 1.05 lies a hair below the middle, the rule gives 1.0 too
        MapSizeSteps.nearest(1.05f) shouldBe 1.0f
        // Exact ties in float arithmetic, above and below the default
        MapSizeSteps.nearest(1.375f) shouldBe 1.25f
        MapSizeSteps.nearest(0.75f) shouldBe 0.8f
    }

    @Test
    fun `labels are locale formatted percentages`() {
        MapSizeSteps.factors.map { MapSizeSteps.label(it, Locale.ENGLISH) } shouldBe listOf(
            "50%", "60%", "70%", "80%", "90%", "100%", "110%", "125%", "150%", "175%", "200%",
        )
        MapSizeSteps.label(1.25f, Locale.GERMAN) shouldBe "125\u00A0%"
    }

    companion object {
        private const val TOLERANCE = 0.001f
    }
}

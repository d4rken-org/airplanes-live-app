package eu.darken.apl.map.ui

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.util.Locale

class RadarOpacityStepsTest : BaseTest() {

    @Test
    fun `steps go from 10 to 100 percent in tens, 70 percent by default`() {
        RadarOpacitySteps.factors shouldBe listOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f)
        RadarOpacitySteps.lastIndex shouldBe 9
        RadarOpacitySteps.factors[RadarOpacitySteps.defaultIndex] shouldBe 0.7f
        RadarOpacitySteps.DEFAULT shouldBe 0.7f
    }

    @Test
    fun `nearest step`() {
        RadarOpacitySteps.nearestIndex(0.7f) shouldBe RadarOpacitySteps.defaultIndex
        RadarOpacitySteps.nearestIndex(0.34f) shouldBe RadarOpacitySteps.factors.indexOf(0.3f)
        RadarOpacitySteps.nearestIndex(0f) shouldBe 0
        RadarOpacitySteps.nearestIndex(2f) shouldBe RadarOpacitySteps.lastIndex
    }

    @Test
    fun `labels are locale formatted percentages`() {
        RadarOpacitySteps.label(0.7f, Locale.US) shouldBe "70%"
        RadarOpacitySteps.label(0.7f, Locale.GERMAN) shouldBe "70 %"
        RadarOpacitySteps.label(0.1f, Locale.US) shouldBe "10%"
        RadarOpacitySteps.label(1.0f, Locale.US) shouldBe "100%"
    }
}

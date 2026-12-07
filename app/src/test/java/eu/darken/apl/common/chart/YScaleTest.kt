package eu.darken.apl.common.chart

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class YScaleTest : BaseTest() {

    @Test
    fun `a peak of 37 gives steps of 20 up to 40`() {
        YScale.of(37.0) shouldBe YScale(step = 20.0, max = 40.0)
    }

    @Test
    fun `zero still gives a range of 1`() {
        YScale.of(0.0) shouldBe YScale(step = 1.0, max = 1.0)
    }

    @Test
    fun `values below 1 round up to 1`() {
        YScale.of(0.4) shouldBe YScale(step = 1.0, max = 1.0)
    }

    @Test
    fun `a peak of 1400 gives steps of 500 up to 1500`() {
        YScale.of(1400.0) shouldBe YScale(step = 500.0, max = 1500.0)
    }
}

package eu.darken.apl.common.chart

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ChartNumberFormatTest {

    @Test
    fun `whole values round half up`() {
        formatWholeValue(53.5, Locale.US) shouldBe "54"
        formatWholeValue(52.5, Locale.US) shouldBe "53"
    }

    @Test
    fun `values below 10 keep one decimal`() {
        formatValueWithDecimalBelowTen(0.8, Locale.US) shouldBe "0.8"
    }

    @Test
    fun `values rounding to 10 or more are whole`() {
        formatValueWithDecimalBelowTen(9.96, Locale.US) shouldBe "10"
        formatValueWithDecimalBelowTen(12.3, Locale.US) shouldBe "12"
    }

    @Test
    fun `axis values below 1000 are whole`() {
        formatAxisValue(0.0, Locale.US) shouldBe "0"
        formatAxisValue(500.0, Locale.US) shouldBe "500"
    }

    @Test
    fun `axis values from 1000 are compact`() {
        formatAxisValue(1500.0, Locale.US) shouldBe "1.5K"
    }

    @Test
    fun `decimals follow the locale`() {
        formatValueWithDecimalBelowTen(0.8, Locale.FRENCH) shouldBe "0,8"
    }

    @Test
    fun `compact axis values follow the locale`() {
        val text = formatAxisValue(1500.0, Locale.FRENCH)
        text shouldContain "1,5"
        text shouldNotContain "K"
    }
}

package eu.darken.apl.map.ui

import android.graphics.Color
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.style.expressions.Expression
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The layers drawing the aircraft besides the highlighted one leave out only the highlighted aircraft. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ReplayOthersLayerStyleTest {

    private val gap = Expression.eq(Expression.get(PROP_GAP), Expression.literal(true))

    /** The neutral grey of an aircraft without an altitude. */
    private val grey = Expression.color(Color.parseColor("#9E9E9E"))

    private fun without(hex: String) = Expression.neq(Expression.get(PROP_HEX), Expression.literal(hex))

    private fun OthersLayerStyle.filters() = listOf(lines, gaps, dots).map { it.toString() }

    @Test
    fun `with A highlighted, the line, gap and dot layers leave out A and only A`() {
        val style = othersLayerStyle(shown = true, highlight = "AAAAAA")

        style.lines.toString() shouldBe Expression.all(without("AAAAAA"), Expression.not(gap)).toString()
        style.gaps.toString() shouldBe Expression.all(without("AAAAAA"), gap).toString()
        style.dots.toString() shouldBe Expression.all(without("AAAAAA")).toString()
        style.filters().forEach {
            it shouldContain "AAAAAA"
            it shouldNotContain "BBBBBB"
        }
        style.color.toString() shouldBe grey.toString()
    }

    @Test
    fun `with B highlighted, the layers leave out B and only B`() {
        val style = othersLayerStyle(shown = true, highlight = "BBBBBB")

        style.lines.toString() shouldBe Expression.all(without("BBBBBB"), Expression.not(gap)).toString()
        style.gaps.toString() shouldBe Expression.all(without("BBBBBB"), gap).toString()
        style.dots.toString() shouldBe Expression.all(without("BBBBBB")).toString()
        style.filters().forEach {
            it shouldContain "BBBBBB"
            it shouldNotContain "AAAAAA"
        }
        style.color.toString() shouldBe grey.toString()
    }

    @Test
    fun `without a highlight nothing is left out and all are in altitude colours`() {
        val style = othersLayerStyle(shown = true, highlight = null)

        style.lines.toString() shouldBe Expression.all(Expression.literal(true), Expression.not(gap)).toString()
        style.gaps.toString() shouldBe Expression.all(Expression.literal(true), gap).toString()
        style.dots.toString() shouldBe Expression.all(Expression.literal(true)).toString()
        style.filters().forEach { it shouldNotContain "\"!=\"" }
        style.color.toString() shouldContain "interpolate"
        style.color.toString() shouldContain PROP_ALTITUDE
        style.color.toString() shouldBe altitudeColor().toString()
    }

    @Test
    fun `outside a replay every layer shows nothing`() {
        val style = othersLayerStyle(shown = false, highlight = "AAAAAA")

        style.filters().forEach { it shouldBe Expression.literal(false).toString() }
    }
}

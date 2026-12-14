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

    private fun geometry(type: String) = Expression.eq(Expression.geometryType(), Expression.literal(type))

    @Test
    fun `the tail's layers leave out the highlighted aircraft like the others' and keep to their geometry`() {
        val style = tailLayerStyle(shown = true, highlight = "AAAAAA")

        style.lines.toString() shouldBe
            Expression.all(Expression.all(without("AAAAAA"), Expression.not(gap)), geometry("LineString")).toString()
        style.gaps.toString() shouldBe Expression.all(Expression.all(without("AAAAAA"), gap), geometry("LineString")).toString()
        style.dots.toString() shouldBe Expression.all(Expression.all(without("AAAAAA")), geometry("Point")).toString()
        style.color.toString() shouldBe grey.toString()

        val plain = tailLayerStyle(shown = true, highlight = null)
        plain.filters().forEach { it shouldNotContain "\"!=\"" }
        plain.color.toString() shouldBe altitudeColor().toString()
    }

    @Test
    fun `outside a replay the tail's layers show nothing`() {
        tailLayerStyle(shown = false, highlight = "AAAAAA").filters().forEach { it shouldBe Expression.literal(false).toString() }
    }

    @Test
    fun `the tail shows what lies within its time up to the cursor, unless marked otherwise in the same epoch`() {
        val at = 36_000_000L
        val epochMatches = Expression.eq(Expression.featureState(STATE_EPOCH), Expression.literal(7))
        fun marked(state: Int) = Expression.all(epochMatches, Expression.eq(Expression.featureState(STATE_TAIL), Expression.literal(state)))
        val startGte = Expression.gte(Expression.get(PROP_START), Expression.literal((at - 1_200_000L).toDouble()))
        val endLte = Expression.lte(Expression.get(PROP_END), Expression.literal(at.toDouble()))
        val window = Expression.all(startGte, endLte)

        val visible = tailVisible(at, epoch = 7)

        visible.toString() shouldBe
            Expression.any(marked(TAIL_SHOWN), Expression.all(Expression.not(marked(TAIL_HIDDEN)), window)).toString()
    }
}

package eu.darken.apl.map.ui

import android.graphics.Bitmap
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.floor

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WindBarbsRenderTest {

    private val density = 2.625f
    private val halfStroke = WindBarbs.strokeWidthPx(density) / 2

    @Test
    fun `northern feathers are right of the staff`() {
        val barb = WindBarbs.barb(15, density, southern = false).alpha()
        val cx = barb.width / 2f
        val drawn = barb.drawn()

        drawn.count { (x, _) -> x > cx + halfStroke + 1 } shouldBeGreaterThan 0
        // One pixel of anti-aliasing past the staff's edge
        drawn.minOf { (x, _) -> x } shouldBeGreaterThanOrEqual floor(cx - halfStroke).toInt() - 1
    }

    @Test
    fun `the southern barb is the northern one mirrored`() {
        val northern = WindBarbs.barb(15, density, southern = false).argb()
        val southern = WindBarbs.barb(15, density, southern = true).argb()

        southern.width shouldBe northern.width
        southern.height shouldBe northern.height
        val mismatches = mutableListOf<String>()
        for (y in 0 until northern.height) for (x in 0 until northern.width) {
            if (southern[x, y] != northern[northern.width - 1 - x, y]) mismatches += "$x,$y"
        }
        mismatches.shouldBeEmpty()
    }

    @Test
    fun `the staff runs up from the station`() {
        val barb = WindBarbs.barb(15, density, southern = false).alpha()
        val column = floor(barb.width / 2f).toInt()
        val cy = barb.height / 2f

        val above = (floor(cy - 10 * density).toInt()..floor(cy - 2 * halfStroke).toInt())
        withClue("above the station") { above.filter { y -> barb[column, y] < 128 }.shouldBeEmpty() }
        val below = (floor(cy + halfStroke).toInt() + 2 until barb.height)
        withClue("below the station") { below.filter { y -> barb[column, y] != 0 }.shouldBeEmpty() }
    }

    @Test
    fun `calm is centred on the station`() {
        val calm = WindBarbs.barb(0, density, southern = false).alpha()
        val drawn = calm.drawn()
        drawn.size shouldBeGreaterThan 0

        // Pixel x covers [x, x + 1), so its centre is x + 0.5
        val weight = drawn.sumOf { (x, y) -> calm[x, y].toDouble() }
        val centroidX = drawn.sumOf { (x, y) -> (x + 0.5) * calm[x, y] } / weight
        val centroidY = drawn.sumOf { (x, y) -> (y + 0.5) * calm[x, y] } / weight
        val left = drawn.minOf { (x, _) -> x }
        val right = calm.width - 1 - drawn.maxOf { (x, _) -> x }
        val top = drawn.minOf { (_, y) -> y }
        val bottom = calm.height - 1 - drawn.maxOf { (_, y) -> y }

        withClue(
            "size ${calm.width}x${calm.height}, centroid $centroidX,$centroidY, " +
                "margins left $left right $right top $top bottom $bottom"
        ) {
            (abs(centroidX - calm.width / 2f) <= 0.1) shouldBe true
            (abs(centroidY - calm.height / 2f) <= 0.1) shouldBe true
            (abs(left - right) <= 1) shouldBe true
            (abs(top - bottom) <= 1) shouldBe true
        }
    }

    @Test
    fun `a pennant barb draws more than a feathered one`() {
        val light = WindBarbs.barb(15, density, southern = false).alpha()
        val strong = WindBarbs.barb(65, density, southern = false).alpha()

        strong.height shouldBeGreaterThanOrEqual light.height
        strong.drawn().size shouldBeGreaterThan light.drawn().size
    }

    @Test
    fun `the map gets a distance field for every bin and hemisphere`() {
        val images = WindBarbs.mapImages(density)

        val expected = WindBarbs.KNOTS.flatMap { listOf("apl-wind-barb-$it", "apl-wind-barb-$it-s") }.toSet()
        expected.size shouldBe 102
        images.keys shouldBe expected
        WindBarbs.KNOTS.forEach { knots ->
            listOf(false, true).forEach { southern ->
                val raw = WindBarbs.barb(knots, density, southern)
                val image = images.getValue(WindBarbs.imageName(knots, southern))
                withClue("$knots kt, southern $southern") {
                    image.width shouldBe raw.width + 2 * SDF_BUFFER
                    image.height shouldBe raw.height + 2 * SDF_BUFFER
                    image.sameAs(raw.toDistanceField()) shouldBe true
                }
            }
        }
    }

    private class Pixels(val width: Int, val height: Int, private val values: IntArray) {
        operator fun get(x: Int, y: Int): Int = values[y * width + x]

        fun drawn(): List<Pair<Int, Int>> =
            (0 until height).flatMap { y -> (0 until width).filter { x -> this[x, y] != 0 }.map { x -> x to y } }
    }

    private fun Bitmap.argb(): Pixels =
        Pixels(width, height, IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) })

    private fun Bitmap.alpha(): Pixels = argb().let { p ->
        Pixels(p.width, p.height, IntArray(p.width * p.height) { i -> p[i % p.width, i / p.width] ushr 24 })
    }
}

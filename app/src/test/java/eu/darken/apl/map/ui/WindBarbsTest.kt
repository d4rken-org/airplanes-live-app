package eu.darken.apl.map.ui

import eu.darken.apl.map.core.overlay.OverlaySpec
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.maplibre.android.style.expressions.Expression
import testhelper.BaseTest

class WindBarbsTest : BaseTest() {

    // Property names that can't be derived from the level ids
    private val sfc = OverlaySpec.Wind.Level(id = "sfc", directionProperty = "surface_from", speedProperty = "surface_knots")
    private val fl100 = OverlaySpec.Wind.Level(id = "fl100", directionProperty = "a_dir", speedProperty = "a_kt")
    private val fl180 = OverlaySpec.Wind.Level(id = "fl180", directionProperty = "b_dir", speedProperty = "b_kt")
    private val fl340 = OverlaySpec.Wind.Level(id = "fl340", directionProperty = "jet_from", speedProperty = "jet_knots")

    private fun wind(
        levels: List<OverlaySpec.Wind.Level> = listOf(sfc, fl100, fl180, fl340),
        defaultLevel: String? = "fl340",
    ) = OverlaySpec.Wind(sourceLayer = "wind", levels = levels, defaultLevel = defaultLevel, jet = null)

    @Test
    fun `speeds fall into 5 kt bins up to 250`() {
        mapOf(
            0.0 to 0,
            2.0 to 0,
            2.4 to 0,
            2.5 to 5,
            4.0 to 5,
            5.0 to 5,
            7.5 to 10,
            52.0 to 50,
            175.0 to 175,
            250.0 to 250,
            260.0 to 250,
        ).forEach { (speed, knots) ->
            withClue("$speed kt") { WindBarbs.barbKnots(speed) shouldBe knots }
        }
    }

    @Test
    fun `bins run from calm to 250 kt`() {
        WindBarbs.KNOTS.size shouldBe 51
        WindBarbs.KNOTS.first() shouldBe 0
        WindBarbs.KNOTS.last() shouldBe 250
    }

    @Test
    fun `image names`() {
        WindBarbs.imageName(0, southern = false) shouldBe "apl-wind-barb-0"
        WindBarbs.imageName(15, southern = false) shouldBe "apl-wind-barb-15"
        WindBarbs.imageName(15, southern = true) shouldBe "apl-wind-barb-15-s"
    }

    @Test
    fun `the barb turns by the direction the wind comes from`() {
        WindBarbs.iconRotate(fl340).toString() shouldBe """["to-number", ["get", "jet_from"]]"""
    }

    @Test
    fun `the image steps through the bins, the southern set behind the hemisphere check`() {
        assertImage(WindBarbs.iconImage(fl340).toArray().deep(), speedProperty = "jet_knots")
    }

    @Test
    fun `the map and barbKnots agree on every threshold`() {
        val steps = WindBarbs.iconImage(fl340).toArray().deep() as List<*>
        val stops = (steps[3] as List<*>).drop(3).chunked(2)
        var previous = 0
        stops.forEach { (stop, name) ->
            val threshold = (stop as Number).toDouble()
            val knots = WindBarbs.barbKnots(threshold)
            withClue("at $threshold") {
                name shouldBe WindBarbs.imageName(knots, southern = false)
                WindBarbs.barbKnots(threshold - 0.01) shouldBe previous
            }
            previous = knots
        }
    }

    @Test
    fun `the barb layer turns with the map and draws every barb`() {
        val properties = properties(wind())

        properties["icon-rotation-alignment"] shouldBe "map"
        properties["icon-allow-overlap"] shouldBe true
        properties["icon-ignore-placement"] shouldBe true
        properties["icon-color"] shouldBe "#37474F"
        properties["icon-halo-color"] shouldBe "#FFFFFF"
        properties["icon-halo-width"] shouldBe 1.2f
        properties["icon-opacity"] shouldBe 0.9f
    }

    @Test
    fun `the barbs turn by the direction of the level the zoom shows`() {
        val rotate = properties(wind())["icon-rotate"] as Expression

        zoomSteps(rotate) shouldBe listOf(
            null to listOf("to-number", listOf("get", "jet_from")),
            6.0 to listOf("to-number", listOf("get", "b_dir")),
            8.0 to listOf("to-number", listOf("get", "a_dir")),
            10.0 to listOf("to-number", listOf("get", "surface_from")),
        )
    }

    @Test
    fun `the barb images read the speed of the level the zoom shows, in both hemispheres`() {
        val steps = zoomSteps(properties(wind())["icon-image"] as Expression)

        steps.map { it.first } shouldBe listOf(null, 6.0, 8.0, 10.0)
        steps.map { it.second }.zip(listOf("jet_knots", "b_kt", "a_kt", "surface_knots")).forEach { (image, speed) ->
            withClue(speed) { assertImage(image, speedProperty = speed) }
        }
    }

    @Test
    fun `a band the catalog doesn't list shows the catalog's default level`() {
        val rotate = properties(wind(levels = listOf(fl180, fl340), defaultLevel = "fl340"))["icon-rotate"] as Expression

        zoomSteps(rotate).map { it.second } shouldBe listOf("jet_from", "b_dir", "jet_from", "jet_from").map {
            listOf("to-number", listOf("get", it))
        }
    }

    @Test
    fun `without a listed default a band the catalog doesn't list shows its first level`() {
        val rotate = properties(wind(levels = listOf(fl180, fl340), defaultLevel = "fl390"))["icon-rotate"] as Expression

        zoomSteps(rotate).map { it.second } shouldBe listOf("jet_from", "b_dir", "b_dir", "b_dir").map {
            listOf("to-number", listOf("get", it))
        }
    }

    private fun properties(wind: OverlaySpec.Wind): Map<String, Any?> =
        WindBarbs.layerProperties(wind).associate { it.name to it.value }

    /** (zoom the output starts at, null for the first; output) */
    private fun zoomSteps(expression: Expression): List<Pair<Double?, Any?>> {
        val steps = expression.toArray().deep() as List<*>
        steps[0] shouldBe "step"
        steps[1] shouldBe listOf("zoom")
        return listOf(null to steps[2]) + steps.drop(3).chunked(2).map { (zoom, output) ->
            (zoom as Number).toDouble() to output
        }
    }

    private fun assertImage(image: Any?, speedProperty: String) {
        image as List<*>
        image.size shouldBe 4
        image[0] shouldBe "case"
        image[1] shouldBe listOf("==", listOf("get", "hemisphere"), "s")
        assertSteps(image[2], speedProperty, southern = true)
        assertSteps(image[3], speedProperty, southern = false)
    }

    private fun assertSteps(steps: Any?, speedProperty: String, southern: Boolean) {
        steps as List<*>
        fun name(knots: Int) = if (southern) "apl-wind-barb-$knots-s" else "apl-wind-barb-$knots"

        steps[0] shouldBe "step"
        steps[1] shouldBe listOf("to-number", listOf("get", speedProperty))
        steps[2] shouldBe name(0)
        val stops = steps.drop(3).chunked(2)
        stops.first() shouldBe listOf(2.5, name(5))
        stops.last() shouldBe listOf(247.5, name(250))
        stops shouldBe (5..250 step 5).map { listOf(it - 2.5, name(it)) }
    }

    private fun Any?.deep(): Any? = if (this is Array<*>) map { it.deep() } else this
}

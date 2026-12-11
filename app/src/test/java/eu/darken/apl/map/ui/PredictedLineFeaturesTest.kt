package eu.darken.apl.map.ui

import eu.darken.apl.common.flight.PathPoint
import eu.darken.apl.map.core.PredictedLine
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PredictedLineFeaturesTest {

    private fun p(lat: Double, lon: Double) = PathPoint(lat, lon)

    /**
     * Along the equator eastward, nothing observed between longitude 3 and 6, the destination at 11. Edges:
     * 0-2 in the first segment, 3 the gap, 4-7 in the second.
     */
    private val path = PredictedLine.Path(
        hex = "abc123",
        callsign = "DLH1",
        segments = listOf(
            listOf(p(0.0, 0.0), p(0.0, 1.0), p(0.0, 2.0), p(0.0, 3.0)),
            listOf(p(0.0, 6.0), p(0.0, 7.0), p(0.0, 8.0), p(0.0, 9.0), p(0.0, 10.0)),
        ),
        destination = p(0.0, 11.0),
    )

    private val Feature.kind: String get() = getStringProperty(PROP_KIND)
    private val Feature.line: List<Point> get() = (geometry() as LineString).coordinates()
    private val Feature.point: Point get() = geometry() as Point

    @Test
    fun `the line from the aircraft comes first, then the later lines, then the end marker`() {
        val features = PredictedLineFeatures().features(path, 0.05, 1.5)

        features.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED_END)
        features[0].line.map { it.longitude() } shouldBe listOf(1.5, 2.0, 3.0)
        features[0].line.first().latitude() shouldBe 0.05
        features[1].line.map { it.longitude() } shouldBe listOf(6.0, 7.0, 8.0, 9.0, 10.0)
        features[2].line.map { it.longitude() } shouldBe listOf(10.0, 11.0)
        features[3].point.longitude() shouldBe 11.0
        features[3].point.latitude() shouldBe 0.0
    }

    @Test
    fun `on the same edge only the line from the aircraft is built again`() {
        val drawing = PredictedLineFeatures()
        val before = drawing.features(path, 0.05, 1.5)
        val after = drawing.features(path, 0.05, 1.6)

        after[0] shouldNotBeSameInstanceAs before[0]
        after[0].line.first().longitude() shouldBe 1.6
        after[1] shouldBeSameInstanceAs before[1]
        after[2] shouldBeSameInstanceAs before[2]
        after[3] shouldBeSameInstanceAs before[3]
    }

    @Test
    fun `on the same edge the remaining points of the line from the aircraft are reused`() {
        val long = PredictedLine.Path(
            hex = "abc123",
            callsign = "DLH1",
            segments = listOf(List(50) { i -> p(0.0, i * 0.1) }),
            destination = null,
        )
        val drawing = PredictedLineFeatures()
        // Both on edge 3, between longitude 0.3 and 0.4
        val before = drawing.features(long, 0.01, 0.33)[0].line
        val after = drawing.features(long, 0.01, 0.37)[0].line

        after.first().longitude() shouldBe 0.37
        after.size shouldBe before.size
        after.drop(1).zip(before.drop(1)).forEach { (a, b) -> a shouldBeSameInstanceAs b }
    }

    @Test
    fun `passing the first point on the first edge drops it, then the rest is reused until the next edge`() {
        val short = PredictedLine.Path(
            hex = "abc123",
            callsign = "DLH1",
            segments = listOf(listOf(p(0.0, 0.0), p(0.0, 1.0), p(0.0, 2.0))),
            destination = null,
        )
        val drawing = PredictedLineFeatures()

        // All three on edge 0, the first one still before its start
        val before = drawing.features(short, 0.01, -0.1)[0].line
        before.map { it.longitude() } shouldBe listOf(-0.1, 0.0, 1.0, 2.0)

        val past = drawing.features(short, 0.01, 0.1)[0].line
        past.map { it.longitude() } shouldBe listOf(0.1, 1.0, 2.0)

        val further = drawing.features(short, 0.01, 0.2)[0].line
        further.map { it.longitude() } shouldBe listOf(0.2, 1.0, 2.0)
        further.drop(1).zip(past.drop(1)).forEach { (a, b) -> a shouldBeSameInstanceAs b }

        val nextEdge = drawing.features(short, 0.01, 1.5)[0].line
        nextEdge.map { it.longitude() } shouldBe listOf(1.5, 2.0)
        nextEdge.last() shouldNotBeSameInstanceAs further.last()
    }

    /** A first segment of the single cut point at longitude 4.3, nothing observed until 6. */
    private val cutPath = PredictedLine.Path(
        hex = "abc123",
        callsign = "DLH1",
        segments = listOf(
            listOf(p(0.0, 4.3)),
            listOf(p(0.0, 6.0), p(0.0, 7.0), p(0.0, 8.0), p(0.0, 9.0), p(0.0, 10.0)),
        ),
        destination = p(0.0, 10.0),
    )

    @Test
    fun `before a single cut point the line from the aircraft ends at it and the next segment is reused`() {
        val drawing = PredictedLineFeatures()
        val before = drawing.features(cutPath, 0.0, 4.0)
        val after = drawing.features(cutPath, 0.0, 4.1)

        listOf(before, after).forEach { features ->
            features.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED_END)
            features[1].line.map { it.longitude() } shouldBe listOf(6.0, 7.0, 8.0, 9.0, 10.0)
            features[2].point.longitude() shouldBe 10.0
        }
        before[0].line.map { it.longitude() } shouldBe listOf(4.0, 4.3)
        after[0].line.map { it.longitude() } shouldBe listOf(4.1, 4.3)
        after[1] shouldBeSameInstanceAs before[1]
        after[2] shouldBeSameInstanceAs before[2]
    }

    @Test
    fun `passing a single cut point joins the aircraft to the next segment without drawing it twice`() {
        val drawing = PredictedLineFeatures()
        drawing.features(cutPath, 0.0, 4.0)

        val past = drawing.features(cutPath, 0.0, 5.0)
        past.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED_END)
        past[0].line.map { it.longitude() } shouldBe listOf(5.0, 6.0, 7.0, 8.0, 9.0, 10.0)
        past[1].point.longitude() shouldBe 10.0
    }

    @Test
    fun `the line from the aircraft stays continuous across the antimeridian when its points are reused`() {
        val line = PredictedLine.Path(
            hex = "abc123",
            callsign = "DLH1",
            segments = listOf(listOf(p(10.0, 179.0), p(10.0, 179.5), p(10.0, -179.5), p(10.0, -179.0))),
            destination = null,
        )
        val drawing = PredictedLineFeatures()

        // Both between 179.5 and -179.5, on either side of the antimeridian
        val west = drawing.features(line, 10.0, 179.9)
        val east = drawing.features(line, 10.0, -179.9)

        listOf(west, east).forEach { features ->
            features.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED_END)
            val points = features[0].line
            points.size shouldBe 3
            points.zipWithNext { a, b -> abs(b.longitude() - a.longitude()) }.forEach { it shouldBeLessThan 1.0 }
            features[1].point.longitude() shouldBe points.last().longitude()
        }
        west[0].line.first().longitude() shouldBe (-180.1 plusOrMinus 1e-9)
        east[0].line.first().longitude() shouldBe -179.9
        east[0].line.drop(1).zip(west[0].line.drop(1)).forEach { (a, b) -> a shouldBeSameInstanceAs b }
    }

    @Test
    fun `on another edge the later lines are built again`() {
        val drawing = PredictedLineFeatures()
        val before = drawing.features(path, 0.05, 1.5)
        val after = drawing.features(path, 0.05, 7.5)

        after.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED_END)
        after[0].line.map { it.longitude() } shouldBe listOf(7.5, 8.0, 9.0, 10.0)
        after[1].line.map { it.longitude() } shouldBe listOf(10.0, 11.0)
        after[1] shouldNotBeSameInstanceAs before[2]
    }

    @Test
    fun `the same line searches on from the aircraft's last edge`() {
        val drawing = PredictedLineFeatures()
        drawing.features(path, 0.05, 7.5)

        // Edge 5 and later only: the start of edge 5 is still ahead
        drawing.features(path, 0.05, 1.5)[0].line.map { it.longitude() } shouldBe listOf(1.5, 7.0, 8.0, 9.0, 10.0)
    }

    @Test
    fun `another line, also an equal one, searches from the first edge`() {
        val drawing = PredictedLineFeatures()
        drawing.features(path, 0.05, 7.5)

        val features = drawing.features(path.copy(), 0.05, 1.5)

        features[0].line.map { it.longitude() } shouldBe listOf(1.5, 2.0, 3.0)
        features.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED, KIND_PREDICTED_END)
    }

    @Test
    fun `a line across the antimeridian continues past 180 and its end marker with it`() {
        val line = PredictedLine.GreatCircle(hex = "abc123", callsign = "DLH1", destination = p(0.0, -179.0))

        val features = PredictedLineFeatures().features(line, 0.0, 179.5)

        features.map { it.kind } shouldBe listOf(KIND_PREDICTED, KIND_PREDICTED_END)
        val longitudes = features[0].line.map { it.longitude() }
        longitudes.first() shouldBe 179.5
        longitudes.last() shouldBe (181.0 plusOrMinus 1e-9)
        longitudes.zipWithNext { a, b -> abs(b - a) }.forEach { it shouldBeLessThan 1.0 }
        features[1].point.longitude() shouldBe (181.0 plusOrMinus 1e-9)
    }

    @Test
    fun `an aircraft at its destination gets no features`() {
        val line = PredictedLine.GreatCircle(hex = "abc123", callsign = "DLH1", destination = p(0.0, 11.0))

        PredictedLineFeatures().features(line, 0.0, 11.0).shouldBeEmpty()
    }

    @Test
    fun `without a line and none drawn nothing is due`() {
        val drawing = PredictedLineFeatures()

        drawing.isDue(null, moved = true) shouldBe false
        drawing.isDue(null, moved = false) shouldBe false
    }

    @Test
    fun `a line not drawn yet is due`() {
        PredictedLineFeatures().isDue(path, moved = false) shouldBe true
    }

    @Test
    fun `a drawn line is due again only when the aircraft moved`() {
        val drawing = PredictedLineFeatures().apply { written = path }

        drawing.isDue(path, moved = false) shouldBe false
        drawing.isDue(path, moved = true) shouldBe true
    }

    @Test
    fun `another line is due, also an equal one`() {
        val drawing = PredictedLineFeatures().apply { written = path }

        drawing.isDue(path.copy(), moved = false) shouldBe true
    }

    @Test
    fun `a drawn line that went away is due once`() {
        val drawing = PredictedLineFeatures().apply { written = path }

        drawing.isDue(null, moved = false) shouldBe true
        drawing.written = null
        drawing.isDue(null, moved = false) shouldBe false
    }
}

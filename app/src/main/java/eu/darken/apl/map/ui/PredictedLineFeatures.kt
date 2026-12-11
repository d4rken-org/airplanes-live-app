package eu.darken.apl.map.ui

import eu.darken.apl.common.flight.PathPoint
import eu.darken.apl.map.core.PredictedLine
import eu.darken.apl.map.core.PredictedLineShape
import eu.darken.apl.map.core.predictedLineShape
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * The features of a [PredictedLine] on the trail head's source, one line feature per line and a marker at its end,
 * for the frames of one drawing loop. Called on every frame the aircraft moves, so of a server path only the
 * aircraft's own point is new each time. The rest of the line from it is built again when the line or the path
 * point it continues with changes; the lines after it and their end marker when the line, the aircraft's edge or
 * that path point changes. A great circle's line from the aircraft depends on where it is and is built on every call.
 */
internal class PredictedLineFeatures {
    private var line: PredictedLine? = null
    private var edgeIndex = 0
    private var restEdge = NO_EDGE
    private var restVertex = PredictedLineShape.NO_VERTEX
    private var rest: List<Feature> = emptyList()
    private var restEnd: Feature? = null

    // The line from the aircraft without the aircraft, unwrapped from its own start
    private var tailEdge = NO_EDGE
    private var tailVertex = PredictedLineShape.NO_VERTEX
    private var tail: List<Point> = emptyList()

    /** The line the last write of the source drew, null once a write drew none. */
    var written: PredictedLine? = null

    /** Whether the source needs a write for [predicted], apart from what the trail head needs. */
    fun isDue(predicted: PredictedLine?, moved: Boolean): Boolean =
        if (predicted != null) moved || predicted !== written else written != null

    fun features(predicted: PredictedLine, latitude: Double, longitude: Double): List<Feature> {
        if (predicted !== line) {
            line = predicted
            edgeIndex = 0
            restEdge = NO_EDGE
            tailEdge = NO_EDGE
        }
        val shape = predictedLineShape(predicted, latitude, longitude, hint = edgeIndex)
        edgeIndex = shape.edgeIndex
        val lines = shape.lines
        if (lines.isEmpty()) return emptyList()
        if (shape.edgeIndex != restEdge || shape.firstVertex != restVertex) {
            rest = lines.drop(1).map { lineFeature(it) }
            restEnd = rest.lastOrNull()?.let { endFeature(it) }
            restEdge = shape.edgeIndex
            restVertex = shape.firstVertex
        }
        val first = if (shape.firstVertex != PredictedLineShape.NO_VERTEX) {
            if (shape.edgeIndex != tailEdge || shape.firstVertex != tailVertex) {
                val points = lines.first().drop(1)
                tail = lineOf(points.map { it.latitude }, points.map { it.longitude }).coordinates()
                tailEdge = shape.edgeIndex
                tailVertex = shape.firstVertex
            }
            fromAircraft(latitude, longitude, tail)
        } else {
            lineFeature(lines.first())
        }
        val end = restEnd ?: endFeature(first)
        return ArrayList<Feature>(rest.size + 2).apply {
            add(first)
            addAll(rest)
            add(end)
        }
    }

    // Each line unwrapped on its own, from its own start
    private fun lineFeature(points: List<PathPoint>): Feature =
        Feature.fromGeometry(lineOf(points.map { it.latitude }, points.map { it.longitude })).apply {
            addStringProperty(PROP_KIND, KIND_PREDICTED)
        }

    // The aircraft shifted by whole turns to within 180 degrees of the tail's start: 179.9 before -179.5 is -180.1
    private fun fromAircraft(latitude: Double, longitude: Double, tail: List<Point>): Feature {
        val anchor = tail.first().longitude()
        var lon = longitude
        while (lon - anchor > 180.0) lon -= 360.0
        while (lon - anchor < -180.0) lon += 360.0
        val points = ArrayList<Point>(tail.size + 1)
        points.add(Point.fromLngLat(lon, latitude))
        points.addAll(tail)
        return Feature.fromGeometry(LineString.fromLngLats(points)).apply {
            addStringProperty(PROP_KIND, KIND_PREDICTED)
        }
    }

    // On the last line's own end, which may be unwrapped past ±180
    private fun endFeature(lastLine: Feature): Feature =
        Feature.fromGeometry((lastLine.geometry() as LineString).coordinates().last()).apply {
            addStringProperty(PROP_KIND, KIND_PREDICTED_END)
        }

    private companion object {
        const val NO_EDGE = -1
    }
}

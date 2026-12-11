package eu.darken.apl.map.core

import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.PathPoint
import eu.darken.apl.common.flight.PredictedPath
import eu.darken.apl.common.flight.RouteProgress
import eu.darken.apl.common.geo.Spherical
import eu.darken.apl.main.core.aircraft.AircraftHex
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil

/** The line drawn from the selected aircraft toward its destination. [callsign] is trimmed and uppercased. */
sealed interface PredictedLine {
    val hex: AircraftHex
    val callsign: String

    /** A path flown earlier toward the same destination. [destination] is null when its coordinates are unknown. */
    data class Path(
        override val hex: AircraftHex,
        override val callsign: String,
        val segments: List<List<PathPoint>>,
        val destination: PathPoint?,
    ) : PredictedLine

    data class GreatCircle(
        override val hex: AircraftHex,
        override val callsign: String,
        val destination: PathPoint,
    ) : PredictedLine
}

/**
 * The server's path when the aircraft is airborne on it and flying along it, else the great circle to the
 * destination when the aircraft is airborne toward it, else nothing. Near the destination the heading isn't
 * checked: approaches turn.
 */
fun predictedLine(
    hex: AircraftHex,
    callsign: String?,
    route: FlightRoute?,
    progress: RouteProgress,
    latitude: Double?,
    longitude: Double?,
    trackDegrees: Double?,
    onGround: Boolean?,
    serverPath: PredictedPath?,
    enabled: Boolean,
    isPro: Boolean,
    replaying: Boolean,
): PredictedLine? {
    if (!enabled || !isPro || replaying) return null
    val normalizedCallsign = callsign?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
    val destinationAirport = route?.destination ?: return null
    if (latitude == null || longitude == null || !Spherical.isValid(latitude, longitude)) return null
    val track = trackDegrees?.takeIf { it.isFinite() }

    val destination = run {
        val lat = destinationAirport.latitude ?: return@run null
        val lon = destinationAirport.longitude ?: return@run null
        if (Spherical.isValid(lat, lon)) PathPoint(lat, lon) else null
    }
    val nearDestination = destination != null &&
            Spherical.haversineDistanceM(latitude, longitude, destination.latitude, destination.longitude) <=
            PredictedLineLimits.NEAR_DESTINATION_M

    if (serverPath != null &&
        serverPath.destinationIcao.trim().equals(destinationAirport.icaoCode.trim(), ignoreCase = true) &&
        onGround == false
    ) {
        val nearest = nearestEdge(serverPath.segments, latitude, longitude, hint = 0)
        if (nearest != null && nearest.distanceM <= PredictedLineLimits.PATH_MAX_DISTANCE_M) {
            val along = nearDestination ||
                    track != null && isHeadingAlong(track, courseAt(nearest, latitude, longitude))
            if (along) return PredictedLine.Path(hex, normalizedCallsign, serverPath.segments, destination)
        }
    }

    if (progress is RouteProgress.Airborne && destination != null) {
        val toward = nearDestination || track != null && isHeadingAlong(
            track,
            Spherical.bearingRad(latitude, longitude, destination.latitude, destination.longitude),
        )
        if (toward) return PredictedLine.GreatCircle(hex, normalizedCallsign, destination)
    }

    return null
}

/**
 * Latitude and longitude as given, not unwrapped across the date line. [lines] has no line of fewer than 2
 * points. [edgeIndex] is the path edge the aircraft is on, the number of edges once the aircraft is past the
 * path's last point, and 0 for a great circle. [firstVertex] is the path point the first line continues with
 * after the aircraft, counted like the edges, see [predictedLineShape]; [NO_VERTEX] when that line doesn't
 * continue on the path.
 */
data class PredictedLineShape(
    val lines: List<List<PathPoint>>,
    val edgeIndex: Int,
    val firstVertex: Int = NO_VERTEX,
) {
    val end: PathPoint? get() = lines.lastOrNull()?.lastOrNull()

    companion object {
        const val NO_VERTEX = -1
    }
}

/**
 * Edge `i` of a [PredictedLine.Path] joins point `i` to point `i + 1`, counting the points of all segments
 * as one sequence. Between two segments that is a chord across the gap: it decides where the aircraft is but
 * is never drawn. Only edges from [hint] on are searched, so pass the last [PredictedLineShape.edgeIndex]
 * back. All lines but the first depend only on [line] and the returned [PredictedLineShape.edgeIndex] and
 * [PredictedLineShape.firstVertex], the first line's points after the aircraft only on [line] and the returned
 * [PredictedLineShape.firstVertex].
 *
 * Example, segments `[A, B, C]` and `[D, E]`, destination `Z` far from `E`:
 * - aircraft between B and C: `[aircraft, C]`, `[D, E]`, `[E, Z]`
 * - aircraft in the gap between C and D: `[aircraft, D, E]`, `[E, Z]`
 * - aircraft past E: `[aircraft, Z]`
 *
 * Segments `[J]` and `[D, E]`, a first segment of the single point the aircraft's line joins:
 * - aircraft before J: `[aircraft, J]`, `[D, E]`, `[E, Z]`
 * - aircraft past J: `[aircraft, D, E]`, `[E, Z]`
 */
fun predictedLineShape(line: PredictedLine, planeLat: Double, planeLon: Double, hint: Int = 0): PredictedLineShape =
    when (line) {
        is PredictedLine.Path -> pathShape(line, planeLat, planeLon, hint)
        is PredictedLine.GreatCircle -> greatCircleShape(line.destination, planeLat, planeLon)
    }

object PredictedLineLimits {
    /** Farther from the server's path than this, the aircraft isn't flying it. */
    const val PATH_MAX_DISTANCE_M = 25_000.0

    /** Track and direction of travel further apart than this mean the aircraft is flying elsewhere. */
    const val MAX_HEADING_OFF_DEGREES = 90.0

    const val NEAR_DESTINATION_M = 40_000.0

    /** A path ending closer to the destination than this isn't extended to it. */
    const val CONNECTOR_MIN_M = 5_000.0

    const val GREAT_CIRCLE_STEP_M = 50_000.0
    const val GREAT_CIRCLE_MAX_POINTS = 128

    /** Closer than this counts as the same point, e.g. the aircraft on the path's last point draws no line to it. */
    const val SAME_POINT_M = 1.0
}

private fun isHeadingAlong(trackDegrees: Double, bearingRad: Double): Boolean {
    val difference = abs(trackDegrees - Math.toDegrees(bearingRad)) % 360.0
    // 350 and 10 degrees are 20 apart
    val smallest = if (difference > 180.0) 360.0 - difference else difference
    return smallest <= PredictedLineLimits.MAX_HEADING_OFF_DEGREES + HEADING_TOLERANCE_DEGREES
}

// Rounding in the projected point, e.g. 90.00000000000023 for an exact right angle
private const val HEADING_TOLERANCE_DEGREES = 1e-6

/**
 * The edge's course where the aircraft is abeam of it. A long chord at high latitude changes course a lot along the
 * way, e.g. from (70, -60) to (70, 60): about 32 degrees at its start, 143 at 90% of the way.
 */
private fun courseAt(edge: NearestEdge, lat: Double, lon: Double): Double {
    val start = edge.start
    val end = edge.end
    val lengthM = Spherical.haversineDistanceM(start.latitude, start.longitude, end.latitude, end.longitude)
    val (footLat, footLon) = if (lengthM < PredictedLineLimits.SAME_POINT_M) {
        start.latitude to start.longitude
    } else {
        val alongM = Spherical.alongTrackM(start.latitude, start.longitude, end.latitude, end.longitude, lat, lon)
            .coerceIn(0.0, lengthM)
        Spherical.intermediate(start.latitude, start.longitude, end.latitude, end.longitude, alongM / lengthM)
    }
    val toEndM = Spherical.haversineDistanceM(footLat, footLon, end.latitude, end.longitude)
    if (toEndM > PredictedLineLimits.SAME_POINT_M) {
        return Spherical.bearingRad(footLat, footLon, end.latitude, end.longitude)
    }
    // At the end the course from it would point nowhere, the course arriving there is the one back reversed
    val arriving = Spherical.bearingRad(end.latitude, end.longitude, start.latitude, start.longitude) + PI
    return if (arriving > PI) arriving - 2 * PI else arriving
}

private fun pathShape(line: PredictedLine.Path, planeLat: Double, planeLon: Double, hint: Int): PredictedLineShape {
    val segments = line.segments
    val nearest = nearestEdge(segments, planeLat, planeLon, hint)
        ?: return PredictedLineShape(pastEndLines(line.destination, planeLat, planeLon), 0)

    val start = nearest.start
    val end = nearest.end
    val lengthM = Spherical.haversineDistanceM(start.latitude, start.longitude, end.latitude, end.longitude)
    val alongM = if (lengthM < PredictedLineLimits.SAME_POINT_M) {
        0.0
    } else {
        Spherical.alongTrackM(start.latitude, start.longitude, end.latitude, end.longitude, planeLat, planeLon)
    }

    if (nearest.index == nearest.edgeCount - 1 && alongM >= lengthM - PredictedLineLimits.SAME_POINT_M) {
        return PredictedLineShape(pastEndLines(line.destination, planeLat, planeLon), nearest.edgeCount)
    }

    // Behind the edge's start, that start is still ahead. Not across a gap, except to a first segment of a single
    // point: the aircraft's line joins that point, and nothing is drawn across the gap after it.
    val beforeJoinPoint = nearest.index == 0 && nearest.endPosition == 0 && segments[0].size == 1 && alongM <= 0
    val aheadSegment = if (beforeJoinPoint) 0 else nearest.endSegment
    val aheadPosition = when {
        beforeJoinPoint -> 0
        alongM < 0 && nearest.endPosition > 0 -> nearest.endPosition - 1
        else -> nearest.endPosition
    }

    var firstVertex = aheadPosition
    for (s in 0 until aheadSegment) firstVertex += segments[s].size

    val firstSegment = segments[aheadSegment]
    val first = ArrayList<PathPoint>(firstSegment.size - aheadPosition + 1)
    first.add(PathPoint(planeLat, planeLon))
    for (i in aheadPosition until firstSegment.size) first.add(firstSegment[i])

    val lines = ArrayList<List<PathPoint>>(segments.size - aheadSegment + 1)
    lines.add(first)
    for (s in aheadSegment + 1 until segments.size) {
        if (segments[s].size >= 2) lines.add(segments[s])
    }

    val destination = line.destination
    val last = lines.last().last()
    if (destination != null &&
        Spherical.haversineDistanceM(last.latitude, last.longitude, destination.latitude, destination.longitude) >
        PredictedLineLimits.CONNECTOR_MIN_M
    ) {
        lines.add(listOf(last, destination))
    }

    return PredictedLineShape(lines, nearest.index, firstVertex)
}

private fun pastEndLines(destination: PathPoint?, planeLat: Double, planeLon: Double): List<List<PathPoint>> {
    if (destination == null) return emptyList()
    val distanceM = Spherical.haversineDistanceM(planeLat, planeLon, destination.latitude, destination.longitude)
    if (distanceM <= PredictedLineLimits.CONNECTOR_MIN_M) return emptyList()
    return listOf(listOf(PathPoint(planeLat, planeLon), destination))
}

private fun greatCircleShape(destination: PathPoint, planeLat: Double, planeLon: Double): PredictedLineShape {
    val distanceM = Spherical.haversineDistanceM(planeLat, planeLon, destination.latitude, destination.longitude)
    if (distanceM <= PredictedLineLimits.SAME_POINT_M) return PredictedLineShape(emptyList(), 0)

    val steps = ceil(distanceM / PredictedLineLimits.GREAT_CIRCLE_STEP_M).toInt()
        .coerceIn(1, PredictedLineLimits.GREAT_CIRCLE_MAX_POINTS - 1)
    val points = ArrayList<PathPoint>(steps + 1)
    points.add(PathPoint(planeLat, planeLon))
    for (step in 1 until steps) {
        val (lat, lon) = Spherical.intermediate(
            planeLat, planeLon, destination.latitude, destination.longitude, step.toDouble() / steps,
        )
        points.add(PathPoint(lat, lon))
    }
    // The destination exactly, not an interpolated point near it
    points.add(destination)
    return PredictedLineShape(listOf(points), 0)
}

/** Edge [index] ends at `segments[endSegment][endPosition]`, a gap's chord when [endPosition] is 0. */
private class NearestEdge(
    val index: Int,
    val edgeCount: Int,
    val distanceM: Double,
    val start: PathPoint,
    val end: PathPoint,
    val endSegment: Int,
    val endPosition: Int,
)

/** Ties go to the earlier edge, so a waypoint flown twice doesn't jump ahead. Null without any edge. */
private fun nearestEdge(segments: List<List<PathPoint>>, lat: Double, lon: Double, hint: Int): NearestEdge? {
    var pointCount = 0
    for (s in segments.indices) pointCount += segments[s].size
    val edgeCount = pointCount - 1
    if (edgeCount < 1) return null
    val from = hint.coerceIn(0, edgeCount - 1)

    var bestIndex = -1
    var bestDistance = Double.POSITIVE_INFINITY
    var bestStart: PathPoint? = null
    var bestEndSegment = 0
    var bestEndPosition = 0

    var previous: PathPoint? = null
    // Index of the next point in the flat sequence; the edge ending at point k is edge k - 1
    var flat = 0
    for (s in segments.indices) {
        val segment = segments[s]
        if (segment.isEmpty()) continue
        if (flat + segment.size - 1 <= from) {
            previous = segment[segment.size - 1]
            flat += segment.size
            continue
        }
        for (p in segment.indices) {
            val point = segment[p]
            val edge = flat - 1
            if (previous != null && edge >= from) {
                val distance = distanceToEdgeM(previous, point, lat, lon)
                if (distance < bestDistance) {
                    bestIndex = edge
                    bestDistance = distance
                    bestStart = previous
                    bestEndSegment = s
                    bestEndPosition = p
                }
            }
            previous = point
            flat++
        }
    }
    if (bestIndex < 0 || bestStart == null) return null

    return NearestEdge(
        index = bestIndex,
        edgeCount = edgeCount,
        distanceM = bestDistance,
        start = bestStart,
        end = segments[bestEndSegment][bestEndPosition],
        endSegment = bestEndSegment,
        endPosition = bestEndPosition,
    )
}

/** Distance to the nearest point of the edge itself, not of the great circle it lies on. */
private fun distanceToEdgeM(start: PathPoint, end: PathPoint, lat: Double, lon: Double): Double {
    val lengthM = Spherical.haversineDistanceM(start.latitude, start.longitude, end.latitude, end.longitude)
    if (lengthM < PredictedLineLimits.SAME_POINT_M) {
        return Spherical.haversineDistanceM(start.latitude, start.longitude, lat, lon)
    }
    val alongM = Spherical.alongTrackM(start.latitude, start.longitude, end.latitude, end.longitude, lat, lon)
    return when {
        alongM < 0 -> Spherical.haversineDistanceM(start.latitude, start.longitude, lat, lon)
        alongM > lengthM -> Spherical.haversineDistanceM(end.latitude, end.longitude, lat, lon)
        else -> abs(Spherical.crossTrackM(start.latitude, start.longitude, end.latitude, end.longitude, lat, lon))
    }
}

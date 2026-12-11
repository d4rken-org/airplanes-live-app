package eu.darken.apl.common.flight

import java.time.Instant

data class PathPoint(val latitude: Double, val longitude: Double)

/**
 * [segments] in flight order toward [destinationIcao]. The first may hold a single point, where the aircraft's line
 * joins; every later one has at least 2 points. Nothing was observed between two consecutive segments. [flownAt] is
 * when this path was flown.
 */
data class PredictedPath(
    val segments: List<List<PathPoint>>,
    val flownAt: Instant,
    val destinationIcao: String,
)

/** Times ending in `Elapsed` are `MonotonicClock` milliseconds. */
sealed interface PredictedPathResult {
    data class Found(val path: PredictedPath, val fetchedAtElapsed: Long) : PredictedPathResult

    /** No path. [fetchedAtElapsed] is null when this is not a server answer, e.g. nothing could be asked. */
    data class None(val fetchedAtElapsed: Long?) : PredictedPathResult

    /** Unknown for now, worth asking again from [retryAtElapsed] on. */
    data class Unavailable(val retryAtElapsed: Long) : PredictedPathResult
}

package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.ReplayDay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * When a replay's aircraft besides the highlighted one go to the traffic layer. Every write lays the layer out
 * anew, so frames write them at most every [intervalMs], and while playing only once one moved about a dp or looks
 * different, e.g. turned or its [label] reads otherwise. Another day writes them at once, so does a frame playback
 * rests on (a sighting, or an hour still loading), no frame follows it soon. A frame held back while paused, e.g.
 * dragging the scrubber, is written by [flush] at [trailingAt]; playing on drops it.
 */
internal class ReplayPlanes(
    private val intervalMs: Long = REPLAY_PLANES_INTERVAL_MS,
    /**
     * The text the layer shows next to a plane, none without labels. Until [reset] it must give the same text for
     * planes that differ only in position.
     */
    private val label: (MapPlane) -> String = { "" },
) {

    private var written: List<MapPlane>? = null
    private var day: ReplayDay? = null
    private var writtenAt = 0L
    private var pending: List<MapPlane>? = null
    private var pendingCursor: Long? = null
    private var flushed: List<MapPlane>? = null

    /**
     * The cursor of the frame whose planes were handed out to be written last, or of a later one with the very same
     * planes. Null before any.
     */
    var writtenCursor: Long? = null
        private set

    /** The day of [writtenCursor]. */
    val writtenDay: ReplayDay? get() = day

    // What the layer held before the frame in [flushed], until it is written, see [commit]
    private var beforeFlush: List<MapPlane>? = null
    private var beforeFlushAt = 0L
    private var beforeFlushCursor: Long? = null

    // The labels of the planes in [labelsOf], formatted once a later frame needs to compare with them
    private var labelsOf: List<MapPlane>? = null
    private val labels = HashMap<AircraftHex, String>()

    /** The layer holds something else now, the next replay frame writes its planes. */
    fun reset() {
        written = null
        day = null
        pending = null
        pendingCursor = null
        flushed = null
        writtenCursor = null
        beforeFlush = null
        beforeFlushCursor = null
        labelsOf = null
        labels.clear()
    }

    /**
     * The planes to write at [now] (elapsed ms), null to leave what the layer shows. [metersPerDp] is what one dp
     * of the map spans now, 0 counts every move.
     */
    fun next(replay: MapAircraftProvider.Replay, now: Long, metersPerDp: Double = 0.0): List<MapPlane>? {
        val planes = replay.planes
        if (replay.playback != null) {
            // Playing on, a position held back before is behind what is shown, and one still on its way never arrives
            pending = null
            pendingCursor = null
            flushed?.let {
                written = beforeFlush
                writtenAt = beforeFlushAt
                writtenCursor = beforeFlushCursor
                flushed = null
                beforeFlush = null
                beforeFlushCursor = null
            }
        }
        val written = written
        val due = when {
            written == null || replay.sessionDay != day -> true
            planes == written -> {
                pending = null
                pendingCursor = null
                // What the layer shows is right for this cursor too
                writtenCursor = replay.cursor
                false
            }

            replay.holding || replay.buffering -> true
            now - writtenAt < intervalMs -> false
            replay.playback == null -> true
            else -> moved(written, planes, metersPerDp)
        }
        if (!due) {
            // Paused, nothing may come after this frame
            if (replay.playback == null && planes != written) {
                pending = planes
                pendingCursor = replay.cursor
            }
            return null
        }
        return write(planes, replay.sessionDay, now, replay.cursor)
    }

    /** When [flush] writes a held back frame, null without one. */
    fun trailingAt(): Long? = pending?.let { writtenAt + intervalMs }

    /** The held back frame's planes, to write at [now] and then [commit]; null without one. */
    fun flush(now: Long): List<MapPlane>? {
        val planes = pending ?: return null
        val before = written
        val beforeAt = writtenAt
        val beforeCursor = writtenCursor
        return write(planes, day, now, pendingCursor).also {
            flushed = it
            beforeFlush = before
            beforeFlushAt = beforeAt
            beforeFlushCursor = beforeCursor
        }
    }

    /** Whether [planes] from [flush] are still to be written: nothing was written or played since. */
    fun isLatest(planes: List<MapPlane>): Boolean = written === planes && flushed === planes

    /** [planes] from [flush] are on the layer: playing on keeps them as what it shows. */
    fun commit(planes: List<MapPlane>) {
        if (flushed !== planes) return
        flushed = null
        beforeFlush = null
        beforeFlushCursor = null
    }

    private fun write(planes: List<MapPlane>, on: ReplayDay?, now: Long, cursor: Long?): List<MapPlane> {
        written = planes
        day = on
        writtenAt = now
        writtenCursor = cursor
        pending = null
        pendingCursor = null
        flushed = null
        beforeFlush = null
        beforeFlushCursor = null
        return planes
    }

    /** Whether one of [after] moved about a dp from [before], or looks different there besides where it is. */
    private fun moved(before: List<MapPlane>, after: List<MapPlane>, metersPerDp: Double): Boolean {
        if (before.size != after.size) return true
        if (labelsOf !== before) {
            labelsOf = before
            labels.clear()
        }
        val previous = before.associateBy { it.hex }
        return after.any { plane ->
            val last = previous[plane.hex] ?: return@any true
            metersBetween(last, plane) >= metersPerDp || plane.look() != last.look() || relabelled(last, plane)
        }
    }

    // Formatting costs more than comparing, and [look] already compares every other label input exactly
    private fun relabelled(last: MapPlane, plane: MapPlane): Boolean {
        if (plane.altitudeFt == last.altitudeFt) return false
        return label(plane) != labels.getOrPut(last.hex) { label(last) }
    }

    /**
     * What the layer draws of a plane besides its position and [label]: icon, rotation and colour, altitude to
     * [LOOK_ALTITUDE_FT] and angles to whole degrees.
     */
    private fun MapPlane.look(): MapPlane = copy(
        latitude = 0.0,
        longitude = 0.0,
        altitudeFt = altitudeFt?.let { it / LOOK_ALTITUDE_FT },
        trackDegrees = trackDegrees?.roundToInt()?.toFloat(),
        headingDegrees = headingDegrees?.roundToInt()?.toFloat(),
        bearingDegrees = bearingDegrees?.roundToInt()?.toFloat(),
    )

    private fun metersBetween(a: MapPlane, b: MapPlane): Double {
        val dLat = (b.latitude - a.latitude) * METERS_PER_DEGREE
        val dLon = normalizedDegrees(b.longitude - a.longitude) * METERS_PER_DEGREE * cos(Math.toRadians(a.latitude))
        return sqrt(dLat * dLat + dLon * dLon)
    }

    private fun normalizedDegrees(degrees: Double): Double = if (abs(degrees) > 180.0) 360.0 - abs(degrees) else degrees

    private companion object {
        const val METERS_PER_DEGREE = 111_320.0
        const val LOOK_ALTITUDE_FT = 100
    }
}

internal const val REPLAY_PLANES_INTERVAL_MS = 250L

/** What one dp of the map spans at [latitude] and tar1090 zoom [tar1090Zoom]: zoom 0 fits the equator in 256 dp. */
internal fun metersPerDp(latitude: Double, tar1090Zoom: Double): Double =
    EQUATOR_METERS_PER_DP * cos(Math.toRadians(latitude)) / 2.0.pow(tar1090Zoom)

private const val EQUATOR_METERS_PER_DP = 156_543.03

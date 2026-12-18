package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.server.access.AccessState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import kotlin.time.Duration

/**
 * Full flight is part of the area replay and opens through history tracks: listed where the server has both, opened
 * where the tier has them, offered as the upgrade where it doesn't.
 */
internal val AccessState?.listsFullFlight: Boolean
    get() = this?.hasHistoryAreaTracks == true && hasHistoryTracks

/** How opening an aircraft's Full flight from an area replay ended, see [loadFullFlight]. */
internal sealed interface FullFlightOpening {
    /** [source] loads it. */
    data class Opened(val replay: MapFrames.Replay, val source: AircraftSource) : FullFlightOpening

    /** Not seen in the days the history keeps. */
    data object Empty : FullFlightOpening

    data class Failed(val reason: NativeMapEvents.HistoryUnavailable.Reason) : FullFlightOpening

    /** The opening's hold ended before it was shown: replaced or closed, nothing to tell. */
    data object Dropped : FullFlightOpening
}

/**
 * [hex]'s history over the days it keeps, unclipped, opened at [cursor] or the position nearest to it, and leaving back
 * to [area]. Through an [AircraftSource], held on the map while it loads (see [MapFrames.hold]), and given up once its
 * pages stop coming for [timeout]. Nothing is opened when it fails or finds nothing.
 */
internal suspend fun loadFullFlight(
    frames: MapFrames,
    sources: AircraftSource.Factory,
    hex: AircraftHex,
    area: MapFrames.Replay,
    cursor: Long,
    now: Instant,
    timeout: Duration,
): FullFlightOpening {
    val returnTo = MapFrames.ReturnTarget.Session(area)
    val zone = area.zone
    val source = sources.create(listOf(hex), hex, aircraftHistoryWindow(now), zone)
    val target = AircraftSource.Opening.Target.At(cursor, otherwise = AircraftSource.Opening.Target.Nearest(cursor, cursor + 1))
    val hold = frames.holdOpening(source, timeout, target)
    try {
        val awaited = try {
            hold.await()
        } catch (e: CancellationException) {
            // The hold ended first: closed, or replaced by another opening
            currentCoroutineContext().ensureActive()
            return FullFlightOpening.Dropped
        }
        return when (val opening = awaited) {
            null -> FullFlightOpening.Failed(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
            AircraftSource.Opening.Empty -> FullFlightOpening.Empty
            AircraftSource.Opening.Failed -> FullFlightOpening.Failed(
                source.problem.value.unavailableReason() ?: NativeMapEvents.HistoryUnavailable.Reason.FAILED
            )

            is AircraftSource.Opening.At -> {
                // Cancelled while loading, the area stays
                currentCoroutineContext().ensureActive()
                val window = source.window
                frames.publish(hold, zone, window.from, window.until, opening.cursor, source.snapshot(hex), returnTo, source)
                    ?.let { FullFlightOpening.Opened(it, source) }
                    ?: FullFlightOpening.Dropped
            }
        }
    } finally {
        // Back to the area unless the Full flight is shown
        frames.release(hold)
    }
}

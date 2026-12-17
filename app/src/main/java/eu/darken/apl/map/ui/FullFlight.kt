package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.server.access.AccessState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.time.Duration

/** Full flight is part of the area replay: opened where the tier has it, offered as the upgrade where it doesn't. */
internal val AccessState?.listsFullFlight: Boolean
    get() = this?.hasHistoryAreaTracks == true

/** How opening an aircraft's Full flight from an area replay ended, see [loadFullFlight]. */
internal sealed interface FullFlightOpening {
    /** [source] loads it, null for a history loaded in one request. */
    data class Opened(val replay: MapFrames.Replay, val source: ReplaySource?) : FullFlightOpening

    /** Not seen in the days the history keeps. */
    data object Empty : FullFlightOpening

    data class Failed(val reason: NativeMapEvents.HistoryUnavailable.Reason) : FullFlightOpening

    /** Replaced or already loading elsewhere, nothing to tell. */
    data object Dropped : FullFlightOpening
}

/** [time] where the aircraft has a position then, else its position nearest to it, null without any. */
internal fun HistoryTimeline.fullFlightTimeAt(time: Long): Long? =
    if (positionAt(time) != null) time else replayTimeFor(time, time + 1)

/**
 * [hex]'s history over the days it keeps, unclipped, opened at [cursor] or the position nearest to it, and leaving back
 * to [area]. Through an [AircraftSource] with [tracks], held on the map while it loads (see [MapFrames.hold]), and
 * given up once its pages stop coming for [timeout]. Otherwise in one legacy request, the area shown meanwhile and
 * given up after [timeout]. Nothing is opened when it fails or finds nothing. A failed legacy request throws.
 */
internal suspend fun loadFullFlight(
    frames: MapFrames,
    sources: AircraftSource.Factory,
    tracks: Boolean,
    hex: AircraftHex,
    area: MapFrames.Replay,
    cursor: Long,
    now: Instant,
    timeout: Duration,
): FullFlightOpening {
    val returnTo = MapFrames.ReturnTarget.Session(area)
    val zone = area.zone
    if (tracks) {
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
    return when (val opening = withTimeoutOrNull(timeout) { frames.open(hex, zone, returnTo) }) {
        null -> FullFlightOpening.Failed(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        MapFrames.Opening.Empty -> FullFlightOpening.Empty
        MapFrames.Opening.Busy, MapFrames.Opening.Superseded -> FullFlightOpening.Dropped
        is MapFrames.Opening.Opened -> {
            val replay = opening.replay
            val timeline = replay.timeline
            timeline?.fullFlightTimeAt(cursor)?.let { at ->
                frames.showDay(replay, timeline.localDate(at))
                frames.seek(replay, at)
            }
            FullFlightOpening.Opened(replay, null)
        }
    }
}

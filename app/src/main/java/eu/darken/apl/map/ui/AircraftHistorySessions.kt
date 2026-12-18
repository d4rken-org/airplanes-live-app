package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.ReplayWindow
import eu.darken.apl.server.api.TrailPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration

/** How opening a session of aircraft on the hour-chunked history ended, see [openAircraftSession]. */
internal sealed interface AircraftSessionOpening {
    data class Opened(val replay: MapFrames.Replay) : AircraftSessionOpening

    /** None of the aircraft was seen in the window. */
    data object Empty : AircraftSessionOpening

    data class Failed(val reason: NativeMapEvents.HistoryUnavailable.Reason) : AircraftSessionOpening

    /** Closed or replaced while it loaded, nothing to tell. */
    data object Dropped : AircraftSessionOpening
}

/** How [openAircraftSessionChecked] ended. Only [Opened] published anything. */
internal sealed interface CheckedSessionOpening {
    data class Opened(val replay: MapFrames.Replay) : CheckedSessionOpening

    /** The aircraft's positions in the range failed the check. */
    data object Mismatch : CheckedSessionOpening

    /** The positions to check or the opening didn't load, or loading stood still; [reason] says why. */
    data class NotEstablished(val reason: NativeMapEvents.HistoryUnavailable.Reason) : CheckedSessionOpening

    /** Closed or replaced while it loaded. */
    data object Dropped : CheckedSessionOpening
}

/** What a checked opening's hold work ended with, see [openAircraftSessionChecked]. */
private sealed interface CheckedWork {
    data object Mismatch : CheckedWork

    data object NotEstablished : CheckedWork

    data class Passed(val opening: AircraftSource.Opening) : CheckedWork
}

/** What the history keeps up to [now]: from the start of the UTC hour 7 days before [now]'s. */
internal fun aircraftHistoryWindow(now: Instant): ReplayWindow =
    ReplayWindow(MapAircraftProvider.historyRetentionStart(now.toEpochMilli()), now.toEpochMilli())

/** An hour before [now], or the start of [now]'s local day when that is later. */
internal fun pinnedHistoryStart(now: Long, zone: ZoneId): Long {
    val dayStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    return maxOf(now - 3_600_000L, dayStart)
}

/**
 * What to tell about [this] problem holding a session's loading, null for none. The installation problems are
 * failures like any other here.
 */
internal fun ReplaySource.Problem.unavailableReason(): NativeMapEvents.HistoryUnavailable.Reason? = when (this) {
    ReplaySource.Problem.NONE, ReplaySource.Problem.OUT_OF_RANGE -> null
    ReplaySource.Problem.ALLOWANCE_EXHAUSTED -> NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED
    ReplaySource.Problem.TIER_RESTRICTED -> NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS
    ReplaySource.Problem.APP_UPDATE_REQUIRED -> NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED
    else -> NativeMapEvents.HistoryUnavailable.Reason.FAILED
}

/**
 * Retrying can clear [this]; a missing tier, an outdated app, a watch that changed or is gone, or a used up allowance
 * it can't. The allowance's page would only wait for it to come back, the limit stands until it does.
 */
internal val ReplaySource.Problem.isRetryable: Boolean
    get() = unavailableReason() != null && !isTerminal

/** Asking again can't clear it, also not for the hours it failed. */
internal val ReplaySource.Problem.isTerminal: Boolean
    get() = this == ReplaySource.Problem.TIER_RESTRICTED ||
            this == ReplaySource.Problem.APP_UPDATE_REQUIRED ||
            this == ReplaySource.Problem.WATCH_CHANGED ||
            this == ReplaySource.Problem.WATCH_LIST_DELETED ||
            this == ReplaySource.Problem.ALLOWANCE_EXHAUSTED

/** Every position of [date] of every aircraft loaded, the gaps between them included, as latitude to longitude. */
internal fun ReplaySnapshot.dayPositions(date: LocalDate): List<Pair<Double, Double>> = tracks.values.flatMap { timeline ->
    val day = timeline.day(date)
    val points = day.edges.flatMap { listOf(it.startPoint, it.endPoint) } + day.sightings
    points.map { it.latitude to it.longitude } + day.gaps.flatMap { it.path() }
}

/**
 * [source]'s opening at [target], held on the map until published: it loads as a child of the frames' collection, null
 * once its progress stood still there for [timeout].
 */
internal fun MapFrames.holdOpening(
    source: AircraftSource,
    timeout: Duration,
    target: AircraftSource.Opening.Target = AircraftSource.Opening.Target.Newest,
): MapFrames.Hold<AircraftSource.Opening?> = hold { whileProgressing(source.pages, timeout) { source.opening(target) } }

/**
 * [work]'s result, null once [progress] stood still for [timeout]: a slow load whose pages keep arriving goes on. Run
 * as a hold's work, time the frames aren't collected doesn't count, and each collection waits for progress anew.
 */
internal suspend fun <T> whileProgressing(progress: StateFlow<Long>, timeout: Duration, work: suspend () -> T): T? =
    coroutineScope {
        val result = async { work() }
        val watchdog = launch {
            progress.collectLatest {
                delay(timeout)
                result.cancel()
            }
        }
        try {
            result.await()
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            watchdog.cancel()
        }
    }

/**
 * Loads what [source]'s highlighted aircraft needs for [target], or else searches all of its aircraft, and publishes
 * the session where its opening resolved, leaving back to [returnTo]. The map holds its last frame meanwhile, see
 * [MapFrames.hold]; nothing is published when the opening fails, finds nothing, makes no progress for [timeout] or the
 * hold ended. [hold] when the caller took it already, see [holdOpening].
 */
internal suspend fun openAircraftSession(
    frames: MapFrames,
    source: AircraftSource,
    highlight: AircraftHex,
    timeout: Duration,
    target: AircraftSource.Opening.Target = AircraftSource.Opening.Target.Newest,
    returnTo: MapFrames.ReturnTarget = MapFrames.ReturnTarget.Live,
    hold: MapFrames.Hold<AircraftSource.Opening?> = frames.holdOpening(source, timeout, target),
): AircraftSessionOpening {
    try {
        val awaited = try {
            hold.await()
        } catch (e: CancellationException) {
            // The hold ended first: closed, or replaced by another opening
            currentCoroutineContext().ensureActive()
            return AircraftSessionOpening.Dropped
        }
        return when (val opening = awaited) {
            null -> AircraftSessionOpening.Failed(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
            AircraftSource.Opening.Empty -> AircraftSessionOpening.Empty
            AircraftSource.Opening.Failed -> AircraftSessionOpening.Failed(
                source.problem.value.unavailableReason() ?: NativeMapEvents.HistoryUnavailable.Reason.FAILED
            )

            is AircraftSource.Opening.At -> {
                // Closed or replaced while loading
                currentCoroutineContext().ensureActive()
                val window = source.window
                val replay = frames.publish(
                    hold = hold,
                    zone = source.zone,
                    from = window.from,
                    until = window.until,
                    cursor = opening.cursor,
                    snapshot = source.snapshot(highlight),
                    returnTo = returnTo,
                    source = source,
                ) ?: return AircraftSessionOpening.Dropped
                AircraftSessionOpening.Opened(replay)
            }
        }
    } finally {
        frames.release(hold)
    }
}

/**
 * [highlight]'s session at [at], published only once its observed positions in [range] pass [check], see
 * [AircraftSource.observedPoints]. One hold keeps the map from before anything loads until then; [check] is not asked
 * without the positions, and [onPassed] runs on a pass in one step with publishing, as [MapFrames.publish]'s
 * `beforePublish`, never once the hold ended. Without a publish the hold is released and what it held shows again. Each
 * loading phase gives up once its progress stood still for [timeout], [check] once it ran that long or cancelled itself.
 */
internal suspend fun openAircraftSessionChecked(
    frames: MapFrames,
    source: AircraftSource,
    highlight: AircraftHex,
    timeout: Duration,
    at: Long,
    range: LongRange,
    check: suspend (List<TrailPoint>) -> Boolean,
    onPassed: () -> Unit = {},
): CheckedSessionOpening {
    val hold = frames.hold<CheckedWork> {
        val observed = whileProgressing(source.pages, timeout) { source.observedPoints(range.first, range.last) }
        when (observed) {
            null, AircraftSource.ObservedPoints.Unavailable -> CheckedWork.NotEstablished
            is AircraftSource.ObservedPoints.Points -> when (checked(timeout) { check(observed.points) }) {
                null -> CheckedWork.NotEstablished
                false -> CheckedWork.Mismatch
                true -> whileProgressing(source.pages, timeout) { source.opening(AircraftSource.Opening.Target.Exact(at)) }
                    ?.let { CheckedWork.Passed(it) }
                    ?: CheckedWork.NotEstablished
            }
        }
    }
    try {
        val work = try {
            hold.await()
        } catch (e: CancellationException) {
            // The hold ended first: closed, or replaced by another opening
            currentCoroutineContext().ensureActive()
            return CheckedSessionOpening.Dropped
        }
        fun notEstablished() = CheckedSessionOpening.NotEstablished(
            source.problem.value.unavailableReason() ?: NativeMapEvents.HistoryUnavailable.Reason.FAILED
        )
        val opening = when (work) {
            CheckedWork.Mismatch -> return CheckedSessionOpening.Mismatch
            CheckedWork.NotEstablished -> return notEstablished()
            is CheckedWork.Passed -> work.opening as? AircraftSource.Opening.At ?: return notEstablished()
        }
        currentCoroutineContext().ensureActive()
        val window = source.window
        val replay = frames.publish(
            hold = hold,
            zone = source.zone,
            from = window.from,
            until = window.until,
            cursor = opening.cursor,
            snapshot = source.snapshot(highlight),
            source = source,
            beforePublish = onPassed,
        ) ?: return CheckedSessionOpening.Dropped
        return CheckedSessionOpening.Opened(replay)
    } finally {
        frames.release(hold)
    }
}

/**
 * [check]'s answer, null once it ran for [timeout] or was cancelled by itself. A hold's work that throws a cancellation
 * of its own would never complete the hold.
 */
private suspend fun checked(timeout: Duration, check: suspend () -> Boolean): Boolean? = try {
    withTimeoutOrNull(timeout) { check() }
} catch (e: CancellationException) {
    currentCoroutineContext().ensureActive()
    null
}

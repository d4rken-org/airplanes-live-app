package eu.darken.apl.map.core

import eu.darken.apl.common.debug.logging.Logging.Priority.ERROR
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.session.SessionRevokedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Loads what a replay session shows. [run] goes on while the session's frames are collected: it follows the
 * session's state and puts what it learns into the session's snapshot. Collected again, it goes on from what it
 * already holds.
 */
interface ReplaySource {

    enum class Problem {
        NONE,
        ALLOWANCE_EXHAUSTED,
        TIER_RESTRICTED,
        INSTALLATION_RESTRICTED,
        INSTALLATION_REVOKED,
        APP_UPDATE_REQUIRED,
        WATCH_LIST_DELETED,

        /** The watch is no longer the one the session was opened for; the watch list is read again. */
        WATCH_CHANGED,

        /** An hour the server no longer evaluates, that hour failed and the others load on. */
        OUT_OF_RANGE,
    }

    /**
     * Anything but [Problem.NONE] and [Problem.OUT_OF_RANGE] holds all loading until [retry], a used up allowance also
     * until another allowance is in force.
     */
    val problem: StateFlow<Problem>

    /** Asks again for the failed hours, also after a problem held loading. */
    fun retry()

    /** What is known so far, to publish the session with. */
    fun snapshot(highlight: AircraftHex?): ReplaySnapshot

    suspend fun run(frames: MapFrames, replay: MapFrames.Replay)

    /** [run] hides what it holds until it checked again that it may draw it, so no frame drawn before is shown again. */
    val revalidatesBeforeDrawing: Boolean get() = false

    companion object {
        /** How old a provisional hour gets before it is loaded again while the cursor is in it. */
        const val PROVISIONAL_REFRESH_MS = 60_000L

        /** Used until the first answer says otherwise. */
        const val DEFAULT_MAX_GAP_MS = 300_000L
    }
}

/** A replay session's `[from, until)`, epoch ms. */
data class ReplayWindow(val from: Long, val until: Long) {

    /** Starts of the UTC hours overlapping the window. */
    val hours: List<Long> = if (until <= from) {
        emptyList()
    } else {
        generateSequence(ReplayLoad.hourOf(from)) { it + ReplayLoad.HOUR_MS }.takeWhile { it < until }.toList()
    }

    operator fun contains(hour: Long): Boolean = hour + ReplayLoad.HOUR_MS > from && hour < until
}

/** A [ReplaySource] that sends track pages one at a time, see [step]. */
abstract class PagedReplaySource internal constructor(
    val window: ReplayWindow,
    val zone: ZoneId,
    protected val serverClock: ServerClock,
    private val tag: String,
    /** Its allowance period, tier and scope end a used up allowance's hold, see [noteFailure]. */
    private val access: StateFlow<AccessState?>,
) : ReplaySource {

    /**
     * The allowance in force now, what a page goes out under unless its [HistoryTracksOperation.sentUnder] says
     * another, see [noteFailure].
     */
    protected val accessNow: AccessState?
        get() = access.value

    protected sealed interface Step {
        data object Sent : Step

        /** Nothing to send before the session's state changes or [dueAt] (elapsed) passes. */
        data class Idle(val dueAt: Long? = null) : Step
    }

    /** Held while planning, sending and folding, so pages go out one at a time. */
    protected val lock = Mutex()

    private val _problem = MutableStateFlow(ReplaySource.Problem.NONE)
    override val problem: StateFlow<ReplaySource.Problem> = _problem.asStateFlow()

    private val retries = MutableStateFlow(0L)

    private val _pages = MutableStateFlow(0L)

    /** Counts the pages that moved the loading on, e.g. to tell a slow load that goes on from one that is stuck. */
    val pages: StateFlow<Long> = _pages.asStateFlow()

    /** A page moved the loading on: its chain reached further into an hour, or completed one. */
    protected fun notePage() = _pages.update { it + 1 }

    // Under lock
    private var retriesSeen = 0L
    private var stopped = false

    /** Under [lock]: a problem holds all loading. */
    protected val held: Boolean get() = stopped

    /**
     * The allowance that ran out while it holds loading: when its period [ends], null for unknown, and what the page
     * went out [under], see [renews].
     */
    private class Exhaustion(val ends: Instant?, val under: AccessState?)

    @Volatile
    private var exhaustion: Exhaustion? = null

    private class Published(
        val tracks: Map<AircraftHex, HistoryTimeline>,
        val load: ReplayLoad,
        val hours: List<HistoryHourStatus>,
        val requested: RequestedHours?,
    )

    @Volatile
    private var published = Published(emptyMap(), ReplayLoad(window.from, window.until), emptyList(), null)

    @Volatile
    private var target: Pair<MapFrames, MapFrames.Replay>? = null

    /** The session [run] loads for, null while it doesn't run. */
    protected val runningSession: MapFrames.Replay? get() = target?.second

    /** Every local day of the window, oldest first. */
    val days: List<LocalDate> = if (window.until <= window.from) {
        emptyList()
    } else {
        val first = MapFrames.localDate(window.from, zone)
        val last = MapFrames.localDate(window.until - 1, zone)
        generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    }

    override fun retry() = retries.update { it + 1 }

    override fun snapshot(highlight: AircraftHex?): ReplaySnapshot = published.let {
        ReplaySnapshot(it.tracks, it.load, highlight?.uppercase(), version = 0, hours = it.hours, requested = it.requested)
    }

    override suspend fun run(frames: MapFrames, replay: MapFrames.Replay) {
        target = frames to replay
        try {
            lock.withLock { push(frames, replay, published) }
            while (true) {
                val state = replay.state.value
                val wholeDay = replay.wholeDay.value
                val highlight = replay.snapshot.value.highlight
                val taken = droppableStep(replay, state)
                if (taken is Step.Idle) awaitChange(replay, state, wholeDay, highlight, taken.dueAt)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(tag, ERROR) { "Loading stopped: ${e.asLog()}" }
        } finally {
            if (target?.second === replay) target = null
        }
    }

    /**
     * [step] for [state], given up while its page is out, also while it waits to go out, once the session no longer
     * asks for any of the page's hours. The source keeps the page's operation, a later send resumes it.
     */
    private suspend fun droppableStep(replay: MapFrames.Replay, state: MapFrames.State): Step = coroutineScope {
        val work = async {
            lock.withLock {
                requestSeen = takeRequest()
                if (!prepare()) return@withLock Step.Idle()
                stepping = replay
                try {
                    step(state)
                } finally {
                    stepping = null
                }
            }
        }
        val watcher = launch {
            combine(replay.state, replay.wholeDay, pending, rechecks) { current, _, wanted, _ ->
                wanted != null && !wanted(current)
            }.first { it }
            log(tag) { "Dropping the page out, the session no longer asks for it" }
            work.cancel()
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            ensureActive()
            Step.Sent
        } finally {
            watcher.cancel()
        }
    }

    /** Under [lock]: sends at most one page for [state], see [sending]. */
    protected abstract suspend fun step(state: MapFrames.State): Step

    // Under lock
    private var requestSeen = 0L

    /**
     * Under [lock], before [prepare]: takes in what the source is asked for beside the session's state, for [step] to
     * plan with, and returns its revision. An idle source wakes once [requestRevisions] says another one.
     */
    protected open fun takeRequest(): Long = 0L

    protected open fun requestRevisions(): Flow<Long> = emptyFlow()

    // Under lock: the session whose step holds it, only its pages can be dropped
    private var stepping: MapFrames.Replay? = null
    private val pending = MutableStateFlow<((MapFrames.State) -> Boolean)?>(null)
    private val rechecks = MutableStateFlow(0L)

    /** Under [lock] while [step] runs: the session it steps for, e.g. to read its [MapFrames.Replay.wholeDay]. */
    protected val steppingSession: MapFrames.Replay? get() = stepping

    /**
     * Under [lock]: [send]s a page that is dropped once [wanted] is false for the session's state, also when its answer
     * arrives just as the session moves on. [wanted] runs without [lock], it may only read what it captured, what never
     * changes, the session's [MapFrames.Replay.wholeDay], or volatile state whose change calls [recheckPending].
     */
    protected suspend fun <T> sending(wanted: (MapFrames.State) -> Boolean, send: suspend () -> T): T {
        val replay = stepping ?: return send()
        pending.value = wanted
        try {
            val answer = try {
                send()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failure of this page alone says nothing about a page nobody asks for anymore, one for the session does
                if (!holdsSession(e) && !wanted(replay.state.value)) throw PageDropped()
                throw e
            }
            // Nothing in between: the session may have moved on while the answer resumed us
            if (!wanted(replay.state.value)) throw PageDropped()
            return answer
        } finally {
            pending.value = null
        }
    }

    /** [sending]'s page out is checked against its wanted again, e.g. after what that reads changed. */
    protected fun recheckPending() = rechecks.update { it + 1 }

    /** The source keeps the page's operation, a later send of the same page reuses it. */
    private class PageDropped : CancellationException("The session no longer asks for the page")

    /** Under [lock]: the failed hours are to be asked for again. */
    protected abstract fun onRetry()

    /** Called when the server says the watch changed. */
    protected open fun onWatchChanged() {}

    /** Under [lock]: takes a [retry] or a new allowance in, false while a problem holds loading. */
    protected fun prepare(): Boolean {
        val requested = retries.value
        if (requested != retriesSeen) {
            retriesSeen = requested
            resume()
        } else if (stopped && renews(access.value)) {
            log(tag) { "A new allowance, loading goes on" }
            resume()
        }
        return !stopped
    }

    /** Under [lock]: the failed pages are asked for again. */
    private fun resume() {
        stopped = false
        exhaustion = null
        _problem.value = ReplaySource.Problem.NONE
        onRetry()
    }

    /** Whether [state] is another allowance than the one that ran out, see [renews]. Read without [lock] too. */
    private fun renews(state: AccessState?): Boolean = exhaustion?.let { renews(it, state) } == true

    /**
     * Whether [state] is another allowance than [exhausted]: a later period, or another tier or scope, as the live
     * map's viewing decides it.
     */
    private fun renews(exhausted: Exhaustion, state: AccessState?): Boolean {
        if (state == null) return false
        val ends = exhausted.ends ?: return true
        val before = exhausted.under
        return state.resetsAt.isAfter(ends.plus(PERIOD_TOLERANCE)) ||
            before != null && (state.allowanceScope != before.allowanceScope || state.tier != before.tier)
    }

    /**
     * The allowance [error] says ran out. The retry hint of a daily limit refusal is the time until its reset, a UTC
     * midnight; a hint that ends elsewhere is not taken for the period's end.
     */
    private fun exhaustionOf(error: Exception, sentUnder: AccessState?): Exhaustion {
        val hinted = (error as? ServerApiException)?.retryAfterSeconds
            ?.takeIf { it in 1..MAX_PERIOD.seconds }
            ?.let { serverClock.now().plusSeconds(it) }
            ?.takeIf { isNearMidnight(it) }
        return Exhaustion(hinted ?: sentUnder?.resetsAt, sentUnder)
    }

    private fun isNearMidnight(time: Instant): Boolean {
        val day = Duration.ofDays(1).toMillis()
        val offset = Math.floorMod(time.toEpochMilli(), day)
        return minOf(offset, day - offset) <= PERIOD_TOLERANCE.toMillis()
    }

    /** Under [lock]: holds all loading until [retry]. */
    protected fun stop(problem: ReplaySource.Problem) {
        stopped = true
        exhaustion = null
        _problem.value = problem
    }

    /** What [error] means for the session, null for a failure of its page alone. */
    private fun problemOf(error: Exception): ReplaySource.Problem? = when (error) {
        is SessionRevokedException -> ReplaySource.Problem.INSTALLATION_REVOKED
        is HistoryTracksInstallationChangedException -> ReplaySource.Problem.WATCH_CHANGED
        is HistoryTracksNotOfferedException -> ReplaySource.Problem.TIER_RESTRICTED
        is ServerApiException -> when (error.code) {
            ServerCodes.DAILY_ALLOWANCE_EXHAUSTED -> ReplaySource.Problem.ALLOWANCE_EXHAUSTED
            ServerCodes.TIER_RESTRICTED -> ReplaySource.Problem.TIER_RESTRICTED
            ServerCodes.INSTALLATION_RESTRICTED -> ReplaySource.Problem.INSTALLATION_RESTRICTED
            ServerCodes.INSTALLATION_REVOKED -> ReplaySource.Problem.INSTALLATION_REVOKED
            ServerCodes.APP_UPDATE_REQUIRED -> ReplaySource.Problem.APP_UPDATE_REQUIRED
            ServerCodes.WATCH_LIST_DELETED -> ReplaySource.Problem.WATCH_LIST_DELETED
            ServerCodes.WATCH_NOT_FOUND, ServerCodes.REVISION_CONFLICT -> ReplaySource.Problem.WATCH_CHANGED
            ServerCodes.INVALID_REQUEST -> ReplaySource.Problem.OUT_OF_RANGE
            else -> null
        }

        else -> null
    }

    /** Whether [error] holds all loading, see [noteFailure]. */
    private fun holdsSession(error: Exception): Boolean = problemOf(error).let { it != null && it != ReplaySource.Problem.OUT_OF_RANGE }

    /**
     * Under [lock]: what a failed page means for the session, holding loading for session-wide problems. [markFailed]
     * marks the page's hours failed. [sentUnder] is the access the page went out under: a used up allowance holds
     * loading only until another one is in force. When that is the case already, nothing failed: the page's hours are
     * asked for again under the allowance in force, without [markFailed].
     */
    protected fun noteFailure(error: Exception, sentUnder: AccessState?, markFailed: () -> Unit) {
        val problem = problemOf(error)
        val exhausted = if (problem == ReplaySource.Problem.ALLOWANCE_EXHAUSTED) exhaustionOf(error, sentUnder) else null
        if (exhausted != null && renews(exhausted, access.value)) {
            log(tag) { "A page refused for an allowance no longer in force goes out again" }
            return
        }
        markFailed()
        if (problem == ReplaySource.Problem.WATCH_CHANGED && error is ServerApiException) onWatchChanged()
        when (problem) {
            null -> Unit
            ReplaySource.Problem.OUT_OF_RANGE -> if (!stopped) _problem.value = problem
            ReplaySource.Problem.ALLOWANCE_EXHAUSTED -> {
                stop(problem)
                // Retry can't help, the next allowance ends the hold by itself
                exhaustion = exhausted
            }

            else -> stop(problem)
        }
    }

    /** Under [lock]: what the source knows now, into the session while it runs. [hours] see [ReplaySnapshot.hours]. */
    protected fun publish(
        tracks: Map<AircraftHex, HistoryTimeline>,
        load: ReplayLoad,
        hours: List<HistoryHourStatus> = emptyList(),
        requested: RequestedHours? = null,
    ) {
        val next = Published(tracks, load, hours, requested)
        published = next
        target?.let { (frames, replay) -> push(frames, replay, next) }
    }

    /** Draws nothing of what the source holds in [replay] until [run] goes on, which brings it back. */
    protected fun hide(frames: MapFrames, replay: MapFrames.Replay) =
        push(frames, replay, Published(emptyMap(), ReplayLoad(window.from, window.until), emptyList(), null))

    private fun push(frames: MapFrames, replay: MapFrames.Replay, next: Published) {
        val current = replay.snapshot.value
        if (current.tracks == next.tracks && current.load == next.load && current.hours == next.hours && current.requested == next.requested) {
            return
        }
        frames.update(replay) { it.copy(tracks = next.tracks, load = next.load, hours = next.hours, requested = next.requested) }
    }

    /** The window's UTC hours overlapping [date]'s local day, ascending. */
    protected fun dayHours(date: LocalDate): List<Long> {
        val day = ReplayDay.of(date, zone)
        val start = maxOf(day.start, window.from)
        val end = minOf(day.end, window.until)
        if (end <= start) return emptyList()
        return generateSequence(ReplayLoad.hourOf(start)) { it + ReplayLoad.HOUR_MS }.takeWhile { it < end }.toList()
    }

    /** What a page's choice depends on; playback moving within an hour is not a change. */
    private data class DemandKey(val day: LocalDate, val hour: Long, val playing: Boolean, val buffering: Boolean)

    private fun keyOf(state: MapFrames.State) =
        DemandKey(state.day, ReplayLoad.hourOf(state.cursor), state.playing, state.buffering)

    /** [state], [wholeDay] and [highlight] as seen before the step that went idle, a change since then wakes at once. */
    private suspend fun awaitChange(
        replay: MapFrames.Replay,
        state: MapFrames.State,
        wholeDay: Boolean,
        highlight: AircraftHex?,
        dueAt: Long?,
    ) {
        val key = keyOf(state)
        val (seen, requested) = lock.withLock { retriesSeen to requestSeen }
        val change = merge(
            replay.state.filter { keyOf(it) != key }.map { },
            replay.wholeDay.filter { it != wholeDay }.map { },
            replay.snapshot.filter { it.highlight != highlight }.map { },
            retries.filter { it != seen }.map { },
            access.filter { renews(it) }.map { },
            requestRevisions().filter { it != requested }.map { },
        )
        if (dueAt == null) {
            change.first()
        } else {
            withTimeoutOrNull((dueAt - serverClock.elapsed()).coerceAtLeast(1)) { change.first() }
        }
    }

    private companion object {
        /** How far an allowance period's end may be off a UTC midnight, or a period's end from another one's. */
        val PERIOD_TOLERANCE: Duration = Duration.ofHours(1)

        /** About a day: a longer hint is no time until a daily reset. */
        val MAX_PERIOD: Duration = Duration.ofHours(25)
    }
}

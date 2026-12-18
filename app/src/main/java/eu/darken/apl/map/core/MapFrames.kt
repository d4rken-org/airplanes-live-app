package eu.darken.apl.map.core

import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.ServerClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

/**
 * What the map draws: the live frames of [MapAircraftProvider], or a day of history while a [Replay]
 * is open. Only one of them is collected at a time, so the live polling stops for as long as the
 * history is shown. Collect [frames] once and share it. Made by the owner of [provider], which has to
 * be the same instance the rest of the screen talks to.
 */
class MapFrames(
    private val provider: MapAircraftProvider,
    private val serverClock: ServerClock,
    private val dispatcherProvider: DispatcherProvider,
) {

    /**
     * Where a history stands. [cursor] is the time shown; every command counts up [revision], and
     * playback only moves the cursor of the state it started from, so a seek is never overwritten. Past midnight it
     * also moves [day] while it plays a Stats flight on, see [continuation].
     * [buffering] while playback waits at [cursor] for an hour to load. [landing] while a [showDay] waits for the hours
     * of this highlighted aircraft to load up to its first position of [day], see [AircraftSource.land]; any command
     * ends the wait.
     */
    data class State(
        val day: LocalDate,
        val cursor: Long,
        val playing: Boolean = false,
        val speed: Int = DEFAULT_SPEED,
        val revision: Long = 0,
        val buffering: Boolean = false,
        val landing: AircraftHex? = null,
    )

    /** `[start, end)` of [hex]'s history, see [Replay.statsTrail]. [flightEnd] is the flight's own end, without the padding. */
    data class StatsTrail(val hex: AircraftHex, val start: Long, val end: Long, val flightEnd: Long)

    /** Where leaving a session goes, see [leave]. */
    sealed interface ReturnTarget {
        data object Live : ReturnTarget

        /** Shown again, paused where it was. */
        data class Session(val replay: Replay) : ReturnTarget
    }

    /** One opening of the history, over `[from, until)` in [zone]'s local days. */
    class Replay internal constructor(
        val zone: ZoneId,
        val from: Long,
        val until: Long,
        snapshot: ReplaySnapshot,
        initial: State,
        val returnTo: ReturnTarget = ReturnTarget.Live,
        /** Loads what the session shows while its frames are collected, null when it was handed everything. */
        val source: ReplaySource? = null,
    ) {
        val state = MutableStateFlow(initial)

        private val _snapshot = MutableStateFlow(snapshot)
        val snapshot: StateFlow<ReplaySnapshot> = _snapshot

        private val _wholeDay = MutableStateFlow(false)

        /**
         * The other aircraft are drawn over the whole shown day, not only their recent tail. Kept out of [state]: a
         * command starts playback over, turning this on or off leaves the cursor and playback as they are.
         */
        val wholeDay: StateFlow<Boolean> = _wholeDay

        internal fun setWholeDay(on: Boolean) {
            _wholeDay.value = on
        }

        /**
         * [wholeDay], or a replay of one aircraft (single, Full flight, one pin), which has no others to keep apart. A
         * replay without a [source] was handed its aircraft by [open].
         */
        val drawsWholeDay: Boolean get() = drawsWholeDay(wholeDay.value, snapshot.value)

        private val _statsTrail = MutableStateFlow<StatsTrail?>(null)

        /**
         * The range Stats shows a flight of, over which that aircraft's trail is drawn instead of the day while it is
         * highlighted. Kept out of [state] like [wholeDay]; cleared once the replay stops being shown, see [setStatsTrail].
         */
        val statsTrail: StateFlow<StatsTrail?> = _statsTrail

        internal fun setStatsTrail(trail: StatsTrail?) {
            _statsTrail.value = trail
        }

        /** [drawsWholeDay] with [wholeDay] and [snapshot] as given. */
        fun drawsWholeDay(wholeDay: Boolean, snapshot: ReplaySnapshot): Boolean =
            wholeDay || (source as? AircraftSource)?.hexes?.size == 1 || (source == null && snapshot.tracks.size <= 1)

        /** Every local day of the window, oldest first. */
        val days: List<LocalDate> = if (until <= from) {
            emptyList()
        } else {
            val first = localDate(from, zone)
            val last = localDate(until - 1, zone)
            generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
        }

        /** The highlighted aircraft, null without one. */
        val hex: AircraftHex? get() = snapshot.value.highlight

        /** The highlighted aircraft's, null without one. */
        val timeline: HistoryTimeline? get() = snapshot.value.highlighted

        fun day(date: LocalDate): ReplayDay = ReplayDay.of(date, zone)

        private val emptyDays = HashMap<LocalDate, HistoryTimeline.Day>()

        /** The highlighted aircraft's day, an empty one without it. Kept, the map rewrites a day's layers on a new one. */
        internal fun highlightedDay(snapshot: ReplaySnapshot, day: ReplayDay): HistoryTimeline.Day =
            snapshot.highlighted?.day(day.date) ?: synchronized(emptyDays) {
                emptyDays.getOrPut(day.date) {
                    HistoryTimeline.Day(day.date, day.start, day.end, emptyList(), emptyList(), emptyList(), emptyList())
                }
            }

        /** The highlighted aircraft's slice over [trail] while [trail] is of it, else its [highlightedDay]. */
        internal fun highlightedTrail(snapshot: ReplaySnapshot, day: ReplayDay, trail: StatsTrail?): HistoryTimeline.Day {
            val timeline = snapshot.highlighted
            if (trail != null && timeline != null && trail.hex.equals(snapshot.highlight, ignoreCase = true)) {
                return timeline.slice(trail.start, trail.end)
            }
            return highlightedDay(snapshot, day)
        }

        /** The newest frame's history, for commands to start from where it is drawn. */
        @Volatile internal var sent: MapAircraftProvider.Replay? = null

        /** [change] returning null leaves the state as it is, also its [State.landing]. */
        internal fun command(change: (State) -> State?) = state.update { current ->
            change(current.copy(landing = null))?.copy(revision = current.revision + 1, buffering = false) ?: current
        }

        internal fun change(change: (ReplaySnapshot) -> ReplaySnapshot) =
            _snapshot.update { change(it).copy(version = it.version + 1) }
    }

    private val _replay = MutableStateFlow<Replay?>(null)
    val replay: StateFlow<Replay?> = _replay

    /**
     * Keeps the map as it is while a session opens, see [hold]. Its [work] runs while the frames are collected, as
     * the session's loads do; [await] has its result.
     */
    class Hold<T> internal constructor(private val work: (suspend () -> T)?) {
        private val result = CompletableDeferred<T>()

        internal val hasWork: Boolean get() = work != null

        /**
         * Suspends until [work] finished, also across a stop and restart of the frames' collection. Throws a
         * [CancellationException] once the hold ended before that: replaced, released or closed.
         */
        suspend fun await(): T = result.await()

        internal fun end() {
            result.cancel()
        }

        internal suspend fun runWork() {
            val work = work ?: return
            if (result.isCompleted) return
            try {
                result.complete(work())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                result.completeExceptionally(e)
            }
        }
    }

    // What the frames come from: LIVE, a Hold or the Replay shown, always written with _replay under lock
    private val shown = MutableStateFlow<Any>(LIVE)
    private var hold: Hold<*>? = null

    private val _opening = MutableStateFlow(false)

    /** Whether a session's opening holds the map, see [hold] with work. */
    val opening: StateFlow<Boolean> = _opening

    private val producers = AtomicLong()
    // Opening and closing come from different threads, numbering and publishing go together
    private val lock = Any()
    private var openings = 0L
    // Under lock: the session an opening's hold published last, see [backFromOpening]
    private var openedReplay: Replay? = null
    @Volatile private var resume = false

    // Under lock: the frame [frames] sent last and what made it, LIVE or a Replay, see [restorable]
    private var drawn: MapAircraftProvider.Frame? = null
    private var drawnBy: Any? = null

    /** One collection of [frames], whether it was sent a frame; under lock. */
    private class FramesCollection {
        var sent = false
    }

    private fun show(replay: Replay?) {
        _replay.value?.takeIf { it !== replay }?.setStatsTrail(null)
        _replay.value = replay
        if (replay !== openedReplay) openedReplay = null
        if (drawnBy is Replay && drawnBy !== replay) forgetDrawn()
        val opening = hold?.takeIf { it.hasWork }
        // An opening's work runs only while the frames come from its hold, also over a session shown
        shown.value = opening ?: replay ?: hold ?: LIVE
        _opening.value = opening != null
    }

    /** Under lock: [next] holds the map instead, and [replay] is shown; who waits for the hold that ended is told so. */
    private fun swapHold(next: Hold<*>?, replay: Replay?) {
        val ended = hold
        hold = next
        show(replay)
        if (ended !== next) ended?.end()
    }

    /**
     * While a session's opening loads: the map keeps its last frame and live polling stops. Ends with [publish],
     * [close], another hold or [release]; going back to live from a hold skips the fresh start that leaving a
     * session makes, what the map shows is still current.
     */
    fun hold(): Hold<Unit> = take(Hold<Unit>(null))

    /**
     * Like [hold], with the opening's [work] run as a child of the frames' collection: leaving the screen cancels it,
     * coming back runs it again, see [Hold.await].
     */
    fun <T> hold(work: suspend () -> T): Hold<T> = take(Hold(work))

    private fun <T> take(next: Hold<T>): Hold<T> = synchronized(lock) {
        // Back for this opening must not close a session an earlier opening published
        if (next.hasWork) openedReplay = null
        swapHold(next, _replay.value)
        next
    }

    /** Whether [hold] still keeps the map, nothing closed or replaced it. */
    fun isHolding(hold: Hold<*>): Boolean = synchronized(lock) { this.hold === hold }

    /** What was shown, unless [hold] already ended: the live map, or the session a hold over it returns to. */
    fun release(hold: Hold<*>) = synchronized(lock) {
        if (this.hold !== hold) return@synchronized
        swapHold(null, _replay.value)
    }

    enum class OpeningBack {
        /** The opening's hold ended, what it held shows again: the session behind it or the live map. */
        RELEASED,

        /** The opening had published its session, which is closed. */
        CLOSED,

        /** The opening ended without a session, nothing changed. */
        NONE,
    }

    /**
     * Back for an opening seen holding the map, see [hold] with work, in one step with the opening publishing its
     * session: ends its hold, or else closes the session it published.
     */
    fun backFromOpening(): OpeningBack = synchronized(lock) {
        val shown = _replay.value
        when {
            hold?.hasWork == true -> {
                swapHold(null, shown)
                OpeningBack.RELEASED
            }

            shown != null && shown === openedReplay -> {
                openings++
                swapHold(null, null)
                OpeningBack.CLOSED
            }

            else -> OpeningBack.NONE
        }
    }

    /** Ends the session shown behind a [hold], which keeps the map; releasing it then goes live. */
    fun closeBehindHold() = synchronized(lock) {
        openings++
        show(null)
    }

    /** Drops a load of [open] that is still out, what is shown stays. */
    fun dropOpening() = synchronized(lock) {
        openings++
    }

    sealed interface Opening {
        data class Opened(val replay: Replay) : Opening

        /** Nothing was seen in the days the history keeps. */
        data object Empty : Opening

        /** A load for the aircraft was already out. */
        data object Busy : Opening

        /** Closed or opened again while loading, the answer was dropped, also a failed one. */
        data object Superseded : Opening
    }

    /** Loads [hex]'s history and opens it at the start of its newest positions; [leave] goes back to [returnTo]. */
    suspend fun open(hex: AircraftHex, zone: ZoneId, returnTo: ReturnTarget = ReturnTarget.Live): Opening {
        val opening = synchronized(lock) { ++openings }
        val track = try {
            provider.loadHistory(hex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (synchronized(lock) { openings != opening }) return Opening.Superseded
            throw e
        } ?: return Opening.Busy
        // Thousands of points, laid out before taking the lock
        val replay = build(hex, track, zone, returnTo)
        return synchronized(lock) {
            when {
                openings != opening -> Opening.Superseded
                replay == null -> Opening.Empty
                else -> Opening.Opened(replay).also { show(replay) }
            }
        }
    }

    internal fun open(hex: AircraftHex, track: AircraftHistoryTracks.Track, zone: ZoneId): Replay? =
        build(hex, track, zone)?.also { replay ->
            synchronized(lock) {
                openings++
                show(replay)
            }
        }

    private fun build(
        hex: AircraftHex,
        track: AircraftHistoryTracks.Track,
        zone: ZoneId,
        returnTo: ReturnTarget = ReturnTarget.Live,
    ): Replay? {
        val timeline = HistoryTimeline(track, zone)
        val start = timeline.latestStart() ?: return null
        val key = hex.uppercase()
        val snapshot = ReplaySnapshot(mapOf(key to timeline), ReplayLoad.loaded(track.from, track.until), key, version = 0)
        return Replay(zone, track.from, track.until, snapshot, State(day = timeline.localDate(start), cursor = start), returnTo)
    }

    /**
     * [publish], only while [hold] still keeps the map; null when something closed or replaced it. [beforePublish] runs
     * only then, in one step with publishing: it must not release, replace or close [hold], nor block.
     */
    fun publish(
        hold: Hold<*>,
        zone: ZoneId,
        from: Long,
        until: Long,
        cursor: Long,
        snapshot: ReplaySnapshot,
        returnTo: ReturnTarget = ReturnTarget.Live,
        source: ReplaySource? = null,
        beforePublish: () -> Unit = {},
    ): Replay? = synchronized(lock) {
        if (this.hold !== hold) return@synchronized null
        beforePublish()
        val opening = hold.hasWork
        publish(zone, from, until, cursor, snapshot, returnTo, source).also { openedReplay = it.takeIf { opening } }
    }

    /**
     * Shows a session at once, also before anything of it is loaded: the live frames stop right away.
     * Paused at [cursor]; [leave] goes back to [returnTo]. Drops a load of [open] that is still out and ends a
     * [hold]. [source] runs while the session's frames are collected and stops with them.
     */
    fun publish(
        zone: ZoneId,
        from: Long,
        until: Long,
        cursor: Long,
        snapshot: ReplaySnapshot = ReplaySnapshot(emptyMap(), ReplayLoad(from, until), highlight = null, version = 0),
        returnTo: ReturnTarget = ReturnTarget.Live,
        source: ReplaySource? = null,
    ): Replay {
        val replay = Replay(zone, from, until, snapshot, State(day = localDate(cursor, zone), cursor = cursor), returnTo, source)
        synchronized(lock) {
            openings++
            swapHold(null, replay)
        }
        return replay
    }

    /** What [replay] knows now; a paused one is drawn again in place, a playing one takes it from its next step. */
    fun update(replay: Replay, change: (ReplaySnapshot) -> ReplaySnapshot) = replay.change(change)

    fun highlight(replay: Replay, hex: AircraftHex?) {
        val key = hex?.uppercase()
        update(replay) { it.copy(highlight = key) }
        replay.state.update { if (it.landing != null && it.landing != key) it.copy(landing = null) else it }
    }

    /** Also drops a load that is still out and ends a [hold]. */
    fun close() = synchronized(lock) {
        openings++
        swapHold(null, null)
    }

    /** From [replay] to where it returns to, without the live map in between. Nothing while it is not shown. */
    fun leave(replay: Replay) = synchronized(lock) {
        if (_replay.value !== replay) return@synchronized
        openings++
        show(
            when (val target = replay.returnTo) {
                ReturnTarget.Live -> null
                is ReturnTarget.Session -> target.replay.also { earlier ->
                    earlier.state.update { if (it.playing) it.copy(playing = false, buffering = false, revision = it.revision + 1) else it }
                }
            }
        )
    }

    /**
     * Paused at the highlighted aircraft's first positions that day, or the day's start without any. While the
     * session's [AircraftSource] has not loaded that aircraft's hours up to them, at the day's start until it has: a
     * later position loaded already is no proof of none before it.
     */
    fun showDay(replay: Replay, date: LocalDate) {
        if (date !in replay.days) return
        val dayStart = maxOf(replay.day(date).start, replay.from)
        val hex = replay.hex
        val source = (replay.source as? AircraftSource)?.takeIf { hex != null && hex in it.hexes }
        if (source == null || hex == null) {
            val cursor = replay.timeline?.day(date)?.firstStart ?: dayStart
            replay.command { it.copy(day = date, cursor = cursor, playing = false) }
            return
        }
        when (val landing = source.landing(hex, date)) {
            is AircraftSource.Landing.At -> replay.command { it.copy(day = date, cursor = landing.time, playing = false) }
            AircraftSource.Landing.None -> replay.command { it.copy(day = date, cursor = dayStart, playing = false) }
            AircraftSource.Landing.Pending -> {
                replay.command { it.copy(day = date, cursor = dayStart, playing = false, landing = hex) }
                // The hours may have loaded since the source last looked for a landing
                source.land(replay)
            }
        }
    }

    /** Paused on [date] at [cursor], as it was left; nothing when it stands there already. */
    fun restore(replay: Replay, date: LocalDate, cursor: Long) {
        val state = replay.state.value
        if (state.day == date && state.cursor == cursor && !state.playing) return
        replay.command { it.copy(day = date, cursor = cursor, playing = false) }
    }

    /** Within the part of the current day the session covers; nothing when it covers none of it. */
    fun seek(replay: Replay, time: Long) = replay.command { state ->
        val shown = replay.day(state.day).shown(replay.from, replay.until) ?: return@command null
        state.copy(cursor = time.coerceIn(shown.start, shown.end - 1), playing = false)
    }

    /** Like [seek], anywhere in the session: onto the local day [time] falls on, in one command. */
    fun seekAcrossDays(replay: Replay, time: Long) = replay.command { state ->
        if (replay.until <= replay.from) return@command null
        val cursor = time.coerceIn(replay.from, replay.until - 1)
        state.copy(day = localDate(cursor, replay.zone), cursor = cursor, playing = false)
    }

    fun setPlaying(replay: Replay, playing: Boolean) = replay.command { it.copy(cursor = drawnCursor(replay, it), playing = playing) }

    /** For [replay] alone, also after leaving it to another session and coming back, see [Replay.wholeDay]. */
    fun setWholeDay(replay: Replay, on: Boolean) = replay.setWholeDay(on)

    /** See [Replay.statsTrail]; nothing while [replay] is not shown. */
    fun setStatsTrail(replay: Replay, trail: StatsTrail?) = synchronized(lock) {
        if (_replay.value === replay) replay.setStatsTrail(trail)
    }

    fun setSpeed(replay: Replay, speed: Int) = replay.command { state ->
        val cursor = drawnCursor(replay, state)
        val day = replay.day(state.day)
        val snapshot = replay.snapshot.value
        // Shown at the end already, playing on from there would start the day over, unless it goes on to the next date
        val ended = state.playing && continuation(replay, snapshot, day) == null && snapshot.clock.playFrom(day, cursor) != cursor
        state.copy(cursor = cursor, speed = speed, playing = state.playing && !ended)
    }

    /** While playing, the display is ahead of [State.cursor] by up to a step, a pause stops where it shows. */
    private fun drawnCursor(replay: Replay, state: State): Long {
        val sent = replay.sent?.takeIf { state.playing && it.playback != null && it.cursor == state.cursor && it.sessionDay.date == state.day }
        return sent?.cursorAt(serverClock.elapsed()) ?: state.cursor
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val frames: Flow<MapAircraftProvider.Frame> = flow {
        val collection = FramesCollection()
        try {
            emitAll(
                shown.flatMapLatest { shown ->
                    when (shown) {
                        is Replay -> {
                            resume = true
                            replayFrames(shown, producers.incrementAndGet()).onEach { noteSent(it, shown, collection) }
                        }

                        // The frame drawn last stays, also for a view made again meanwhile, e.g. on a rotation. The
                        // opening loads as long as the frames are collected
                        is Hold<*> -> flow<MapAircraftProvider.Frame> {
                            restorable(shown, collection)?.let { emit(it) }
                            shown.runWork()
                        }

                        else -> {
                            val producer = producers.incrementAndGet()
                            flow {
                                // Before the provider starts collecting, so its first frame is already the fresh start
                                if (resume) provider.prepareResume()
                                resume = false
                                emitAll(provider.frames.map { it.copy(producer = producer) }.onEach { noteSent(it, LIVE, collection) })
                            }
                        }
                    }
                }
            )
        } finally {
            // Once no view shows the map, a hold taken later had nothing drawn to keep
            synchronized(lock) { if (hold == null) forgetDrawn() }
        }
    }

    private fun noteSent(frame: MapAircraftProvider.Frame, by: Any, collection: FramesCollection) = synchronized(lock) {
        collection.sent = true
        // A session's frame sent after it stopped being shown is never restored
        if (by is Replay && by !== _replay.value) {
            forgetDrawn()
        } else {
            drawn = frame
            drawnBy = by
        }
    }

    /** Under lock. */
    private fun forgetDrawn() {
        drawn = null
        drawnBy = null
    }

    /**
     * The frame drawn before [hold], for a collection that has no frame yet, when it came from what the hold keeps
     * behind it. Never one of a source that checks again before it draws: what it drew may no longer be its to show.
     */
    private fun restorable(hold: Hold<*>, collection: FramesCollection): MapAircraftProvider.Frame? = synchronized(lock) {
        if (collection.sent || this.hold !== hold) return@synchronized null
        val behind: Any = _replay.value ?: LIVE
        if (drawnBy !== behind) return@synchronized null
        if ((behind as? Replay)?.source?.revalidatesBeforeDrawing == true) return@synchronized null
        drawn?.also { collection.sent = true }
    }

    private fun replayFrames(replay: Replay, producer: Long): Flow<MapAircraftProvider.Frame> = channelFlow {
        val running = AtomicBoolean(true)
        // A child of the collection: leaving the session or the screen cancels its loads. Started before the first
        // frame, so what the source holds back until it runs again is not drawn
        replay.source?.let { source -> launch(start = CoroutineStart.UNDISPATCHED) { source.run(this@MapFrames, replay) } }
        try {
            // Playback's own cursor steps keep the revision, only commands start this over
            replay.state.distinctUntilChangedBy { it.revision }.collectLatest { commanded ->
                var day = replay.day(commanded.day)
                if (!commanded.playing) {
                    // What the session learns is drawn in place, the cursor stays
                    combine(
                        replay.snapshot.distinctUntilChangedBy { it.version to it.highlight },
                        replay.wholeDay,
                        replay.statsTrail,
                    ) { snapshot, _, trail -> snapshot to trail }.collect { (snapshot, trail) ->
                        send(frame(replay, snapshot, day, commanded.cursor, producer, trail = trail))
                    }
                    return@collectLatest
                }
                var snapshot = replay.snapshot.value
                // A Stats flight going on past the day plays on into the next date from the cursor, not the day over
                val from = if (continuation(replay, snapshot, day) != null) commanded.cursor else snapshot.clock.playFrom(day, commanded.cursor)
                var state = commanded.copy(cursor = from)
                if (!replay.state.compareAndSet(commanded, state)) return@collectLatest
                // Real time between steps drives the cursor, so a late step catches up instead of slowing down
                var last = serverClock.elapsed()
                var holdUntil = Long.MIN_VALUE
                var drawn = snapshot
                fun playback() = MapAircraftProvider.Playback(snapshot, snapshot.clock, state.speed, last, holdUntil, running)
                var sentWholeDay = false
                var sentTrail: StatsTrail? = null
                fun drawnModeChanged() = replay.drawsWholeDay != sentWholeDay || replay.statsTrail.value != sentTrail
                suspend fun sendPlaying(
                    cursor: Long,
                    playback: MapAircraftProvider.Playback?,
                    buffering: Boolean = false,
                    holding: Boolean = false,
                ) {
                    val trail = replay.statsTrail.value
                    val frame = frame(replay, snapshot, day, cursor, producer, playback, buffering, holding, trail)
                    sentWholeDay = frame.replay!!.wholeDay
                    sentTrail = trail
                    send(frame)
                }
                sendPlaying(state.cursor, playback())
                while (true) {
                    delay(REPLAY_TICK)
                    val now = serverClock.elapsed()
                    val latest = replay.snapshot.value
                    if (latest !== snapshot) {
                        snapshot = latest
                        // The wait for an hour to load takes no time of the history
                        if (state.buffering) last = now
                    }
                    if (now < holdUntil) {
                        // Whole day or the Stats trail redrawn where the display rests, the hold and its clock stay as they are
                        if (drawnModeChanged()) {
                            drawn = snapshot
                            sendPlaying(state.cursor, playback(), state.buffering, holding = true)
                        }
                        continue
                    }
                    // Counted like Replay.cursorAt, MapFramesTest checks that the two agree. Data that came since the
                    // frame drawn last plays on, but never behind where that frame's clock got the display: from there
                    // the new data decides whether playback goes on, waits or ends. Waiting for an hour, the new data
                    // is what ends the wait.
                    val elapsed = (now - maxOf(last, holdUntil)) * state.speed
                    val step = if (state.buffering || snapshot === drawn) {
                        snapshot.clock.advance(day, state.cursor, elapsed)
                    } else {
                        val floor = drawn.clock.advance(day, state.cursor, elapsed)
                        val ahead = snapshot.clock.advance(day, state.cursor, elapsed)
                        when {
                            ahead.cursor >= floor.cursor -> ahead
                            // Rested on a sighting the new data still holds alone, played from it would count as passed
                            floor.holdMs > 0 && snapshot.clock.restsOn(day, floor.cursor) -> floor
                            else -> snapshot.clock.advance(day, floor.cursor, 0)
                        }
                    }
                    last = now
                    if (step.holdMs > 0) holdUntil = now + step.holdMs
                    val nextDay = if (step.playing) null else continuation(replay, snapshot, day)
                    val next = when {
                        step.playing -> state.copy(cursor = step.cursor, buffering = step.buffering)
                        // Not a command: this collector plays on, Play's start of the day over does not apply
                        nextDay != null -> state.copy(day = nextDay.date, cursor = nextDay.start, buffering = false)
                        else -> state.copy(cursor = step.cursor, playing = false, buffering = false, revision = state.revision + 1)
                    }
                    // A command in between wins, the collector is already starting over with it
                    if (!replay.state.compareAndSet(state, next)) return@collectLatest
                    if (nextDay != null) {
                        day = nextDay
                        holdUntil = Long.MIN_VALUE
                    }
                    // Still waiting where the last frame shows, that frame stays right
                    val unchanged = step.buffering && state.buffering && next.cursor == state.cursor && snapshot === drawn &&
                        !drawnModeChanged()
                    state = next
                    if (unchanged) continue
                    drawn = snapshot
                    sendPlaying(state.cursor, playback().takeIf { state.playing }, state.buffering, holding = step.holdMs > 0)
                    if (!state.playing) return@collectLatest
                }
            }
        } finally {
            running.set(false)
            // Leaving the screen pauses, coming back does not jump ahead by the time away
            replay.state.update {
                if (it.playing) it.copy(playing = false, buffering = false, revision = it.revision + 1) else it
            }
        }
    }.flowOn(dispatcherProvider.Default)

    /**
     * The date after [day] that playback goes on with instead of ending: while the highlighted aircraft's Stats flight
     * lasts past [day] and the session covers more of it.
     */
    private fun continuation(replay: Replay, snapshot: ReplaySnapshot, day: ReplayDay): ReplayDay? {
        val trail = replay.statsTrail.value ?: return null
        if (!trail.hex.equals(snapshot.highlight, ignoreCase = true)) return null
        if (trail.flightEnd < day.end || replay.until <= day.end) return null
        val next = day.date.plusDays(1)
        return if (next in replay.days) replay.day(next) else null
    }

    private fun frame(
        replay: Replay,
        snapshot: ReplaySnapshot,
        day: ReplayDay,
        cursor: Long,
        producer: Long,
        playback: MapAircraftProvider.Playback? = null,
        buffering: Boolean = false,
        holding: Boolean = false,
        trail: StatsTrail? = replay.statsTrail.value,
    ): MapAircraftProvider.Frame {
        return MapAircraftProvider.Frame(
            traffic = emptyList(),
            trafficVersion = 0,
            fades = emptyMap(),
            selectedHex = snapshot.highlight,
            selected = snapshot.planeAt(cursor),
            selectedDetails = null,
            selectedMissing = null,
            selectedTrail = emptyList(),
            selectedTrailHead = null,
            tracks = null,
            viewport = null,
            onScreen = emptyList(),
            shownCount = 0,
            capped = false,
            totalMatching = null,
            producer = producer,
            replay = MapAircraftProvider.Replay(
                day = replay.highlightedTrail(snapshot, day, trail),
                cursor = cursor,
                playback = playback,
                sessionDay = day,
                planes = snapshot.planesAt(cursor, withHighlight = false),
                buffering = buffering,
                holding = holding,
                tracks = snapshot.tracks,
                wholeDay = replay.drawsWholeDay,
            ),
        ).also { replay.sent = it.replay }
    }

    companion object {
        val SPEEDS = listOf(60, 300, 1_800)
        const val DEFAULT_SPEED = 300
        private val REPLAY_TICK = 33.milliseconds
        private val LIVE = Any()

        internal fun localDate(time: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    }
}

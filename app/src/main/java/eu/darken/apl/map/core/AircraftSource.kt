package eu.darken.apl.map.core

import androidx.annotation.VisibleForTesting
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.ReplayLoad.Companion.HOUR_MS
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksResponse
import eu.darken.apl.server.api.TrailPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject

/**
 * Replays [hexes] together, [highlight] among them, loaded in pages of up to 100 aircraft and up to 7 days.
 *
 * Order, within the shown day but for the requested hours: a buffering playback's hour, while playing the cursor's hour
 * and the next, the highlighted aircraft's day, the cursor's hour and the next, a provisional cursor hour due again,
 * the hours outside the shown day asked for with [requestExtraHours], then the rest of the shown day. Only that order
 * decides; work for hours no longer wanted is not sent.
 */
class AircraftSource internal constructor(
    hexes: Collection<AircraftHex>,
    highlight: AircraftHex?,
    window: ReplayWindow,
    zone: ZoneId,
    private val clip: HistoryTrackAssembly.Clip,
    private val repo: HistoryTracksRepo,
    private val store: HistoryStore,
    private val accessRepo: AccessRepo,
    serverClock: ServerClock,
    private val maxResidentPoints: Int = MAX_RESIDENT_POINTS,
) : PagedReplaySource(window, zone, serverClock, TAG, accessRepo.state) {

    class Factory @Inject constructor(
        private val repo: HistoryTracksRepo,
        private val store: HistoryStore,
        private val accessRepo: AccessRepo,
        private val serverClock: ServerClock,
    ) {
        fun create(
            hexes: Collection<AircraftHex>,
            highlight: AircraftHex?,
            window: ReplayWindow,
            zone: ZoneId,
            clip: HistoryTrackAssembly.Clip = HistoryTrackAssembly.Clip.AIRCRAFT,
        ) = AircraftSource(hexes, highlight, window, zone, clip, repo, store, accessRepo, serverClock)
    }

    sealed interface Opening {
        data class At(val cursor: Long) : Opening

        /** None of the aircraft was seen in the whole window. */
        data object Empty : Opening

        /** A page failed or a problem holds loading, see [problem]. For [Target.Exact] also a time it can't open at. */
        data object Failed : Opening

        /** Where [opening] puts the cursor, worked out on the highlighted aircraft's hours alone. */
        sealed interface Target {
            /** Its newest positions, see [opening]. */
            data object Newest : Target

            /** [time] where it has a position then, else [otherwise]. */
            data class At(val time: Long, val otherwise: Target) : Target

            /** Where [HistoryTimeline.replayTimeFor] puts `[from, until)` on all of its hours. */
            data class Nearest(val from: Long, val until: Long) : Target

            /**
             * [time] once its hours loaded as for [At], with or without a position then. [Opening.Failed] without a
             * highlight or outside the window, never another time.
             */
            data class Exact(val time: Long) : Target
        }
    }

    /** What [observedPoints] found. */
    sealed interface ObservedPoints {
        /** Ascending, one per time. */
        data class Points(val points: List<TrailPoint>) : ObservedPoints

        /** Not every hour of the range is loaded for the highlighted aircraft, or there is none. */
        data object Unavailable : ObservedPoints
    }

    /** Where [MapFrames.showDay] puts the cursor for a highlighted aircraft, see [landing]. */
    internal sealed interface Landing {
        /** Its first position of the day. */
        data class At(val time: Long) : Landing

        /** It has none that day. */
        data object None : Landing

        /** Not all of its hours of the day up to its first position have loaded. */
        data object Pending : Landing
    }

    val highlight: AircraftHex? = highlight?.uppercase()

    /** Uppercase, without duplicates, [highlight] included. Fixed for the session. */
    val hexes: List<AircraftHex> = (hexes.map { it.uppercase() } + listOfNotNull(this.highlight)).distinct()

    /** Pages over [ids] (wire ids) and `[from, until)`, following `next`. */
    private inner class Chain(
        val ids: List<String>,
        from: Long,
        until: Long,
        val refresh: Boolean,
        progress: Map<Long, HistoryHourProgress>,
        /** For [requestExtraHours]: one aircraft, hours it ends without are unavailable for that aircraft only. */
        val narrow: Boolean = false,
    ) {
        val members: Set<AircraftHex> = ids.mapTo(HashSet()) { it.uppercase() }
        val progress = HashMap(progress)

        /** Elapsed time a provisional hour completed at. */
        val completedAt = HashMap<Long, Long>()

        /** The page to send next, null once the chain ended. */
        var operation: HistoryTracksOperation? = repo.newPage(ids, from, until)
        var failed = false

        /** Answers in a row that moved no hour on. */
        var idlePages = 0

        val isOpen: Boolean get() = operation != null

        init {
            log(TAG) {
                val kind = listOfNotNull("narrow".takeIf { narrow }, "refresh".takeIf { refresh }).joinToString("") { ", $it" }
                "Chain for ${ids.size} aircraft over ${utc(from)}..${utc(until)}$kind"
            }
        }

        fun isPending(hour: Long): Boolean = progress[hour]?.isComplete == false
    }

    private sealed interface Demand {
        /** [narrow]: [hexes]' one aircraft alone, over [hours] only, see [loadNarrow]. */
        data class Load(val hours: List<Long>, val hexes: Collection<AircraftHex>, val narrow: Boolean = false) : Demand

        data class Refresh(val hour: Long) : Demand
    }

    // All under lock
    private val chains = mutableListOf<Chain>()
    private val known = HashMap<AircraftHex, HashMap<Long, AircraftHourChunk>>()

    /** Hours a finished chain never completed, nothing can be loaded there. */
    private val unavailable = HashSet<Long>()

    /**
     * As [unavailable] for scheduling, for a narrow chain's aircraft only, until a retry. Not loaded for that aircraft's
     * track and failed in the session's load: nothing loads it again before a retry.
     */
    private val unavailableFor = HashMap<AircraftHex, HashSet<Long>>()

    /**
     * As [unavailable], for one aircraft only: the requested hours a chain of several aircraft ended without, for its
     * aircraft other than the requested one. A retry doesn't clear them.
     */
    private val goneFor = HashMap<AircraftHex, HashSet<Long>>()

    /**
     * Loaded hours whose reload failed, by the batch that failed, until that batch's reload completes them; a retry
     * alone doesn't, nor does another batch's reload of the same hour.
     */
    private val refreshFailures = HashSet<Pair<Set<AircraftHex>, Long>>()
    private val storeChecked = HashSet<Pair<AircraftHex, Long>>()
    private val tracks = HashMap<AircraftHex, HistoryTimeline>()
    private var wanted: Set<Long> = emptySet()
    private var inFlight: Chain? = null

    /** What [landing] reads without lock: the tracks and loaded hours of one publish, see [loaded]. */
    private class LoadedView(
        val tracks: Map<AircraftHex, HistoryTimeline>,
        val known: Map<AircraftHex, Set<Long>>,
        val unavailable: Set<Long>,
        val goneFor: Map<AircraftHex, Set<Long>>,
        val unavailableFor: Map<AircraftHex, Set<Long>>,
    ) {
        fun loaded(hex: AircraftHex, hour: Long): Boolean =
            countsLoaded(hour, known[hex]?.contains(hour) == true, unavailable, goneFor[hex], unavailableFor[hex])
    }

    @Volatile
    private var landingView = LoadedView(emptyMap(), emptyMap(), emptySet(), emptyMap(), emptyMap())

    /** The server's, from the first answer or held hour; null before either. */
    private var maxGapMs: Long? = null

    private data class ExtraRequest(val owner: Any?, val hex: AircraftHex?, val hours: Set<Long>, val revision: Long)

    private val windowHours = window.hours.toHashSet()
    private val extra = MutableStateFlow(ExtraRequest(null, null, emptySet(), 0))

    // Under lock: the request steps plan with
    private var planned = extra.value

    /**
     * Also loads [hours] of [hex] outside the shown day, e.g. those a flight runs into. Replaces the request before
     * it, whatever its owner. Ignored unless [hex] is one of [hexes]; hours outside the window are left out.
     * [ReplaySnapshot.requested] tells how far they loaded.
     */
    fun requestExtraHours(owner: Any, hex: AircraftHex, hours: Set<Long>) {
        val upper = hex.uppercase()
        if (upper !in hexes) return
        val inWindow = hours.filterTo(HashSet()) { it in windowHours }
        changeRequest { current ->
            if (current.owner == owner && current.hex == upper && current.hours == inWindow) {
                current
            } else {
                ExtraRequest(owner, upper, inWindow, current.revision + 1)
            }
        }
    }

    /** Ends [owner]'s [requestExtraHours]; nothing when another owner's request replaced it. */
    fun clearExtraHours(owner: Any) = changeRequest { current ->
        if (current.owner != owner) current else ExtraRequest(null, null, emptySet(), current.revision + 1)
    }

    private fun changeRequest(change: (ExtraRequest) -> ExtraRequest) {
        while (true) {
            val current = extra.value
            val next = change(current)
            if (next === current) return
            if (extra.compareAndSet(current, next)) break
        }
        recheckPending()
    }

    override fun takeRequest(): Long {
        val current = extra.value
        if (current != planned) {
            planned = current
            publish(emptySet())
        }
        return current.revision
    }

    override fun requestRevisions(): Flow<Long> = extra.map { it.revision }

    /**
     * Loads the highlighted aircraft's hours [target] needs and opens there, nothing of the other aircraft. Without a
     * highlight, or when it has nothing of the window, searches all aircraft day by day, newest first, and opens at the
     * newest positions found. Not needed to publish the session somewhere else, [snapshot] has what is loaded.
     */
    suspend fun opening(target: Opening.Target = Opening.Target.Newest): Opening {
        val hex = highlight ?: return if (target is Opening.Target.Exact) Opening.Failed else newestOfAll()
        return when (val resolved = resolve(hex, target)) {
            Opening.Empty -> newestOfAll()
            else -> resolved
        }
    }

    /** [Opening.Empty] when [hex] has nothing of the window. */
    private suspend fun resolve(hex: AircraftHex, target: Opening.Target): Opening = when (target) {
        Opening.Target.Newest -> newest(hex)
        is Opening.Target.At -> at(hex, target)
        is Opening.Target.Nearest -> nearest(hex, target.from, maxOf(target.until, target.from + 1))
        is Opening.Target.Exact -> exact(hex, target.time)
    }

    /**
     * The start of [hex]'s newest stretch, on the newest day with any of its positions. A stretch begun before that day
     * is followed back one day at most: an aircraft seen all week would otherwise load all of it.
     */
    private suspend fun newest(hex: AircraftHex): Opening {
        for (date in days.asReversed()) {
            if (!loadFor(hex, dayHours(date))) return Opening.Failed
            val latest = timelineOf(hex)?.takeIf { !it.day(date).isEmpty }?.latestStart()
            if (latest == null) {
                log(TAG) { "Nothing of $hex on $date" }
                continue
            }
            // Begins where its loaded hours begin, it may have begun before. Half an hour off UTC the day's first hour
            // begins on the day before, so a stretch can begin on that day without starting at an hour.
            val before = latest - HOUR_MS
            val beganBefore = MapFrames.localDate(latest, zone).isBefore(date) ||
                (latest == ReplayLoad.hourOf(latest) && before in window && !lock.withLock { covered(hex, before) })
            if (!beganBefore) return landedOn(hex, latest)
            val previous = date.minusDays(1)
            if (!loadFor(hex, dayHours(previous))) return Opening.Failed
            val earlier = timelineOf(hex)?.latestStart() ?: latest
            return landedOn(hex, maxOf(earlier, ReplayDay.of(previous, zone).start, window.from))
        }
        return Opening.Empty
    }

    /** [cursor] once [hex]'s hours of its local day loaded. */
    private suspend fun landedOn(hex: AircraftHex, cursor: Long): Opening =
        if (loadFor(hex, dayHours(MapFrames.localDate(cursor, zone)))) Opening.At(cursor) else Opening.Failed

    /** [target]'s time once [hex]'s hours of its day and the hour each side of it loaded. */
    private suspend fun at(hex: AircraftHex, target: Opening.Target.At): Opening {
        if (!loadFor(hex, hoursAround(target.time))) return Opening.Failed
        if (timelineOf(hex)?.positionAt(target.time) != null) return Opening.At(target.time)
        return resolve(hex, target.otherwise)
    }

    /** [time] once [hex]'s hours around it loaded as for [at]. */
    private suspend fun exact(hex: AircraftHex, time: Long): Opening {
        if (time < window.from || time >= window.until) return Opening.Failed
        if (!loadFor(hex, hoursAround(time))) return Opening.Failed
        return Opening.At(time)
    }

    /** The window's hours of [time]'s local day and the hour each side of [time]'s. */
    private fun hoursAround(time: Long): List<Long> {
        val hour = ReplayLoad.hourOf(time)
        // A sighting or an edge just across the hour's bounds counts too
        return (dayHours(MapFrames.localDate(time, zone)) + listOf(hour - HOUR_MS, hour + HOUR_MS))
            .filter { it in window }
            .distinct()
            .sorted()
    }

    /**
     * The highlighted aircraft's observed positions in `[from, toInclusive]`, with every UTC hour of the range loaded
     * for it alone first, from the store or else in pages. A position counts only in the hour that owns it, not where
     * another hour's answer carries it as a neighbour. [ObservedPoints.Unavailable] when an hour of the range didn't
     * load for it: a count over that hour would prove nothing.
     */
    suspend fun observedPoints(from: Long, toInclusive: Long): ObservedPoints {
        val hex = highlight ?: return ObservedPoints.Unavailable
        if (toInclusive < from) return ObservedPoints.Unavailable
        val hours = (ReplayLoad.hourOf(from)..ReplayLoad.hourOf(toInclusive) step HOUR_MS).toList()
        if (hours.any { it !in window }) return ObservedPoints.Unavailable
        if (!loadFor(hex, hours)) return ObservedPoints.Unavailable
        return lock.withLock {
            val chunks = known[hex]
            // Covered also takes an hour a chain ended without, it has no positions to count
            if (held || chunks == null || hours.any { it !in chunks }) return@withLock ObservedPoints.Unavailable
            val points = hours.flatMap { hour ->
                val chunk = chunks.getValue(hour)
                chunk.segments.flatten()
                    .filter { it.provenance == Provenance.OBSERVED && it.observedAt >= chunk.from && it.observedAt < chunk.until }
                    .map { it.point }
            }
                .filter { it.observedAt in from..toInclusive }
                .sortedBy { it.observedAt }
                .distinctBy { it.observedAt }
            ObservedPoints.Points(points)
        }
    }

    /**
     * Where [HistoryTimeline.replayTimeFor] puts `[from, until)` on all of [hex]'s hours. Its hours and the one each
     * side load first, then more each side, twice as many each time, until a time is found and every hour closer to
     * `[from, until)` than that time is loaded, then that time's day.
     */
    private suspend fun nearest(hex: AircraftHex, from: Long, until: Long): Opening {
        val hours = window.hours
        if (hours.isEmpty()) return Opening.Empty
        val first = hours.first()
        val last = hours.last()
        var low = (ReplayLoad.hourOf(from) - HOUR_MS).coerceIn(first, last)
        var high = (ReplayLoad.hourOf(until - 1) + HOUR_MS).coerceIn(low, last)
        if (!loadFor(hex, (low..high step HOUR_MS).toList())) return Opening.Failed
        var step = HOUR_MS
        while (true) {
            lock.withLock {
                while (low > first && covered(hex, low - HOUR_MS)) low -= HOUR_MS
                while (high < last && covered(hex, high + HOUR_MS)) high += HOUR_MS
            }
            val found = timelineOf(hex)?.replayTimeFor(from, until)
            if (found != null && found >= from && found < until) return landedOn(hex, found)
            val needLow: Long
            val needHigh: Long
            if (found != null) {
                val distance = if (found < from) from - found else found - (until - 1)
                // An earlier time as close wins, so the earlier side goes out to the same distance
                needLow = ReplayLoad.hourOf(from - distance).coerceAtLeast(first)
                needHigh = ReplayLoad.hourOf(until - 1 + distance).coerceAtMost(last)
                if (needLow >= low && needHigh <= high) return landedOn(hex, found)
            } else if (low == first && high == last) {
                return Opening.Empty
            } else {
                needLow = (low - step).coerceAtLeast(first)
                needHigh = (high + step).coerceAtMost(last)
                step *= 2
            }
            if (needLow < low && !loadFor(hex, (needLow until low step HOUR_MS).toList())) return Opening.Failed
            if (needHigh > high && !loadFor(hex, (high + HOUR_MS..needHigh step HOUR_MS).toList())) return Opening.Failed
            low = minOf(low, needLow)
            high = maxOf(high, needHigh)
        }
    }

    private suspend fun timelineOf(hex: AircraftHex): HistoryTimeline? = lock.withLock { tracks[hex] }

    /** [hours] of [hex] alone, see [loadAll]. */
    private suspend fun loadFor(hex: AircraftHex, hours: List<Long>): Boolean =
        hours.isEmpty() || loadAll(Demand.Load(hours, listOf(hex)))

    /** Searches all aircraft day by day, newest first. */
    private suspend fun newestOfAll(): Opening {
        for (date in days.asReversed()) {
            if (!loadAll(Demand.Load(dayHours(date), hexes))) return Opening.Failed
            val newest = lock.withLock {
                // Of this day only: a stretch across its midnight starts on the day before
                tracks.values.mapNotNull { timeline ->
                    val day = timeline.day(date)
                    (day.stretches.map { it.start } + day.sightings.map { it.observedAt }).maxOrNull()
                }.maxOrNull()
            }
            if (newest != null) return Opening.At(newest)
            log(TAG) { "Nothing on $date" }
        }
        return Opening.Empty
    }

    /** False when a page failed or a problem held loading before all of [demand] loaded. */
    private suspend fun loadAll(demand: Demand.Load): Boolean {
        while (true) {
            val step = lock.withLock {
                if (!prepare()) return false
                advance(listOf(demand), cursorHour = null, bounded = false)
            }
            if (step is Step.Idle) break
        }
        return lock.withLock { demand.hours.all { hour -> demand.hexes.all { covered(it, hour) } } }
    }

    override suspend fun step(state: MapFrames.State): Step {
        val session = steppingSession
        evict(state, session)
        val demands = demands(state, planned, priorityHex = effectiveHighlight(session))
        val step = advance(demands, cursorHour = ReplayLoad.hourOf(state.cursor), bounded = true)
        // A folded page or the hours taken from the store may have brought the session over its budget, and an idle
        // step is the last one until the session changes. The session may have moved on while the page was out.
        evict(session?.state?.value ?: state, session)
        return step
    }

    /**
     * The aircraft [replay] highlights now, if one of [hexes]; [highlight] without a session. A highlight cleared in the
     * session stays cleared.
     */
    private fun effectiveHighlight(replay: MapFrames.Replay?): AircraftHex? =
        if (replay == null) highlight else replay.snapshot.value.highlight?.takeIf { it in hexes }

    /**
     * While the resident hours hold more than [maxResidentPoints] positions, drops final hours farthest from the shown
     * day, never one [keeps] holds on to. A dropped hour loads again as any other, from the store while it holds it.
     */
    private fun evict(state: MapFrames.State, session: MapFrames.Replay?) {
        val budget = maxResidentPoints.toLong()
        var total = known.values.sumOf { hours -> hours.values.sumOf { it.pointCount.toLong() } }
        if (total <= budget) return
        val before = total
        val day = ReplayDay.of(state.day, zone)
        val kept = keeps(state, day, session)
        val candidates = known.flatMap { (hex, hours) ->
            // An empty hour frees nothing
            hours.values.filter { it.isFinal && it.pointCount > 0 && !kept(hex, it.hour) }
        }.sortedWith(compareByDescending<AircraftHourChunk> { distance(it.hour, day) }.thenBy { it.hour }.thenBy { it.hex })
        val changed = HashSet<AircraftHex>()
        var evicted = 0
        for (chunk in candidates) {
            if (total <= budget) break
            drop(chunk.hex, chunk.hour)
            total -= chunk.pointCount
            changed.add(chunk.hex)
            evicted++
        }
        if (evicted > 0) log(TAG) { "Dropped $evicted hours far from ${state.day}, $before positions before, $total after" }
        if (total > budget) log(TAG) { "The hours kept for ${state.day} hold $total positions, over $budget" }
        if (changed.isNotEmpty()) publish(changed)
    }

    /**
     * Whether [evict] keeps an aircraft's hour for [state] of [session]: the shown [day] and the cursor's hour and the
     * next for all, the hours within [EXTRA_HOURS_BOUND_MS] of [day] of the aircraft highlighted now and of the requested
     * aircraft, the requested hours, those a chain still loads or holds as provisional, each aircraft's newest hour with
     * positions, and hours covered without their chunk.
     */
    private fun keeps(state: MapFrames.State, day: ReplayDay, session: MapFrames.Replay?): (AircraftHex, Long) -> Boolean {
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val everyone = dayHours(state.day).toHashSet().apply {
            add(cursorHour)
            add(cursorHour + HOUR_MS)
        }
        val held = HashSet<Pair<AircraftHex, Long>>()
        // Its next request may walk back over hours an earlier one loaded
        val banded = HashSet<AircraftHex>()
        effectiveHighlight(session)?.let { banded.add(it) }
        listOf(planned, extra.value).forEach { request ->
            request.hex?.let { hex ->
                banded.add(hex)
                request.hours.forEach { held.add(hex to it) }
            }
        }
        chains.forEach { chain ->
            chain.progress.forEach { (hour, hourProgress) ->
                if (!hourProgress.isComplete || hourProgress.isProvisional) chain.members.forEach { held.add(it to hour) }
            }
        }
        // A timeline whose resident hours are all empty is dropped, its registration and type with it
        val newest = known.mapValues { (_, hours) -> hours.values.filter { !it.isEmpty }.maxOfOrNull { it.hour } }
        return { hex, hour ->
            hour in everyone ||
                (hex to hour) in held ||
                newest[hex] == hour ||
                (hex in banded && hour >= day.start - EXTRA_HOURS_BOUND_MS && hour < day.end + EXTRA_HOURS_BOUND_MS) ||
                // Covered without it, nothing would load it again
                hour in unavailable ||
                goneFor[hex]?.contains(hour) == true ||
                unavailableFor[hex]?.contains(hour) == true
        }
    }

    /** How far [hour] lies outside [day], 0 inside or next to it. */
    private fun distance(hour: Long, day: ReplayDay): Long = when {
        hour + HOUR_MS <= day.start -> day.start - (hour + HOUR_MS)
        hour >= day.end -> hour - day.end
        else -> 0L
    }

    /** [hex]'s [hour] out of the session: [missing] asks the store for it again, and its answer goes from the chains. */
    private fun drop(hex: AircraftHex, hour: Long) {
        known[hex]?.remove(hour)
        storeChecked.remove(hex to hour)
        val id = hex.lowercase()
        for (chain in chains) {
            if (hex !in chain.members) continue
            // Nothing folds or reads a final hour's answer again
            val progress = chain.progress[hour]?.takeIf { it.isFinal && id in it.aircraft } ?: continue
            chain.progress[hour] = progress.copy(aircraft = progress.aircraft - id)
        }
    }

    /** Positions held by aircraft and hour. */
    @VisibleForTesting
    internal suspend fun resident(): Map<AircraftHex, Map<Long, Int>> = lock.withLock {
        known.mapValues { (_, hours) -> hours.mapValues { it.value.pointCount } }
    }

    /** The requested hours are not among them, see [requested]. */
    private fun hoursOf(demands: List<Demand>): Set<Long> = demands.flatMapTo(HashSet()) {
        when (it) {
            is Demand.Load -> if (it.narrow) emptyList() else it.hours
            is Demand.Refresh -> listOf(it.hour)
        }
    }

    override fun onRetry() {
        chains.forEach {
            it.failed = false
            it.idlePages = 0
        }
        val cleared = unavailableFor.keys.toSet()
        unavailableFor.clear()
        publish(cleared)
    }

    /** [priorityHex]'s shown day ahead of the others' hours, null for none. */
    private fun demands(state: MapFrames.State, request: ExtraRequest, priorityHex: AircraftHex?): List<Demand> {
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val day = dayHours(state.day)
        // Playback ends with the day, the next day's first hour waits until that day is shown
        val around = listOf(cursorHour, cursorHour + HOUR_MS).filter { it in day }
        val rest = day.filter { it > cursorHour + HOUR_MS } + day.filter { it < cursorHour }
        // The shown day's hours load with the day's batches
        val extraHours = request.hours.filter { it !in day }.sorted()
        return buildList<Demand> {
            if (state.buffering) add(Demand.Load(listOf(cursorHour).filter { it in day }, hexes))
            if (state.playing) add(Demand.Load(around, hexes))
            // Ahead of the others, whose chains leave out what it loads
            priorityHex?.let { add(Demand.Load(day, listOf(it))) }
            add(Demand.Load(around, hexes))
            add(Demand.Refresh(cursorHour))
            request.hex?.takeIf { extraHours.isNotEmpty() }?.let { add(Demand.Load(extraHours, listOf(it), narrow = true)) }
            add(Demand.Load(rest, hexes))
        }
    }

    /** [bounded]: a chain whose answers move no hour on fails after [MAX_IDLE_PAGES] of them. */
    private suspend fun advance(demands: List<Demand>, cursorHour: Long?, bounded: Boolean): Step {
        if (accessRepo.state.value?.offersHistoryTracks != true) {
            log(TAG, WARN) { "History tracks are not offered, loading stops" }
            stop(ReplaySource.Problem.TIER_RESTRICTED)
            publish(emptySet())
            return Step.Idle()
        }
        wanted = hoursOf(demands)
        val fresh = HashSet<AircraftHex>()
        val chain = next(demands, fresh)
        if (chain == null) {
            publish(fresh)
            return Step.Idle(cursorHour?.let { refreshDue(it) })
        }
        if (fresh.isNotEmpty()) publish(fresh)
        send(chain, bounded)
        return Step.Sent
    }

    private fun next(demands: List<Demand>, fresh: MutableSet<AircraftHex>): Chain? {
        for (demand in demands) {
            when (demand) {
                is Demand.Load -> load(demand, fresh)?.let { return it }
                is Demand.Refresh -> refresh(demand.hour)?.let { return it }
            }
        }
        return null
    }

    private fun load(demand: Demand.Load, fresh: MutableSet<AircraftHex>): Chain? {
        if (demand.narrow) return loadNarrow(demand, fresh)
        val hours = demand.hours
        for (index in hours.indices) {
            val hour = hours[index]
            val missing = missing(demand.hexes, hour, fresh)
            if (missing.isEmpty()) continue
            chains.firstOrNull { chain ->
                chain.isOpen && !chain.failed && chain.isPending(hour) && chain.members.any { it in missing }
            }?.let { return it }
            val unowned = unowned(missing, hour)
            if (unowned.isEmpty()) continue
            // Following hours that lack the same aircraft go into the same pages
            var end = hour + HOUR_MS
            var following = index + 1
            while (
                following < hours.size &&
                hours[following] == end &&
                end + HOUR_MS - hour <= HistoryTrackPlanning.MAX_RANGE_MS &&
                unowned(missing(demand.hexes, end, fresh), end) == unowned
            ) {
                end += HOUR_MS
                following++
            }
            val ids = HistoryTrackPlanning.batches(unowned).first()
            val progress = (hour until end step HOUR_MS).associateWith { HistoryHourProgress(it) }
            return Chain(ids, hour, end, refresh = false, progress).also { chains.add(it) }
        }
        return null
    }

    /**
     * Resumes only a chain of the demand's aircraft alone within its hours, else starts one over the following hours
     * the aircraft lacks, also where a broader chain still has the aircraft's hour to load: that chain's pages would
     * bring its other aircraft and hours along.
     */
    private fun loadNarrow(demand: Demand.Load, fresh: MutableSet<AircraftHex>): Chain? {
        val only = demand.hexes.toSet()
        val hours = demand.hours
        val requested = hours.toHashSet()
        fun loading(hour: Long) = chains.firstOrNull { chain ->
            chain.isOpen && !chain.failed && chain.isPending(hour) && chain.members == only &&
                chain.progress.keys.all { it in requested }
        }

        // Until a retry; a failed broader chain doesn't hold it
        fun holds(hour: Long) = chains.any { it.failed && it.members == only && it.isPending(hour) }
        for (index in hours.indices) {
            val hour = hours[index]
            if (missing(only, hour, fresh).isEmpty()) continue
            loading(hour)?.let { return it }
            if (holds(hour)) continue
            var end = hour + HOUR_MS
            var following = index + 1
            while (
                following < hours.size &&
                hours[following] == end &&
                end + HOUR_MS - hour <= HistoryTrackPlanning.MAX_RANGE_MS &&
                missing(only, end, fresh).isNotEmpty() &&
                !holds(end) &&
                loading(end) == null
            ) {
                end += HOUR_MS
                following++
            }
            val progress = (hour until end step HOUR_MS).associateWith { HistoryHourProgress(it) }
            return Chain(HistoryTrackPlanning.wireIds(only), hour, end, refresh = false, progress, narrow = true)
                .also { chains.add(it) }
        }
        return null
    }

    /** Of [hexes], those not covered in [hour], after taking what the store holds. */
    private fun missing(hexes: Collection<AircraftHex>, hour: Long, fresh: MutableSet<AircraftHex>): Set<AircraftHex> {
        val result = LinkedHashSet<AircraftHex>()
        for (hex in hexes) {
            if (covered(hex, hour)) continue
            val stored = if (storeChecked.add(hex to hour)) store.aircraftHour(hex, hour)?.takeIf { usable(it) } else null
            if (stored != null) {
                known.getOrPut(hex) { HashMap() }[hour] = stored
                fresh.add(hex)
            } else {
                result.add(hex)
            }
        }
        return result
    }

    /** A held hour laid out with another gap than the session's is loaded again rather than mixed in. */
    private fun usable(stored: AircraftHourChunk): Boolean {
        val current = maxGapMs
        if (current == null) maxGapMs = stored.maxGapMs
        return current == null || current == stored.maxGapMs
    }

    /** Of [missing], those no chain is loading for [hour], a failed one included. */
    private fun unowned(missing: Set<AircraftHex>, hour: Long): Set<AircraftHex> =
        missing.filterTo(LinkedHashSet()) { hex -> chains.none { it.isPending(hour) && hex in it.members } }

    private fun covered(hex: AircraftHex, hour: Long): Boolean = loaded(hex, hour) || unavailableFor[hex]?.contains(hour) == true

    private fun loaded(hex: AircraftHex, hour: Long): Boolean =
        countsLoaded(hour, known[hex]?.containsKey(hour) == true, unavailable, goneFor[hex], unavailableFor[hex])

    /** Loads a provisional [hour] again from its first page once it is due, replacing it. */
    private fun refresh(hour: Long): Chain? {
        if (hour !in window) return null
        val refreshing = chains.filter { it.refresh && it.isPending(hour) }
        if (refreshing.isNotEmpty()) return refreshing.firstOrNull { it.isOpen && !it.failed }
        val now = serverClock.elapsed()
        val due = chains.filter { chain ->
            chain.progress[hour]?.isProvisional == true && chain.completedAt[hour]?.let { now - it >= ReplaySource.PROVISIONAL_REFRESH_MS } == true
        }
        if (due.isEmpty()) return null
        log(TAG) { "Loading provisional hour $hour again" }
        val created = due.map { old ->
            // The old chain no longer folds this hour, a late page of it changes nothing
            val replaced = old.progress.remove(hour)!!.replaced()
            old.completedAt.remove(hour)
            Chain(old.ids, hour, hour + HOUR_MS, refresh = true, mapOf(hour to replaced), old.narrow)
        }
        chains.addAll(created)
        return created.first()
    }

    /** When the provisional [hour] is due again, null when it isn't provisional or already loading again. */
    private fun refreshDue(hour: Long): Long? {
        if (hour !in window || chains.any { it.refresh && it.isPending(hour) }) return null
        val now = serverClock.elapsed()
        return chains
            .mapNotNull { chain -> chain.completedAt[hour]?.takeIf { chain.progress[hour]?.isProvisional == true } }
            .minOrNull()
            ?.plus(ReplaySource.PROVISIONAL_REFRESH_MS)
            ?.takeIf { it > now }
    }

    private suspend fun send(chain: Chain, bounded: Boolean) {
        val operation = chain.operation ?: return
        val cursor = (operation.page as HistoryTracksOperation.Page.ByAircraft).request.cursor
        val sentFor = chain.progress.mapValues { it.value.generation }
        inFlight = chain
        publish(emptySet())
        val accessBefore = accessNow
        val response = try {
            sending(stillWanted(chain)) { repo.send(operation) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "$operation failed: ${e.asLog()}" }
            noteFailure(e, operation.sentUnder ?: accessBefore) { fail(chain) }
            null
        } finally {
            inFlight = null
        }
        if (response == null) {
            publish(emptySet())
            return
        }
        fold(chain, operation, cursor, sentFor, response, bounded)
    }

    private fun fail(chain: Chain) {
        chain.failed = true
        // Drawn as they were, their reload still to be made, whatever other batches left of the hour
        chain.progress.filterValues { !it.isComplete }.keys
            .filter { hour -> chain.members.all { covered(it, hour) } }
            .forEach { hour -> refreshFailures += chain.members to hour }
    }

    /** Whether a session state, with the request then, still asks for some of [chain]'s pending hours and aircraft. */
    private fun stillWanted(chain: Chain): (MapFrames.State) -> Boolean {
        val hours = chain.progress.filterValues { !it.isComplete }.keys.toSet()
        val range = chain.progress.keys.toSet()
        val members = chain.members
        val refresh = chain.refresh
        return { state ->
            // The priority demand only orders hours the others want for all aircraft
            demands(state, extra.value, priorityHex = null).any { demand ->
                when (demand) {
                    is Demand.Load -> if (demand.narrow) {
                        // As loadNarrow resumes chains
                        members == demand.hexes.toSet() && range.all { it in demand.hours } && demand.hours.any { it in hours }
                    } else {
                        demand.hours.any { it in hours } && demand.hexes.any { it in members }
                    }

                    is Demand.Refresh -> refresh && demand.hour in hours
                }
            }
        }
    }

    private fun fold(
        chain: Chain,
        operation: HistoryTracksOperation,
        cursor: HistoryTracksCursor?,
        sentFor: Map<Long, Long>,
        response: HistoryTracksResponse,
        bounded: Boolean,
    ) {
        val changed = HashSet<AircraftHex>()
        var emptied = emptySet<Chain>()
        val sentInStaleHour = cursor != null && response.maxGapMs != maxGapMs &&
            chain.progress[cursor.hour]?.let { !it.isComplete && it.maxGapMs != null && it.maxGapMs != response.maxGapMs } == true
        if (response.maxGapMs != maxGapMs) {
            maxGapMs = response.maxGapMs
            changed.addAll(known.keys)
            // Hours that came with another gap are loaded again with this one, not laid out anew from their old answer
            known.values.forEach { hours -> hours.values.removeAll { it.maxGapMs != response.maxGapMs } }
            emptied = restartOtherGap(response.maxGapMs, chain, response.next)
        }
        val now = serverClock.elapsed()
        // Only an answer that moved a chain on counts, one that sent its incoming position back does not
        var advanced = false
        for (entry in response.hours) {
            val before = chain.progress[entry.hour] ?: continue
            val generation = sentFor[entry.hour] ?: continue
            val after = before.fold(generation, cursor, response)
            if (after === before) continue
            if (after.reach != before.reach) advanced = true
            if (after.isComplete) refreshFailures.remove(chain.members to entry.hour)
            chain.progress[entry.hour] = after
            val chunks = after.chunks(chain.ids).orEmpty()
            chunks.forEach { chunk ->
                val hours = known.getOrPut(chunk.hex) { HashMap() }
                if (hours[chunk.hour] != chunk) {
                    hours[chunk.hour] = chunk
                    changed.add(chunk.hex)
                }
            }
            if (after.isFinal) {
                chunks.forEach { store.putAircraftHour(it) }
            } else if (after.isProvisional) {
                chain.completedAt[entry.hour] = now
            }
        }
        chain.operation = if (chain in emptied) null else response.next?.let { operation.following(it) }
        if (!chain.isOpen && chain !in emptied) advanced = true
        // The sent cursor's hour starts over in a chain of its own, so this chain's reach there no longer counts.
        // Going on in a later hour is its move.
        val next = response.next
        if (sentInStaleHour && chain !in emptied && next != null && next.hour > cursor.hour) advanced = true
        if (advanced) {
            notePage()
            chain.idlePages = 0
        } else if (++chain.idlePages >= MAX_IDLE_PAGES && bounded && chain.isOpen) {
            log(TAG, WARN) { "${chain.idlePages} answers in a row moved no hour on, ${chain.operation} fails" }
            fail(chain)
        }
        if (!chain.isOpen) {
            val incomplete = chain.progress.filterValues { !it.isComplete }.keys.toList()
            if (incomplete.isNotEmpty()) {
                log(TAG, WARN) { "Pages ended without hours $incomplete, nothing to load there" }
                incomplete.forEach { chain.progress.remove(it) }
                if (chain.narrow) {
                    chain.members.forEach { unavailableFor.getOrPut(it) { HashSet() }.addAll(incomplete) }
                    changed.addAll(chain.members)
                } else {
                    // The request now, not the one this step planned with: it may have changed while the page was out
                    val request = extra.value
                    // The requested aircraft's requested hours are unavailable for it alone, as after a narrow chain,
                    // and for good for the chain's other aircraft, so a retry loads them for the requested one only
                    val hex = request.hex?.takeIf { it in chain.members }
                    val requested = if (hex == null) emptySet() else incomplete.filterTo(HashSet()) { it in request.hours }
                    if (hex != null && requested.isNotEmpty()) {
                        unavailableFor.getOrPut(hex) { HashSet() }.addAll(requested)
                        changed.add(hex)
                        (chain.members - hex).forEach { other ->
                            goneFor.getOrPut(other) { HashSet() }.addAll(requested)
                            changed.add(other)
                        }
                    }
                    val sessionWide = incomplete - requested
                    if (sessionWide.isNotEmpty()) {
                        unavailable.addAll(sessionWide)
                        changed.addAll(known.keys)
                    }
                }
            }
        }
        chains.removeAll { !it.isOpen && !it.failed && it.progress.values.none { progress -> progress.isProvisional } }
        log(TAG, VERBOSE) { "${operation.operationId}: ${response.hours.size} hours, ${changed.size} aircraft changed" }
        publish(changed)
    }

    /**
     * Hours a chain has pages of that came with another gap than [gap] start over from their first page, each in a chain
     * of its own that is failed while the old one is. When the old chain's next page would go on inside such an hour,
     * its other hours still to load start over too, in chains over their consecutive runs. [answering]'s next page goes
     * on from its answer's [next]. Returns the chains left with nothing to load.
     */
    private fun restartOtherGap(gap: Long, answering: Chain, next: HistoryTracksCursor?): Set<Chain> {
        val emptied = HashSet<Chain>()
        for (chain in chains.toList()) {
            val stale = chain.progress.filterValues { !it.isComplete && it.maxGapMs != null && it.maxGapMs != gap }.keys.sorted()
            if (stale.isEmpty()) continue
            log(TAG) { "Hours $stale came with another gap, loading them again" }
            fun restart(from: Long, to: Long) {
                // The old chain no longer folds these hours, a late page of it changes nothing
                val progress = (from until to step HOUR_MS).associateWith { chain.progress.remove(it)!!.replaced() }
                chains += Chain(chain.ids, from, to, chain.refresh, progress, chain.narrow).also { it.failed = chain.failed }
            }
            stale.forEach { hour -> restart(hour, hour + HOUR_MS) }
            // Its answer brought the hours after the sent cursor's hour from their first page, they fold from it
            val continuesIn = if (chain === answering) {
                next?.hour
            } else {
                (chain.operation?.page as? HistoryTracksOperation.Page.ByAircraft)?.request?.cursor?.hour
            }
            if (continuesIn != null && continuesIn in stale) {
                val rest = chain.progress.filterValues { !it.isComplete }.keys.sorted()
                var start: Long? = null
                var end = 0L
                for (hour in rest) {
                    if (start != null && hour == end) {
                        end += HOUR_MS
                        continue
                    }
                    start?.let { restart(it, end) }
                    start = hour
                    end = hour + HOUR_MS
                }
                start?.let { restart(it, end) }
            }
            if (chain.progress.values.all { it.isComplete }) {
                chain.operation = null
                emptied += chain
            }
        }
        return emptied
    }

    /** Lays out [changed] again and publishes the tracks with the session's load, then lands a [MapFrames.showDay]. */
    private fun publish(changed: Set<AircraftHex>) {
        changed.forEach { rebuild(it) }
        val shown = tracks.toMap()
        landingView = LoadedView(
            tracks = shown,
            known = known.mapValues { it.value.keys.toHashSet() },
            unavailable = unavailable.toHashSet(),
            goneFor = goneFor.mapValues { it.value.toHashSet() },
            unavailableFor = unavailableFor.mapValues { it.value.toHashSet() },
        )
        publish(shown, load(), requested = requested())
        runningSession?.let { land(it) }
    }

    /**
     * Where a day change to [date] puts the cursor for [hex], as of the last publish: its first position that day once
     * every hour of the day up to that position's hour has loaded for it, else nothing until the whole day has. A hole,
     * an hour failed for it, keeps it [Landing.Pending].
     */
    internal fun landing(hex: AircraftHex, date: LocalDate): Landing {
        val view = landingView
        val key = hex.uppercase()
        val first = view.tracks[key]?.day(date)?.firstStart
        val upTo = first?.let { ReplayLoad.hourOf(it) }
        val loaded = dayHours(date).all { hour -> (upTo != null && hour > upTo) || view.loaded(key, hour) }
        return when {
            !loaded -> Landing.Pending
            first == null -> Landing.None
            else -> Landing.At(first)
        }
    }

    /**
     * [replay]'s pending [MapFrames.State.landing], in one step with ending it: the cursor to [landing]'s position, or
     * left at the day's start without one. Dropped once another aircraft is highlighted. Nothing when the state changed
     * meanwhile.
     */
    internal fun land(replay: MapFrames.Replay) {
        val state = replay.state.value
        val hex = state.landing ?: return
        val next = if (hex != replay.snapshot.value.highlight) {
            state.copy(landing = null)
        } else {
            when (val found = landing(hex, state.day)) {
                Landing.Pending -> return
                Landing.None -> state.copy(landing = null)
                // Paused, the frame is drawn again only for a new revision
                is Landing.At -> state.copy(cursor = found.time, landing = null, revision = state.revision + 1)
            }
        }
        replay.state.compareAndSet(state, next)
    }

    private fun rebuild(hex: AircraftHex) {
        val hours = known[hex].orEmpty()
        if (hours.values.all { it.isEmpty }) {
            tracks.remove(hex)
            return
        }
        // An hour counts for this aircraft once it is covered, the others need not be
        val loaded = (hours.keys + (unavailable + goneFor[hex].orEmpty() - unavailableFor[hex].orEmpty()))
            .associateWith { HourState.LOADED }
        val track = HistoryTrackAssembly.track(
            from = window.from,
            until = window.until,
            maxGapMs = maxGapMs ?: ReplaySource.DEFAULT_MAX_GAP_MS,
            load = ReplayLoad(window.from, window.until, loaded),
            chunks = hours.values,
            clip = clip,
            // Only the hours viewed load, an older day keeps all its points whatever newer days hold
            maxPoints = null,
        )
        tracks[hex] = HistoryTimeline(track, zone)
    }

    private fun load(): ReplayLoad {
        val states = HashMap<Long, HourState>()
        val refreshFailed = HashSet<Long>()
        for (hour in window.hours) {
            val failed = chains.any { it.failed && it.isPending(hour) }
            states[hour] = when {
                hexes.all { loaded(it, hour) } -> HourState.LOADED.also {
                    if (failed || refreshFailures.any { it.second == hour }) refreshFailed.add(hour)
                }
                failed -> HourState.FAILED
                inFlight?.isPending(hour) == true -> HourState.LOADING
                hour in wanted && chains.any { it.isOpen && !it.failed && it.isPending(hour) } -> HourState.LOADING
                hexes.any { unavailableFor[it]?.contains(hour) == true } -> HourState.FAILED
                else -> HourState.UNKNOWN
            }
        }
        return ReplayLoad(window.from, window.until, states, refreshFailed = refreshFailed)
    }

    /** For the aircraft of the request steps plan with, null without one. */
    private fun requested(): RequestedHours? {
        val request = planned
        val hex = request.hex ?: return null
        fun pending(hour: Long) = chains.filter { hex in it.members && it.isPending(hour) }
        val states = request.hours.associateWith { hour ->
            when {
                unavailableFor[hex]?.contains(hour) == true -> RequestedHours.State.FAILED
                covered(hex, hour) -> RequestedHours.State.LOADED
                // Held until a retry, see loadNarrow
                pending(hour).any { it.failed && it.members.size == 1 } -> RequestedHours.State.FAILED
                pending(hour).any { it.isOpen && !it.failed } -> RequestedHours.State.LOADING
                pending(hour).any { it.failed } -> RequestedHours.State.FAILED
                else -> RequestedHours.State.LOADING
            }
        }
        return RequestedHours(hex, request.revision, states, held = held)
    }

    companion object {
        private val TAG = logTag("Map", "History", "Aircraft")

        private fun utc(time: Long) = Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC).toString()

        /** For one aircraft: [known], or an hour nothing can be loaded at that no failed request of its own holds. */
        private fun countsLoaded(hour: Long, known: Boolean, unavailable: Set<Long>, gone: Set<Long>?, failedFor: Set<Long>?): Boolean =
            ((hour in unavailable || gone?.contains(hour) == true) && failedFor?.contains(hour) != true) || known

        /** Answers in a row that move no hour on before a chain fails, see [advance]. */
        private const val MAX_IDLE_PAGES = 3

        /** Positions a session holds before [evict] drops hours far from the shown day. */
        internal const val MAX_RESIDENT_POINTS = 100_000

        /** How far outside the shown day Stats loads the hours a flight runs into. */
        const val EXTRA_HOURS_BOUND_MS = 24 * HOUR_MS
    }
}

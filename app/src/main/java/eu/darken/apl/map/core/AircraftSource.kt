package eu.darken.apl.map.core

import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.ReplayLoad.Companion.HOUR_MS
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import javax.inject.Inject

/**
 * Replays [hexes] together, [highlight] among them, loaded in pages of up to 100 aircraft and up to 7 days.
 *
 * Order: a buffering playback's hour, while playing the cursor's hour and the next, the highlighted aircraft's
 * whole window, the cursor's hour and the next, a provisional cursor hour due again, then the rest of the shown day.
 * Only that order decides; work for hours no longer wanted is not sent.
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

        /** A page failed or a problem holds loading, see [problem]. */
        data object Failed : Opening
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
    ) {
        val members: Set<AircraftHex> = ids.mapTo(HashSet()) { it.uppercase() }
        val progress = HashMap(progress)

        /** Elapsed time a provisional hour completed at. */
        val completedAt = HashMap<Long, Long>()

        /** The page to send next, null once the chain ended. */
        var operation: HistoryTracksOperation? = repo.newPage(ids, from, until)
        var failed = false

        val isOpen: Boolean get() = operation != null

        fun isPending(hour: Long): Boolean = progress[hour]?.isComplete == false
    }

    private sealed interface Demand {
        data class Load(val hours: List<Long>, val hexes: Collection<AircraftHex>) : Demand

        data class Refresh(val hour: Long) : Demand
    }

    // All under lock
    private val chains = mutableListOf<Chain>()
    private val known = HashMap<AircraftHex, HashMap<Long, AircraftHourChunk>>()

    /** Hours a finished chain never completed, nothing can be loaded there. */
    private val unavailable = HashSet<Long>()

    /**
     * Loaded hours whose reload failed, by the batch that failed, until that batch's reload completes them; a retry
     * alone doesn't, nor does another batch's reload of the same hour.
     */
    private val refreshFailures = HashSet<Pair<Set<AircraftHex>, Long>>()
    private val storeChecked = HashSet<Pair<AircraftHex, Long>>()
    private val tracks = HashMap<AircraftHex, HistoryTimeline>()
    private var wanted: Set<Long> = emptySet()
    private var inFlight: Chain? = null

    /** The server's, from the first answer or held hour; null before either. */
    private var maxGapMs: Long? = null

    /**
     * Loads the highlighted aircraft's whole window and opens at its newest positions. Without a highlight, or when
     * it has none, searches all aircraft day by day, newest first, and opens at the newest positions found. Not
     * needed to publish the session somewhere else, [snapshot] has what is loaded.
     */
    suspend fun opening(): Opening {
        highlight?.let { hex ->
            if (!loadAll(Demand.Load(window.hours, listOf(hex)))) return Opening.Failed
            lock.withLock { tracks[hex]?.latestStart() }?.let { return Opening.At(it) }
        }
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
                advance(listOf(demand), cursorHour = null)
            }
            if (step is Step.Idle) break
        }
        return lock.withLock { demand.hours.all { hour -> demand.hexes.all { covered(it, hour) } } }
    }

    override suspend fun step(state: MapFrames.State): Step =
        advance(demands(state), cursorHour = ReplayLoad.hourOf(state.cursor))

    private fun hoursOf(demands: List<Demand>): Set<Long> = demands.flatMapTo(HashSet()) {
        when (it) {
            is Demand.Load -> it.hours
            is Demand.Refresh -> listOf(it.hour)
        }
    }

    override fun onRetry() {
        chains.forEach { it.failed = false }
        publish(emptySet())
    }

    private fun demands(state: MapFrames.State): List<Demand> {
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val around = listOf(cursorHour, cursorHour + HOUR_MS).filter { it in window }
        val day = dayHours(state.day)
        val rest = day.filter { it > cursorHour + HOUR_MS } + day.filter { it < cursorHour }
        return buildList<Demand> {
            if (state.buffering) add(Demand.Load(listOf(cursorHour).filter { it in window }, hexes))
            if (state.playing) add(Demand.Load(around, hexes))
            highlight?.let { add(Demand.Load(window.hours, listOf(it))) }
            add(Demand.Load(around, hexes))
            add(Demand.Refresh(cursorHour))
            add(Demand.Load(rest, hexes))
        }
    }

    private suspend fun advance(demands: List<Demand>, cursorHour: Long?): Step {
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
        send(chain)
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

    private fun covered(hex: AircraftHex, hour: Long): Boolean = hour in unavailable || known[hex]?.containsKey(hour) == true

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
            Chain(old.ids, hour, hour + HOUR_MS, refresh = true, mapOf(hour to replaced))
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

    private suspend fun send(chain: Chain) {
        val operation = chain.operation ?: return
        val cursor = (operation.page as HistoryTracksOperation.Page.ByAircraft).request.cursor
        val sentFor = chain.progress.mapValues { it.value.generation }
        inFlight = chain
        publish(emptySet())
        val sentUnder = accessNow
        val response = try {
            sending(stillWanted(chain)) { repo.send(operation) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "$operation failed: ${e.asLog()}" }
            chain.failed = true
            // Drawn as they were, their reload still to be made, whatever other batches left of the hour
            chain.progress.filterValues { !it.isComplete }.keys
                .filter { hour -> chain.members.all { covered(it, hour) } }
                .forEach { hour -> refreshFailures += chain.members to hour }
            noteFailure(e, sentUnder)
            null
        } finally {
            inFlight = null
        }
        if (response == null) {
            publish(emptySet())
            return
        }
        fold(chain, operation, cursor, sentFor, response)
    }

    /** Whether a session state still asks for some of [chain]'s pending hours and aircraft. */
    private fun stillWanted(chain: Chain): (MapFrames.State) -> Boolean {
        val hours = chain.progress.filterValues { !it.isComplete }.keys.toSet()
        val members = chain.members
        val refresh = chain.refresh
        return { state ->
            demands(state).any { demand ->
                when (demand) {
                    is Demand.Load -> demand.hours.any { it in hours } && demand.hexes.any { it in members }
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
    ) {
        val changed = HashSet<AircraftHex>()
        var emptied = emptySet<Chain>()
        if (response.maxGapMs != maxGapMs) {
            maxGapMs = response.maxGapMs
            changed.addAll(known.keys)
            // Hours that came with another gap are loaded again with this one, not laid out anew from their old answer
            known.values.forEach { hours -> hours.values.removeAll { it.maxGapMs != response.maxGapMs } }
            emptied = restartOtherGap(response.maxGapMs)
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
        if (advanced) notePage()
        if (!chain.isOpen) {
            val incomplete = chain.progress.filterValues { !it.isComplete }.keys
            if (incomplete.isNotEmpty()) {
                log(TAG, WARN) { "Pages ended without hours $incomplete, nothing to load there" }
                unavailable.addAll(incomplete)
                incomplete.forEach { chain.progress.remove(it) }
                changed.addAll(known.keys)
            }
        }
        chains.removeAll { !it.isOpen && !it.failed && it.progress.values.none { progress -> progress.isProvisional } }
        log(TAG, VERBOSE) { "${operation.operationId}: ${response.hours.size} hours, ${changed.size} aircraft changed" }
        publish(changed)
    }

    /**
     * Hours a chain has pages of that came with another gap than [gap] start over from their first page, each in a chain
     * of its own that is failed while the old one is. When the old chain's next page would go on inside such an hour,
     * its other hours still to load start over too, in chains over their consecutive runs. Returns the chains left with
     * nothing to load.
     */
    private fun restartOtherGap(gap: Long): Set<Chain> {
        val emptied = HashSet<Chain>()
        for (chain in chains.toList()) {
            val stale = chain.progress.filterValues { !it.isComplete && it.maxGapMs != null && it.maxGapMs != gap }.keys.sorted()
            if (stale.isEmpty()) continue
            log(TAG) { "Hours $stale came with another gap, loading them again" }
            fun restart(from: Long, to: Long) {
                // The old chain no longer folds these hours, a late page of it changes nothing
                val progress = (from until to step HOUR_MS).associateWith { chain.progress.remove(it)!!.replaced() }
                chains += Chain(chain.ids, from, to, chain.refresh, progress).also { it.failed = chain.failed }
            }
            stale.forEach { hour -> restart(hour, hour + HOUR_MS) }
            val continuesIn = (chain.operation?.page as? HistoryTracksOperation.Page.ByAircraft)?.request?.cursor?.hour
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

    /** Lays out [changed] again and publishes the tracks with the session's load. */
    private fun publish(changed: Set<AircraftHex>) {
        changed.forEach { rebuild(it) }
        publish(tracks.toMap(), load())
    }

    private fun rebuild(hex: AircraftHex) {
        val hours = known[hex].orEmpty()
        if (hours.values.all { it.isEmpty }) {
            tracks.remove(hex)
            return
        }
        // An hour counts for this aircraft once it is covered, the others need not be
        val loaded = (hours.keys + unavailable).associateWith { HourState.LOADED }
        val track = HistoryTrackAssembly.track(
            from = window.from,
            until = window.until,
            maxGapMs = maxGapMs ?: ReplaySource.DEFAULT_MAX_GAP_MS,
            load = ReplayLoad(window.from, window.until, loaded),
            chunks = hours.values,
            clip = clip,
        )
        tracks[hex] = HistoryTimeline(track, zone)
    }

    private fun load(): ReplayLoad {
        val states = HashMap<Long, HourState>()
        val refreshFailed = HashSet<Long>()
        for (hour in window.hours) {
            val failed = chains.any { it.failed && it.isPending(hour) }
            states[hour] = when {
                hexes.all { covered(it, hour) } -> HourState.LOADED.also {
                    if (failed || refreshFailures.any { it.second == hour }) refreshFailed.add(hour)
                }
                failed -> HourState.FAILED
                inFlight?.isPending(hour) == true -> HourState.LOADING
                hour in wanted && chains.any { it.isOpen && !it.failed && it.isPending(hour) } -> HourState.LOADING
                else -> HourState.UNKNOWN
            }
        }
        return ReplayLoad(window.from, window.until, states, refreshFailed = refreshFailed)
    }

    companion object {
        private val TAG = logTag("Map", "History", "Aircraft")
    }
}

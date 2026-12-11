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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import javax.inject.Inject

/**
 * Replays [hexes] together, [highlight] among them, loaded in pages of up to 100 aircraft and up to 7 days.
 *
 * Order: a buffering playback's hour, while playing the cursor's hour and the next, the highlighted aircraft's
 * whole window, the cursor's hour and the next, a provisional cursor hour due again, the hours outside the shown day
 * asked for with [requestExtraHours], then the rest of the shown day. Only that order decides; work for hours no
 * longer wanted is not sent.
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
                advance(listOf(demand), cursorHour = null, bounded = false)
            }
            if (step is Step.Idle) break
        }
        return lock.withLock { demand.hours.all { hour -> demand.hexes.all { covered(it, hour) } } }
    }

    override suspend fun step(state: MapFrames.State): Step =
        advance(demands(state, planned), cursorHour = ReplayLoad.hourOf(state.cursor), bounded = true)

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

    private fun demands(state: MapFrames.State, request: ExtraRequest): List<Demand> {
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val around = listOf(cursorHour, cursorHour + HOUR_MS).filter { it in window }
        val day = dayHours(state.day)
        val rest = day.filter { it > cursorHour + HOUR_MS } + day.filter { it < cursorHour }
        // The shown day's hours load with the day's batches
        val extraHours = request.hours.filter { it !in day }.sorted()
        return buildList<Demand> {
            if (state.buffering) add(Demand.Load(listOf(cursorHour).filter { it in window }, hexes))
            if (state.playing) add(Demand.Load(around, hexes))
            highlight?.let { add(Demand.Load(window.hours, listOf(it))) }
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
        ((hour in unavailable || goneFor[hex]?.contains(hour) == true) && unavailableFor[hex]?.contains(hour) != true) ||
            known[hex]?.containsKey(hour) == true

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
        val sentUnder = accessNow
        val response = try {
            sending(stillWanted(chain)) { repo.send(operation) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "$operation failed: ${e.asLog()}" }
            fail(chain)
            noteFailure(e, sentUnder)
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
            demands(state, extra.value).any { demand ->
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
                chains += Chain(chain.ids, from, to, chain.refresh, progress, chain.narrow).also { it.failed = chain.failed }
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
        publish(tracks.toMap(), load(), requested = requested())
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

        /** Answers in a row that move no hour on before a chain fails, see [advance]. */
        private const val MAX_IDLE_PAGES = 3
    }
}

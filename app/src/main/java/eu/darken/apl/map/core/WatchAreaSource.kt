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
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.history.WatchServerIdentity
import eu.darken.apl.watch.core.server.WatchListSync
import eu.darken.apl.watch.core.server.WatchListSyncScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import javax.inject.Inject

/**
 * Replays every aircraft a location watch's area had, hour by hour, only hours of the shown day: a buffering playback's
 * hour first, then the cursor's hour and the one before it, while playing the next one, with
 * [MapFrames.Replay.wholeDay] the rest of the day, and a provisional cursor hour once it is due again.
 *
 * Only for [identity]: once [currentIdentity] says the watch is another one, or the session holds another
 * installation, nothing of it is shown or loaded anymore.
 */
class WatchAreaSource internal constructor(
    val identity: WatchServerIdentity,
    zone: ZoneId,
    window: ReplayWindow,
    private val repo: HistoryTracksRepo,
    private val store: HistoryStore,
    private val accessRepo: AccessRepo,
    private val sessionManager: SessionManager,
    serverClock: ServerClock,
    private val watchChanged: () -> Unit,
    /** The watch as the server holds it now, null while it holds none of it. */
    private val currentIdentity: Flow<WatchServerIdentity?> = flowOf(identity),
) : PagedReplaySource(window, zone, serverClock, TAG, accessRepo.state) {

    class Factory @Inject constructor(
        private val repo: HistoryTracksRepo,
        private val store: HistoryStore,
        private val accessRepo: AccessRepo,
        private val sessionManager: SessionManager,
        private val serverClock: ServerClock,
        private val watchListSync: WatchListSync,
        private val syncScheduler: WatchListSyncScheduler,
        private val watchHistoryRepo: WatchHistoryRepo,
    ) {
        fun create(identity: WatchServerIdentity, zone: ZoneId, window: ReplayWindow) = WatchAreaSource(
            identity = identity,
            zone = zone,
            window = window,
            repo = repo,
            store = store,
            accessRepo = accessRepo,
            sessionManager = sessionManager,
            serverClock = serverClock,
            watchChanged = {
                watchListSync.requestReread()
                syncScheduler.requestSync(SYNC_REASON)
            },
            currentIdentity = watchHistoryRepo.serverIdentity(identity.localId),
        )
    }

    private class Hour(val hour: Long) {
        /** What is drawn once the hour completed, also while it loads again. */
        var complete: AreaHourChunk? = null
        var progress = HistoryHourProgress(hour)

        /** The page to send next, null when none is out. */
        var operation: HistoryTracksOperation? = null

        /** Not sent again until a retry. */
        var failed = false

        /** Loading [complete] again failed, until a reload completes it; a retry alone doesn't clear it. */
        var refreshFailed = false

        /** Elapsed time a provisional [complete] arrived at. */
        var completedAt: Long? = null

        /** Of [complete] and the pages so far, by aircraft. */
        fun chunk(hex: AircraftHex): AircraftHourChunk? = complete
            ?.let { area -> area.aircraft.firstOrNull { it.hex == hex } }
            ?: progress.chunks(listOf(hex))?.firstOrNull()?.takeIf { complete == null }

        /** Whether [hex]'s share of the hour is known, also as not there. */
        fun covers(hex: AircraftHex): Boolean = complete != null || progress.covers(hex.lowercase())

        fun listed(): Set<AircraftHex> =
            (complete?.aircraft?.map { it.hex }.orEmpty() + progress.aircraft.keys.map { it.uppercase() }).toSet()

        /**
         * Drops what came with another gap than [gap], to be loaded again from the hour's first page once asked for. The
         * aircraft it listed go into [changed], so what was drawn of them goes too.
         */
        fun dropOtherGap(gap: Long, changed: MutableSet<AircraftHex>) {
            val stale = complete?.let { it.maxGapMs != gap } == true || progress.maxGapMs.let { it != null && it != gap }
            if (!stale) return
            changed.addAll(listed())
            complete = null
            completedAt = null
            progress = progress.replaced()
            operation = null
            failed = false
            refreshFailed = false
        }
    }

    private sealed interface Demand {
        val hour: Long

        data class Load(override val hour: Long) : Demand

        data class Refresh(override val hour: Long) : Demand
    }

    // All under lock
    private val hours = HashMap<Long, Hour>()
    private val tracks = HashMap<AircraftHex, HistoryTimeline>()
    private var wanted: Set<Long> = emptySet()
    private var inFlight: Hour? = null
    private var generation = 0L
    private var watchGone = false

    /** The server's, from the first answer or held hour; null before either. */
    private var maxGapMs: Long? = null

    /** Confirmed by [currentIdentity] in this collection, nothing is shown or loaded before. */
    @Volatile
    private var identityCurrent = false

    /** Whether the session held the watch's installation at some point; only then is another one a change. */
    @Volatile
    private var sawInstallation = false

    override val revalidatesBeforeDrawing: Boolean get() = true

    override suspend fun run(frames: MapFrames, replay: MapFrames.Replay): Unit = coroutineScope {
        // The watch can have changed while nothing collected, also what an earlier collection drew waits for the answer
        identityCurrent = false
        hide(frames, replay)
        val confirmed = CompletableDeferred<Unit>()
        val identityWatch = launch {
            currentIdentity.map { it == identity }.firstOrNull { matches ->
                identityCurrent = matches
                if (matches) confirmed.complete(Unit)
                !matches
            } ?: return@launch
            drop()
            // Emptied first, nothing of the old watch comes back
            confirmed.complete(Unit)
        }
        val installationWatch = launch {
            sessionManager.state.firstOrNull { session ->
                if (session is SessionState.Active && session.installationId == identity.installationId) {
                    sawInstallation = true
                }
                isOtherInstallation(session)
            } ?: return@launch
            drop()
        }
        try {
            confirmed.await()
            runPages(frames, replay)
        } finally {
            identityWatch.cancel()
            installationWatch.cancel()
        }
    }

    private suspend fun runPages(frames: MapFrames, replay: MapFrames.Replay) = super.run(frames, replay)

    /** Another installation, or none anymore, after the watch's had been there. */
    private fun isOtherInstallation(session: SessionState): Boolean = sawInstallation && when (session) {
        is SessionState.Active -> session.installationId != identity.installationId
        SessionState.NoSession, SessionState.Revoked -> true
        else -> false
    }

    /** Read without [lock] too, see [sending]. */
    private fun isCurrent(): Boolean = identityCurrent && !isOtherInstallation(sessionManager.state.value)

    /** The watch or installation changed: a page out is dropped rather than waited for, then the session is emptied. */
    private suspend fun drop() {
        recheckPending()
        lock.withLock { invalidate() }
    }

    /** Under [lock]: the watch is no longer the session's, nothing of it is shown or loaded anymore. */
    private fun invalidate() {
        if (watchGone) return
        log(TAG, WARN) { "The watch or installation changed, the session's hours are dropped" }
        watchGone = true
        generation++
        hours.clear()
        tracks.clear()
        inFlight = null
        stop(ReplaySource.Problem.WATCH_CHANGED)
        publish(emptySet())
    }

    override suspend fun step(state: MapFrames.State): Step {
        if (watchGone || !isCurrent()) {
            invalidate()
            stop(ReplaySource.Problem.WATCH_CHANGED)
            return Step.Idle()
        }
        if (accessRepo.state.value?.offersHistoryAreaTracks != true) {
            log(TAG, WARN) { "Area tracks are not offered, loading stops" }
            stop(ReplaySource.Problem.TIER_RESTRICTED)
            publish(emptySet())
            return Step.Idle()
        }
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val demands = demands(state, steppingSession?.wholeDay?.value == true)
        wanted = demands.mapTo(HashSet()) { it.hour }
        val fresh = HashSet<AircraftHex>()
        val hour = next(demands, fresh)
        if (hour == null) {
            publish(fresh)
            return Step.Idle(refreshDue(cursorHour))
        }
        if (fresh.isNotEmpty()) publish(fresh)
        send(hour)
        return Step.Sent
    }

    /** Reads only [window] and [zone], so it also runs without the lock. In order, each once. */
    private fun demands(state: MapFrames.State, wholeDay: Boolean): List<Demand> {
        val cursorHour = ReplayLoad.hourOf(state.cursor)
        val day = dayHours(state.day)
        return buildList<Demand> {
            if (state.buffering) add(Demand.Load(cursorHour))
            add(Demand.Load(cursorHour))
            // The other aircraft's recent tail reaches back before the cursor's hour
            add(Demand.Load(cursorHour - HOUR_MS))
            if (state.playing) add(Demand.Load(cursorHour + HOUR_MS))
            if (wholeDay) {
                day.filter { it > cursorHour }.forEach { add(Demand.Load(it)) }
                day.filter { it < cursorHour }.asReversed().forEach { add(Demand.Load(it)) }
            }
            add(Demand.Refresh(cursorHour))
        }.filter { it.hour in day }.distinct()
    }

    override fun onRetry() {
        hours.values.forEach { it.failed = false }
        publish(emptySet())
    }

    override fun onWatchChanged() = watchChanged()

    private fun next(demands: List<Demand>, fresh: MutableSet<AircraftHex>): Hour? {
        val now = serverClock.elapsed()
        for (demand in demands) {
            val hour = hours.getOrPut(demand.hour) { Hour(demand.hour) }
            if (hour.failed) continue
            when (demand) {
                is Demand.Load -> {
                    if (hour.complete != null) continue
                    if (hour.operation == null) {
                        val area = if (hour.progress.reach == HistoryHourProgress.Reach.None) stored(hour.hour) else null
                        if (area != null) {
                            hour.complete = area
                            fresh.addAll(area.aircraft.map { it.hex })
                            if (area.coverage != HistoryHourStatus.COVERAGE_FULL) fresh.addAll(tracks.keys)
                            continue
                        }
                        // Pages that ended without completing the hour start over from its first
                        if (hour.progress.reach != HistoryHourProgress.Reach.None) hour.progress = hour.progress.replaced()
                        hour.operation = repo.newAreaPage(identity, hour.hour)
                    }
                    return hour
                }

                is Demand.Refresh -> {
                    val complete = hour.complete ?: continue
                    if (hour.operation != null) return hour
                    if (complete.isFinal) continue
                    val at = hour.completedAt ?: continue
                    if (now - at < ReplaySource.PROVISIONAL_REFRESH_MS) continue
                    log(TAG) { "Loading provisional hour ${hour.hour} again" }
                    hour.progress = hour.progress.replaced()
                    hour.operation = repo.newAreaPage(identity, hour.hour)
                    return hour
                }
            }
        }
        return null
    }

    /** Only for the installation and revision the watch belongs to, the store keeps hours of others too. */
    private fun stored(hour: Long): AreaHourChunk? {
        if (!identityCurrent) return null
        val session = sessionManager.state.value
        if (session !is SessionState.Active || session.installationId != identity.installationId) return null
        val area = store.areaHour(identity, hour) ?: return null
        // Laid out with another gap than the session's, it is loaded again rather than mixed in
        val current = maxGapMs
        if (current != null && current != area.maxGapMs) return null
        if (current == null) maxGapMs = area.maxGapMs
        return area
    }

    private fun refreshDue(cursorHour: Long): Long? {
        val hour = hours[cursorHour] ?: return null
        val complete = hour.complete ?: return null
        if (complete.isFinal || hour.operation != null || hour.failed) return null
        return hour.completedAt?.plus(ReplaySource.PROVISIONAL_REFRESH_MS)?.takeIf { it > serverClock.elapsed() }
    }

    private suspend fun send(hour: Hour) {
        val operation = hour.operation ?: return
        val session = steppingSession
        val after = (operation.page as HistoryTracksOperation.Page.Area).request.after
        val sentFor = hour.progress.generation
        val sentIn = generation
        inFlight = hour
        publish(emptySet())
        val accessBefore = accessNow
        val response = try {
            sending({ state -> isCurrent() && demands(state, session?.wholeDay?.value == true).any { it.hour == hour.hour } }) {
                repo.send(operation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "$operation failed: ${e.asLog()}" }
            noteFailure(e, operation.sentUnder ?: accessBefore) {
                hour.failed = true
                if (hour.complete != null) hour.refreshFailed = true
            }
            null
        } finally {
            if (inFlight === hour) inFlight = null
        }
        if (response == null) {
            publish(emptySet())
            return
        }
        if (sentIn != generation || watchGone) return
        if (!isCurrent()) {
            invalidate()
            return
        }

        val changed = HashSet<AircraftHex>()
        if (response.maxGapMs != maxGapMs) {
            val gap = response.maxGapMs
            maxGapMs = gap
            changed.addAll(tracks.keys)
            // Hours that came with another gap are loaded again with this one, not laid out anew from their old answer
            hours.values.forEach { other -> if (other !== hour) other.dropOtherGap(gap, changed) }
            hour.complete?.takeIf { it.maxGapMs != gap }?.let { old ->
                changed.addAll(old.aircraft.map { it.hex })
                hour.complete = null
                hour.completedAt = null
                hour.refreshFailed = false
            }
            if (hour.progress.maxGapMs.let { it != null && it != gap }) {
                // This page goes on from pages of the other gap: the hour starts over from its first
                log(TAG) { "Hour ${hour.hour} came with another gap, loading it again" }
                changed.addAll(hour.listed())
                hour.progress = hour.progress.replaced()
                hour.operation = repo.newAreaPage(identity, hour.hour)
                publish(changed)
                return
            }
        }
        val before = hour.listed()
        val previous = hour.complete
        val refreshing = previous != null
        val reached = hour.progress.reach
        hour.progress = hour.progress.fold(sentFor, after?.let { HistoryTracksCursor(hour.hour, it) }, response)
        val next = response.next?.takeIf { it.hour == hour.hour }
        hour.operation = next?.let { operation.following(it) }
        val area = hour.progress.areaHour()
        // Only an answer that moved the hour on counts, one that sent its incoming position back does not, and a last
        // page only when it completed the hour
        if (area != null || (hour.operation != null && hour.progress.reach != reached)) notePage()
        when {
            area != null -> {
                hour.complete = area
                hour.operation = null
                hour.failed = false
                hour.refreshFailed = false
                if (area.isFinal) {
                    hour.completedAt = null
                    store.putAreaHour(identity, area)
                } else {
                    hour.completedAt = serverClock.elapsed()
                }
                changed.addAll(before + hour.listed())
                // Aircraft the hour doesn't list learn what the area said of it, e.g. that it was not recorded
                if (area.coverage != HistoryHourStatus.COVERAGE_FULL || (previous != null && previous.coverage != area.coverage)) {
                    changed.addAll(tracks.keys)
                }
            }

            hour.operation == null -> {
                log(TAG, WARN) { "Pages of ${hour.hour} ended before the hour completed" }
                hour.failed = true
                if (refreshing) hour.refreshFailed = true
            }

            // Shown as it was until the new pages complete
            refreshing -> Unit
            else -> changed.addAll(hour.listed() - before)
        }
        log(TAG, VERBOSE) { "${operation.operationId}: hour ${hour.hour}, ${changed.size} aircraft changed" }
        publish(changed)
    }

    private fun publish(changed: Set<AircraftHex>) {
        changed.forEach { rebuild(it) }
        // Also for hours no aircraft was in, e.g. one that was not recorded
        val statuses = hours.values.mapNotNull { it.complete?.status }.sortedBy { it.hour }
        publish(tracks.toMap(), load(), statuses)
    }

    private fun rebuild(hex: AircraftHex) {
        val covering = hours.values.filter { it.covers(hex) }
        val chunks = covering.mapNotNull { it.chunk(hex) }
        if (chunks.all { it.isEmpty }) {
            tracks.remove(hex)
            return
        }
        val track = HistoryTrackAssembly.track(
            from = window.from,
            until = window.until,
            maxGapMs = maxGapMs ?: ReplaySource.DEFAULT_MAX_GAP_MS,
            load = ReplayLoad(window.from, window.until, covering.associate { it.hour to HourState.LOADED }),
            chunks = chunks,
            clip = HistoryTrackAssembly.Clip.AREA,
        )
        // Also the hours it wasn't in: what the area said of them counts for it too
        val statuses = hours.values.mapNotNull { it.complete?.status ?: it.chunk(hex)?.status }.sortedBy { it.hour }
        tracks[hex] = HistoryTimeline(track.copy(hours = statuses), zone)
    }

    private fun load(): ReplayLoad {
        val states = HashMap<Long, HourState>()
        val refreshFailed = HashSet<Long>()
        for (start in window.hours) {
            val hour = hours[start] ?: continue
            states[start] = when {
                hour.complete != null -> HourState.LOADED
                hour.failed -> HourState.FAILED
                hour === inFlight -> HourState.LOADING
                hour.operation != null && start in wanted -> HourState.LOADING
                else -> HourState.UNKNOWN
            }
            if (hour.complete != null && (hour.failed || hour.refreshFailed)) refreshFailed.add(start)
        }
        return ReplayLoad(window.from, window.until, states, refreshFailed = refreshFailed)
    }

    companion object {
        private const val SYNC_REASON = "area-replay-watch-changed"
        private val TAG = logTag("Map", "History", "Area")
    }
}

package eu.darken.apl.watch.core.server

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.main.core.BackgroundSync
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.SelectionEntry
import eu.darken.apl.server.api.SelectionRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.WatchEvent
import eu.darken.apl.server.api.WatchEventsResponse
import eu.darken.apl.server.api.WatchListBreadth
import eu.darken.apl.server.api.WatchListLimits
import eu.darken.apl.server.api.WatchListResponse
import eu.darken.apl.server.api.WatchListWatch
import eu.darken.apl.server.api.WatchMutationResponse
import eu.darken.apl.server.api.WatchRollup
import eu.darken.apl.server.api.WatchRollupsResponse
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.server.api.WatchUpsertRequest
import eu.darken.apl.server.api.retryAfter
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.alerts.WatchAlertAircraft
import eu.darken.apl.watch.core.alerts.WatchAlertPhotoBudget
import eu.darken.apl.watch.core.alerts.toAlertAircraft
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.EVENT_MATCHED
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.KIND_INDIVIDUAL
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity.Companion.KIND_SUMMARY
import eu.darken.apl.watch.core.db.server.WatchServerEventEntity
import eu.darken.apl.watch.core.db.server.WatchServerRollupEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.BACKFILL_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_FILTERS_UNAVAILABLE
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_NOT_COMPARABLE
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_REFUSED
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_REJECTED_INVALID
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_REJECTED_STORAGE
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_SYNCED
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity.Companion.PHASE_HYDRATE
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity.Companion.PHASE_LIVE
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity.Companion.PHASE_UPLOAD
import eu.darken.apl.watch.core.db.server.WatchServerTombstoneEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchAlertSettings.AircraftEvent
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Brings the server's watch list in line with the local watches. The local watches are what the user
 * wants; what the server answered goes into the server tables only and is never written back into
 * them.
 *
 * Everything a run does is derived from the stored rows, so a run cut short anywhere is picked up by
 * the next one: a repeated create or edit with the same definition is answered as a no-op.
 */
@Singleton
class WatchListSync @Inject constructor(
    private val sessionManager: SessionManager,
    private val endpoint: ServerEndpoint,
    private val accessRepo: AccessRepo,
    private val watchDb: WatchDatabase,
    private val serverClock: ServerClock,
    private val alerts: WatchServerAlerts,
    private val backgroundSync: BackgroundSync,
    private val backfillFollowUp: WatchBackfillFollowUp,
    private val clock: MonotonicClock,
) {

    sealed interface Result {
        /** The server offers no watch list to the installation the session belongs to. */
        data object Inactive : Result

        /**
         * [moreWork] means another run should follow right away, [resumeAt] that uploads or a
         * requested re-read are held back until then. [pendingBackfills] still wait for the server to
         * fill their history and last seen, [backfillNotBefore] holds back the reads for them.
         * [rollupsOwed] means the run could not read every rollup while a backfill follow-up was open.
         */
        data class Done(
            val moreWork: Boolean,
            val resumeAt: Instant? = null,
            val pendingBackfills: Set<PendingBackfill> = emptySet(),
            val backfillNotBefore: Instant? = null,
            val rollupsOwed: Boolean = false,
        ) : Result

        /** The session changed to another installation during the run, the server state was dropped. */
        data object Aborted : Result
    }

    /** One held watch revision whose server-side backfill is still pending. */
    @Serializable
    data class PendingBackfill(
        @SerialName("watchId") val watchId: WatchId,
        @SerialName("serverWatchId") val serverWatchId: String,
        @SerialName("revision") val revision: Long,
    )

    private class IdentityChangedException(val scope: String, val actual: String) :
        Exception("Run for $scope, the session is now $actual")

    private val runLock = Mutex()

    private val rereadRequested = AtomicBoolean(false)

    /**
     * The next run reads the list again before its other phases, e.g. after a read about one watch
     * found it deleted or edited on the server. The caller schedules that run.
     */
    fun requestReread() {
        log(TAG) { "requestReread()" }
        rereadRequested.set(true)
    }

    /**
     * A [periodic] run also refreshes the last sightings from the list. [deadlineElapsed] is the
     * [MonotonicClock] reading by which the caller ends the run, if it does. [onResult] gets the result
     * before the next run can start, so scheduling from an older result cannot follow a newer one.
     */
    suspend fun run(
        reason: String,
        periodic: Boolean = false,
        deadlineElapsed: Long? = null,
        onResult: suspend (Result) -> Unit = {},
    ): Result = runLock.withLock {
        log(TAG) { "run($reason, periodic=$periodic, deadlineElapsed=$deadlineElapsed)" }
        val result = try {
            execute(periodic, WatchAlertPhotoBudget(clock, deadlineElapsed))
        } catch (e: IdentityChangedException) {
            log(TAG, WARN) { "run($reason): ${e.message}, dropping the server state" }
            watchDb.wipeServerState()
            Result.Aborted
        }
        log(TAG) { "run($reason): $result" }
        onResult(result)
        result
    }

    private suspend fun execute(periodic: Boolean, photos: WatchAlertPhotoBudget): Result {
        accessRepo.awaitLoaded()
        if (accessRepo.state.value?.offersWatchList != true) return Result.Inactive

        val installationId = sessionManager.authedAs { installationId, _ -> installationId }
        val access = accessRepo.state.value
        if (access == null || !access.offersWatchList || access.installationId != installationId) {
            log(TAG) { "execute(): access is not for $installationId or has no watch list" }
            return Result.Inactive
        }

        val run = Run(installationId, access, periodic, photos)
        run.enterScope()
        run.requestedReread()
        run.flushNotificationOutbox()
        run.uploads()
        run.pollEvents()
        run.flushNotificationOutbox()
        run.syncRollups()
        return run.result()
    }

    /** How a watch goes to the server: a filter the legacy fields express exactly goes as them. */
    private sealed interface Shape {
        data class Legacy(val definition: WatchDefinition) : Shape
        data class Filter(val filter: WatchFilter) : Shape
    }

    private class Upload(
        val body: WatchUpsertRequest,
        val isCreate: Boolean,
        val definitionRevision: Long,
    )

    /**
     * The encoded alert settings a selection sent for a watch at its settings [generation], built from the list
     * read at [listCursor].
     */
    private class SentSettings(val generation: Long, val value: String, val listCursor: Long)

    private class Selection(val request: SelectionRequest, val sent: Map<WatchId, SentSettings>)

    private enum class ListMode {
        /** Takes the presence unless the stored one is newer for the same revision. */
        HYDRATE,

        /** Definitions and statuses; the observed state only of a watch whose revision changed. */
        REREAD,

        /**
         * Like [REREAD], plus the last sighting, and the presence where the list holds no event past
         * the stored cursor: taking one of those would skip its alert.
         */
        REFRESH,

        /** Everything including the event cursor, for a cursor the server no longer serves. */
        REPLACE,
    }

    /**
     * One events poll run, from the last poll that read up to the newest event until the next one does.
     * A run cut short or stopped by the page cap is resumed by the next sync run under the same [id].
     */
    private class PollRun(
        val id: String,
        val startedAt: Instant,
        val lastPollAt: Instant?,
        val expectedGap: Duration,
    )

    /** One run for the installation [scope]; every request is made as it, every write is for it. */
    private inner class Run(
        private val scope: String,
        private val access: AccessState,
        private val periodic: Boolean,
        /** Spent by the alerts of both outbox flushes. */
        private val photos: WatchAlertPhotoBudget,
    ) {
        private var mutationsLeft = MAX_MUTATIONS_PER_RUN
        private var created = 0
        private var edited = 0
        private var exhausted = false
        private var moreWork = false
        private var resumeAt: Instant? = null
        private var listLimits: WatchListLimits? = null
        private var eventsListRead: WatchListResponse? = null
        private var listApplied = false
        private var rereadRetryAt: Instant? = null
        private var rollupsComplete = false

        // Set by the first refusal of this run: the start-of-run policy still lists the operation
        private var filtersRefused = false
        private var settingsRefused = false

        private val maxStored: Int?
            get() = access.limits.maxStoredWatches ?: listLimits?.maxStoredWatches

        private fun now(): Instant = serverClock.now()

        private fun resumeBy(at: Instant) {
            resumeAt = resumeAt?.let { minOf(it, at) } ?: at
        }

        private suspend fun <T> request(block: suspend (token: String) -> T): T =
            sessionManager.authedAs { installationId, token ->
                if (installationId != scope) throw IdentityChangedException(scope, installationId)
                block(token)
            }

        /** Counts a PUT or DELETE against the run's cap; false once it is used up. */
        private fun spend(): Boolean {
            if (mutationsLeft <= 0) {
                exhausted = true
                moreWork = true
                return false
            }
            mutationsLeft--
            return true
        }

        suspend fun enterScope() {
            if (watchDb.server.hasOtherInstallation(scope)) {
                log(TAG, WARN) { "enterScope(): server state of another installation, starting over as $scope" }
                watchDb.wipeServerState()
            }
            watchDb.serverTransaction {
                if (server.getSync(scope) == null) server.upsertSync(freshSync())
            }
        }

        /** A request stays pending until a run read the list for it; a throttled read leaves it to a later run. */
        suspend fun requestedReread() {
            if (!rereadRequested.getAndSet(false)) return
            try {
                reread()
            } catch (e: Throwable) {
                rereadRequested.set(true)
                if (e !is ServerApiException) throw e
                val wait = e.readDeferral() ?: throw e
                val retryAt = now().plus(wait)
                rereadRetryAt = retryAt
                resumeBy(retryAt)
                log(TAG, WARN) { "requestedReread(): ${e.code}, left to a later run" }
            }
        }

        private fun freshSync() = WatchServerSyncEntity(installationId = scope, phase = PHASE_HYDRATE, updatedAt = now())

        private suspend fun WatchDatabase.ServerWriter.writeSync(change: (WatchServerSyncEntity) -> WatchServerSyncEntity) {
            val current = server.getSync(scope) ?: freshSync()
            server.upsertSync(change(current).copy(updatedAt = now()))
        }

        private suspend fun updateSync(change: (WatchServerSyncEntity) -> WatchServerSyncEntity) =
            watchDb.serverTransaction { writeSync(change) }

        private suspend fun setPhase(phase: String) = updateSync { it.copy(phase = phase) }

        /** Posts every due alert; a row is removed only after its post, a crash in between posts it again. */
        suspend fun flushNotificationOutbox() {
            // A poll run's summaries still grow until the run caught up, posting them now would split them
            val unfinished = watchDb.server.getSync(scope)?.pollRunId
            for (id in watchDb.server.getOutbox().map { it.id }) {
                if (unfinished != null && WatchNotificationOutboxEntity.isSummaryOf(id, unfinished)) {
                    log(TAG) { "flushNotificationOutbox(): $id waits for its poll run to catch up" }
                    continue
                }
                // An edit made while the rows before it posted may have deleted it or changed its watch
                val (row, watches) = watchDb.serverTransaction { server.getOutboxById(id) to watches() }
                if (row == null) {
                    log(TAG) { "flushNotificationOutbox(): $id is gone" }
                    continue
                }
                try {
                    post(row, watches.associateBy { it.id })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log(TAG, WARN) { "flushNotificationOutbox(): ${row.id} failed, keeping it: ${e.asLog()}" }
                    continue
                }
                watchDb.server.deleteOutbox(row.id)
            }
        }

        private suspend fun post(row: WatchNotificationOutboxEntity, watches: Map<WatchId, Watch>) {
            when (row.kind) {
                KIND_INDIVIDUAL -> {
                    val watch = row.watchId?.let { watches[it] }
                    if (watch == null || !watch.isNotificationEnabled || watch.decodedFilter == null) {
                        log(TAG) { "post(): dropping ${row.id}, the watch is gone, quiet or unreadable" }
                        return
                    }
                    if (row.eventKind != EVENT_MATCHED) {
                        postAircraftAlert(row, watch)
                        return
                    }
                    val aircraftIds = row.aircraftIds.splitCsv()
                    alerts.postAlert(
                        watch,
                        aircraftIds,
                        row.totalMatching ?: aircraftIds.size,
                        row.observedAt,
                        row.callsign,
                        row.aircraft?.let { WatchAlertAircraft.decodeOrNull(it) },
                        photos,
                    )
                }

                KIND_SUMMARY -> {
                    if (row.watchId != null) {
                        val watch = watches[row.watchId]
                        if (watch == null || !watch.isNotificationEnabled || watch.decodedFilter == null) {
                            log(TAG) { "post(): dropping ${row.id}, the watch is gone, quiet or unreadable" }
                            return
                        }
                        alerts.postWatchSummary(watch, count = row.summaryCount, capReached = row.capReached)
                        return
                    }
                    val notifying = row.summaryWatchIds.splitCsv().count { id ->
                        watches[id]?.let { it.isNotificationEnabled && it.decodedFilter != null } == true
                    }
                    if (notifying == 0) {
                        log(TAG) { "post(): dropping ${row.id}, none of its watches alerts anymore" }
                        return
                    }
                    alerts.postSummary(sightings = row.summaryCount, watches = notifying)
                }

                else -> log(TAG, WARN) { "post(): dropping ${row.id} of unknown kind ${row.kind}" }
            }
        }

        /** Queued for the settings the watch had then; it goes once they no longer ask for this event. */
        private suspend fun postAircraftAlert(row: WatchNotificationOutboxEntity, watch: Watch) {
            val event = aircraftEventOf(row.eventKind, row.reason)
            val aircraftId = row.aircraftIds.splitCsv().singleOrNull()
            val eventSeq = row.eventSeq
            if (event == null || aircraftId == null || eventSeq == null) {
                log(TAG, WARN) { "post(): dropping ${row.id}, its aircraft event is unreadable" }
                return
            }
            if (event !in watch.subscribedEvents()) {
                log(TAG) { "post(): dropping ${row.id}, the watch no longer alerts on $event" }
                return
            }
            alerts.postAircraftAlert(
                watch,
                eventSeq = eventSeq,
                event = event,
                aircraftId = aircraftId,
                callsign = row.callsign,
                observedAt = row.observedAt,
                aircraft = row.aircraft?.let { WatchAlertAircraft.decodeOrNull(it) },
                photos = photos,
            )
        }

        suspend fun uploads() {
            val sync = watchDb.server.getSync(scope) ?: freshSync()
            val notBefore = sync.uploadsNotBefore
            if (notBefore != null && notBefore.isAfter(now())) {
                log(TAG) { "uploads(): held back until $notBefore" }
                resumeBy(notBefore)
                return
            }
            try {
                if (sync.phase == PHASE_HYDRATE) {
                    hydrate()
                    setPhase(PHASE_UPLOAD)
                }
                if (!deleteTombstones()) return
                if (!putWatches()) return
                if (sync.phase != PHASE_LIVE && watchDb.server.getTombstones(scope).isEmpty()) setPhase(PHASE_LIVE)
                sendAlertSettings()
            } catch (e: ServerApiException) {
                val wait = e.uploadDeferral() ?: throw e
                val until = now().plus(wait)
                log(TAG, WARN) { "uploads(): ${e.code}, holding uploads back until $until" }
                updateSync { it.copy(uploadsNotBefore = until) }
                resumeBy(until)
            } finally {
                if (created + edited > 0) log(TAG, INFO) { "uploads(): $created created, $edited edited" }
            }
        }

        /** Also renews the server's monitoring lease, so it runs while uploads are held back too. */
        suspend fun pollEvents() {
            val sync = watchDb.server.getSync(scope) ?: return
            if (sync.eventCursor == null) {
                log(TAG) { "pollEvents(): the list was not read yet, no cursor to poll from" }
                return
            }
            val notBefore = sync.eventsNotBefore
            if (notBefore != null && notBefore.isAfter(now())) {
                log(TAG) { "pollEvents(): held back until $notBefore" }
                return
            }
            val interval = backgroundSync.level.first().interval
            val resumed = sync.pollRunId
            if (resumed != null) {
                log(TAG) { "pollEvents(): resuming poll run $resumed, ${sync.pollRunIndividual} alerts used" }
            }
            val poll = PollRun(
                id = resumed ?: UUID.randomUUID().toString(),
                startedAt = now(),
                lastPollAt = sync.lastPollAt,
                expectedGap = WatchAlertCatchUp.expectedGap(interval),
            )
            try {
                if (pageEvents(poll)) refreshQuietState()
            } catch (e: ServerApiException) {
                val wait = e.readDeferral() ?: throw e
                val until = now().plus(wait)
                log(TAG, WARN) { "pollEvents(): ${e.code}, holding polls back until $until" }
                updateSync { it.copy(eventsNotBefore = until) }
            }
        }

        /** True when the run read up to the newest event. */
        private suspend fun pageEvents(poll: PollRun): Boolean {
            var pages = 0
            while (true) {
                if (pages >= MAX_EVENT_PAGES_PER_RUN) {
                    log(TAG) { "pageEvents(): stopping after $pages pages" }
                    moreWork = true
                    return false
                }
                pages++
                val cursor = watchDb.server.getSync(scope)?.eventCursor ?: return false
                val page = try {
                    request { endpoint.watchEvents(it, after = cursor, limit = EVENT_PAGE_LIMIT) }
                } catch (e: ServerApiException) {
                    if (e.code != ServerCodes.CURSOR_EXPIRED) throw e
                    log(TAG, WARN) { "pageEvents(): cursor $cursor expired, taking the state from the list" }
                    readList(ListMode.REPLACE)
                    continue
                }
                if (applyPage(page, poll)) readList(ListMode.REREAD)
                if (!page.hasMore) return true
            }
        }

        private suspend fun readList(mode: ListMode) {
            log(TAG) { "readList($mode)" }
            val list = request { endpoint.watchList(it) }
            applyList(list, mode)
            eventsListRead = list
        }

        /**
         * Reuses a list read by this events phase. A periodic run reads one otherwise, as does a run
         * while held watches wait for their backfill, unless the server throttled this run's reads.
         */
        private suspend fun refreshQuietState() {
            val reason = when {
                eventsListRead != null -> "list of this events phase"
                periodic -> "periodic"
                rereadRetryAt == null && pendingBackfills().isNotEmpty() && backfillFollowUp.isOpen(now()) ->
                    "pending backfill"

                else -> return
            }
            val list = eventsListRead ?: request { endpoint.watchList(it) }
            log(TAG) { "refreshQuietState(): $reason" }
            applyList(list, ListMode.REFRESH)
        }

        /**
         * Stores the page, applies its events of the current revision of each watch and queues their
         * alerts, all together with the cursor. Returns whether the page names another list revision.
         */
        private suspend fun applyPage(page: WatchEventsResponse, poll: PollRun): Boolean = watchDb.serverTransaction {
            val now = now()
            // Not the run's access: it may have been refreshed since, e.g. after a refused selection
            val current = accessRepo.state.value
            val offersAircraftEvents = current != null && current.installationId == scope &&
                    current.offersWatchAircraftEvents
            val sync = server.getSync(scope) ?: freshSync()
            val inserted = if (page.events.isEmpty()) {
                emptyList<Long>()
            } else {
                server.insertEvents(page.events.map { it.toEntity(now) })
            }
            val fresh = page.events.filterIndexed { index, _ -> inserted[index] != -1L }.sortedBy { it.seq }

            val watches = watches().associateBy { it.id }
            val mapped = server.getAllStates().filter { it.serverWatchId != null }.associateBy { it.serverWatchId }
            val changed = mutableMapOf<WatchId, WatchServerStateEntity>()
            val alerting = mutableMapOf<Long, Pair<WatchEvent, WatchId>>()
            val aircraftAlerting = mutableMapOf<Long, Pair<WatchEvent, WatchId>>()
            var reportedPerAircraft = 0
            fresh.forEach { event ->
                if (event.kind == EVENT_AIRCRAFT_MATCHED || event.kind == EVENT_AIRCRAFT_UNMATCHED) {
                    val known = event.watchId?.let { mapped[it] } ?: return@forEach
                    val state = changed[known.watchId] ?: known
                    val watch = watches[state.watchId] ?: return@forEach
                    if (isAircraftAlertDue(event, watch, state)) aircraftAlerting[event.seq] = event to watch.id
                    return@forEach
                }
                val presence = when (event.kind) {
                    EVENT_MATCHED -> PRESENCE_PRESENT
                    EVENT_CLEARED -> PRESENCE_ABSENT
                    else -> return@forEach
                }
                val known = event.watchId?.let { mapped[it] } ?: return@forEach
                val state = changed[known.watchId] ?: known
                if (event.revision?.toLong() != state.serverRevision || event.seq <= state.eventSeq) return@forEach
                val watch = watches[state.watchId] ?: return@forEach
                // Events of a definition the server does not have yet, or one this build can't read, tell nothing
                if (!isDefinitionCurrent(watch, state)) return@forEach

                var applied = state.copy(presence = presence, eventSeq = event.seq, updatedAt = now)
                if (event.kind == EVENT_MATCHED) {
                    applied = applied.copy(
                        lastMatchSeq = event.seq,
                        lastMatchAt = Instant.ofEpochMilli(event.observedAt),
                        lastMatchAircraftIds = event.aircraftIds?.joinToString(","),
                        lastMatchTotal = event.totalMatching,
                    )
                    if (watch.isNotificationEnabled) {
                        if (isReportedPerAircraft(watch, state, event.seq, offersAircraftEvents)) {
                            reportedPerAircraft++
                        } else {
                            alerting[event.seq] = event to watch.id
                        }
                    }
                }
                changed[state.watchId] = applied
            }
            changed.values.forEach { server.upsertState(it) }

            val individualSoFar = sync.pollRunIndividual
            val classification = WatchAlertCatchUp.classify(
                candidates = alerting.values.map { (event, _) ->
                    WatchAlertCatchUp.Candidate(event.seq, Instant.ofEpochMilli(event.observedAt))
                },
                lastPollAt = poll.lastPollAt,
                now = poll.startedAt,
                expectedGap = poll.expectedGap,
                individualSoFar = individualSoFar,
            )
            val aircraftClassification = WatchAlertCatchUp.classifyAircraft(
                candidates = aircraftAlerting.values.map { (event, watchId) ->
                    WatchAlertCatchUp.AircraftCandidate(
                        seq = event.seq,
                        watchId = watchId,
                        observedAt = Instant.ofEpochMilli(event.observedAt),
                        capReached = event.capReached == true,
                    )
                },
                lastPollAt = poll.lastPollAt,
                now = poll.startedAt,
                expectedGap = poll.expectedGap,
                individualSoFar = sync.pollRunAircraft,
                perWatchSoFar = decodePerWatch(sync.pollRunAircraftPerWatch),
            )
            val stored = if (classification.summarized.isNotEmpty() || aircraftClassification.summarized.isNotEmpty()) {
                server.getOutbox().associateBy { it.id }
            } else {
                emptyMap()
            }
            val outbox = classification.individual.map { candidate ->
                val (event, watchId) = alerting.getValue(candidate.seq)
                WatchNotificationOutboxEntity(
                    id = WatchNotificationOutboxEntity.individualId(event.seq),
                    installationId = scope,
                    kind = KIND_INDIVIDUAL,
                    watchId = watchId,
                    eventSeq = event.seq,
                    aircraftIds = event.aircraftIds?.joinToString(","),
                    totalMatching = event.totalMatching,
                    observedAt = candidate.observedAt,
                    callsign = event.callsign,
                    createdAt = now,
                    aircraft = event.aircraft?.toAlertAircraft()?.encode(),
                )
            }.toMutableList()
            if (classification.summarized.isNotEmpty()) {
                val id = WatchNotificationOutboxEntity.summaryId(poll.id)
                val existing = stored[id]
                val summarizedWatches = classification.summarized.map { alerting.getValue(it.seq).second }
                outbox += WatchNotificationOutboxEntity(
                    id = id,
                    installationId = scope,
                    kind = KIND_SUMMARY,
                    observedAt = classification.summarized.maxOf { it.observedAt },
                    summaryCount = (existing?.summaryCount ?: 0) + classification.summarized.size,
                    summaryWatchIds = (existing?.summaryWatchIds.splitCsv() + summarizedWatches)
                        .distinct()
                        .joinToString(","),
                    createdAt = existing?.createdAt ?: now,
                )
            }
            outbox += aircraftClassification.individual.map { candidate ->
                val (event, watchId) = aircraftAlerting.getValue(candidate.seq)
                WatchNotificationOutboxEntity(
                    id = WatchNotificationOutboxEntity.individualId(event.seq),
                    installationId = scope,
                    kind = KIND_INDIVIDUAL,
                    watchId = watchId,
                    eventSeq = event.seq,
                    aircraftIds = event.aircraftId,
                    observedAt = candidate.observedAt,
                    callsign = event.callsign,
                    createdAt = now,
                    aircraft = event.aircraft?.toAlertAircraft()?.encode(),
                    eventKind = event.kind,
                    reason = event.reason,
                )
            }
            aircraftClassification.summarized.groupBy { it.watchId }.forEach { (watchId, summarized) ->
                val id = WatchNotificationOutboxEntity.watchSummaryId(poll.id, watchId)
                val existing = stored[id]
                outbox += WatchNotificationOutboxEntity(
                    id = id,
                    installationId = scope,
                    kind = KIND_SUMMARY,
                    watchId = watchId,
                    observedAt = (summarized.map { it.observedAt } + listOfNotNull(existing?.observedAt)).max(),
                    // A capped event stands for the transitions the server stopped reporting, not for one of its own
                    summaryCount = (existing?.summaryCount ?: 0) + summarized.count { !it.capReached },
                    capReached = existing?.capReached == true || summarized.any { it.capReached },
                    createdAt = existing?.createdAt ?: now,
                )
            }
            if (outbox.isNotEmpty()) server.upsertOutbox(outbox)

            val caughtUp = !page.hasMore
            writeSync {
                it.copy(
                    eventCursor = page.cursor,
                    pollRunId = if (caughtUp) null else poll.id,
                    pollRunIndividual = if (caughtUp) 0 else individualSoFar + classification.individual.size,
                    pollRunAircraft = if (caughtUp) 0 else aircraftClassification.individualTotal,
                    pollRunAircraftPerWatch = if (caughtUp) null else encodePerWatch(aircraftClassification.perWatch),
                    lastPollAt = if (caughtUp) now else it.lastPollAt,
                )
            }
            if (caughtUp) server.deleteEventsBefore(now.minus(EVENT_RETENTION))
            log(TAG) {
                "applyPage(): ${page.events.size} events, ${changed.size} watches changed, " +
                        "${classification.individual.size} alerts, ${classification.summarized.size} summarized, " +
                        "$reportedPerAircraft left to aircraft events, " +
                        "${aircraftClassification.individual.size} aircraft alerts, " +
                        "${aircraftClassification.summarized.size} aircraft summarized"
            }
            page.listRevision != sync.listRevision
        }

        /** Judged by its own seq: an aircraft event never moves the presence or its [WatchServerStateEntity.eventSeq]. */
        private fun isAircraftAlertDue(event: WatchEvent, watch: Watch, state: WatchServerStateEntity): Boolean {
            if (event.revision?.toLong() != state.serverRevision) return false
            if (!isDefinitionCurrent(watch, state) || !watch.isNotificationEnabled) return false
            if (event.aircraftId == null) return false
            val type = aircraftEventOf(event.kind, event.reason) ?: return false
            return type in watch.subscribedEvents()
        }

        /**
         * The server reports this match as `aircraft_matched` events too, which alert on their own. A match
         * up to [WatchServerStateEntity.aircraftAlertsFromSeq] may predate the settings and alerts as a presence.
         */
        private fun isReportedPerAircraft(
            watch: Watch,
            state: WatchServerStateEntity,
            seq: Long,
            offersAircraftEvents: Boolean,
        ): Boolean {
            val from = state.aircraftAlertsFromSeq ?: return false
            return seq > from && offersAircraftEvents &&
                    AircraftEvent.MATCHED in reportedEvents(state.serverAlertSettings) &&
                    AircraftEvent.MATCHED in watch.subscribedEvents()
        }

        private fun WatchEvent.toEntity(receivedAt: Instant) = WatchServerEventEntity(
            seq = seq,
            installationId = scope,
            kind = kind,
            observedAt = Instant.ofEpochMilli(observedAt),
            serverWatchId = watchId,
            watchId = localId,
            revision = revision?.toLong(),
            aircraftIds = aircraftIds?.joinToString(","),
            totalMatching = totalMatching,
            gapFrom = gapFrom?.let { Instant.ofEpochMilli(it) },
            gapUntil = gapUntil?.let { Instant.ofEpochMilli(it) },
            receivedAt = receivedAt,
        )

        /**
         * Only feeds the history views: a failure leaves what the earlier phases committed and the next
         * run picks up from the stored cursor.
         */
        suspend fun syncRollups() {
            val sync = watchDb.server.getSync(scope) ?: return
            if (sync.eventCursor == null) {
                log(TAG) { "syncRollups(): the list was not read yet, no watches to map rollups to" }
                return
            }
            val notBefore = sync.rollupsNotBefore
            if (notBefore != null && notBefore.isAfter(now())) {
                log(TAG) { "syncRollups(): held back until $notBefore" }
                return
            }
            val bootstrapped = try {
                pageRollups()
            } catch (e: ServerApiException) {
                val wait = e.readDeferral()
                if (wait != null) {
                    val until = now().plus(wait)
                    log(TAG, WARN) { "syncRollups(): ${e.code}, holding rollups back until $until" }
                    updateSync { it.copy(rollupsNotBefore = until) }
                } else {
                    log(TAG, WARN) { "syncRollups(): failed, left to the next run: ${e.asLog()}" }
                }
                false
            } catch (e: IOException) {
                log(TAG, WARN) { "syncRollups(): failed, left to the next run: ${e.asLog()}" }
                false
            }
            pruneRollups(unmapped = listApplied || bootstrapped)
        }

        /** True when this run read every rollup from the start. */
        private suspend fun pageRollups(): Boolean {
            var fromStart = (watchDb.server.getSync(scope)?.rollupCursor ?: 0L) == 0L
            var pages = 0
            while (true) {
                if (pages >= MAX_ROLLUP_PAGES_PER_RUN) {
                    log(TAG) { "pageRollups(): stopping after $pages pages" }
                    moreWork = true
                    return false
                }
                pages++
                val cursor = watchDb.server.getSync(scope)?.rollupCursor ?: 0L
                val page = try {
                    request { endpoint.watchRollups(it, after = cursor, limit = ROLLUP_PAGE_LIMIT) }
                } catch (e: ServerApiException) {
                    if (e.code != ServerCodes.CURSOR_EXPIRED || cursor == 0L) throw e
                    log(TAG, WARN) { "pageRollups(): cursor $cursor expired, reading every rollup again" }
                    restartRollups()
                    fromStart = true
                    continue
                }
                applyRollupPage(page)
                if (!page.hasMore) {
                    rollupsComplete = true
                    return fromStart
                }
            }
        }

        private suspend fun restartRollups() = watchDb.serverTransaction {
            server.deleteRollupsOf(scope)
            writeSync { it.copy(rollupCursor = 0L) }
        }

        /**
         * Rows of server watches no state maps yet are stored as well, the next list read maps or prunes
         * them; skipping them would lose final hours the cursor has already passed.
         */
        private suspend fun applyRollupPage(page: WatchRollupsResponse) = watchDb.serverTransaction {
            // Upserted in seq order, so the newest copy of an hour in the page wins
            if (page.rollups.isNotEmpty()) server.upsertRollups(page.rollups.sortedBy { it.seq }.map { it.toEntity() })
            writeSync { it.copy(rollupCursor = page.cursor) }
            log(TAG) { "applyRollupPage(): ${page.rollups.size} rollups, cursor ${page.cursor}" }
        }

        private fun WatchRollup.toEntity() = WatchServerRollupEntity(
            serverWatchId = watchId,
            revision = revision.toLong(),
            hour = Instant.ofEpochMilli(hour),
            source = source,
            watchId = localId,
            installationId = scope,
            seq = seq,
            evaluationBasis = evaluationBasis,
            aircraftCount = aircraftCount,
            coverage = coverage,
            coveredMinutes = coveredMinutes,
            isFinal = isFinal,
            lastSeenAt = lastSeenAt?.let { Instant.ofEpochMilli(it) },
            lastSeenAircraftId = lastSeenAircraftId,
            lastSeenCallsign = lastSeenCallsign,
            countCapped = countCapped,
        )

        /** With [unmapped], the states are known to be current and rows of server watches none maps go too. */
        private suspend fun pruneRollups(unmapped: Boolean) {
            val (old, orphaned) = watchDb.serverTransaction {
                val old = server.deleteRollupsBefore(now().minus(ROLLUP_RETENTION))
                val orphaned = if (unmapped) {
                    server.deleteRollupsExcept(server.getAllStates().mapNotNull { it.serverWatchId }.toSet())
                } else {
                    0
                }
                old to orphaned
            }
            if (old + orphaned > 0) log(TAG) { "pruneRollups(): $old past the retention, $orphaned unmapped" }
        }

        suspend fun result(): Result.Done {
            if (resumeAt == null && !moreWork) moreWork = hasRemainingWork()
            // A backfill's history rows may carry its sighting, also once the list shows it finished
            val rollupsOwed = !rollupsComplete && backfillFollowUp.isOpen(now())
            val pending = pendingBackfills()
            val backfillNotBefore = if (pending.isNotEmpty() || rollupsOwed) {
                val sync = watchDb.server.getSync(scope)
                val eventsHold = sync?.eventsNotBefore?.takeIf { it.isAfter(now()) }
                // A rollup hold never delays the list read of a pending backfill
                val rollupsHold = sync?.rollupsNotBefore?.takeIf { pending.isEmpty() && it.isAfter(now()) }
                listOfNotNull(eventsHold, rereadRetryAt, rollupsHold).maxOrNull()
            } else {
                null
            }
            return Result.Done(
                moreWork = moreWork,
                resumeAt = resumeAt,
                pendingBackfills = pending,
                backfillNotBefore = backfillNotBefore,
                rollupsOwed = rollupsOwed,
            )
        }

        /** Held watches whose backfill is pending for the definition the server has. */
        private suspend fun pendingBackfills(): Set<PendingBackfill> =
            watchDb.serverTransaction {
                val states = server.getAllStates().associateBy { it.watchId }
                watches().mapNotNull { watch ->
                    val state = states[watch.id] ?: return@mapNotNull null
                    val serverWatchId = state.serverWatchId ?: return@mapNotNull null
                    val revision = state.serverRevision ?: return@mapNotNull null
                    if (!isDefinitionCurrent(watch, state)) return@mapNotNull null
                    if (state.backfill != BACKFILL_PENDING) return@mapNotNull null
                    PendingBackfill(watch.id, serverWatchId, revision)
                }.toSet()
            }

        private suspend fun hasRemainingWork(): Boolean = watchDb.serverTransaction {
            if (server.getTombstones(scope).isNotEmpty()) return@serverTransaction true
            val states = server.getAllStates().associateBy { it.watchId }
            watches().any { watch ->
                val state = states[watch.id]
                val uploadState = state?.uploadState
                val definition = sendableShape(watch, state) != null && uploadState !in UPLOAD_REFUSED &&
                        uploadState != UPLOAD_NOT_COMPARABLE && isDirty(watch, state)
                definition || settingsEligible(watch, state)
            }
        }

        private suspend fun hydrate() {
            log(TAG) { "hydrate()" }
            applyList(request { endpoint.watchList(it) }, ListMode.HYDRATE)
        }

        private suspend fun reread() {
            log(TAG) { "reread()" }
            applyList(request { endpoint.watchList(it) }, ListMode.REREAD)
        }

        /**
         * Maps the server's watches onto the local ones. How much of the observed state a watch whose
         * revision did not change takes depends on [mode], the stored one may be newer than this answer.
         * [sent] is set for a selection's answer: a watch in it has its alert settings acknowledged only
         * for what the selection sent.
         */
        private suspend fun applyList(
            list: WatchListResponse,
            mode: ListMode,
            sent: Map<WatchId, SentSettings>? = null,
        ) {
            listLimits = list.limits
            watchDb.serverTransaction {
                val now = now()
                val storedCursor = server.getSync(scope)?.eventCursor
                val listBehindCursor = storedCursor != null && list.cursor <= storedCursor
                val locals = watches().associateBy { it.id }
                val states = server.getAllStates().associateBy { it.watchId }
                val tombstoned = server.getTombstones(scope).map { it.watchId }.toSet()
                val expired = list.state == LIST_EXPIRED
                val listed = if (expired) emptyList() else list.watches

                val orphans = mutableListOf<WatchServerTombstoneEntity>()
                listed.forEach { remote ->
                    // Its server copy waits for deletion, mapping it again would undo a refused edit
                    if (remote.localId in tombstoned) return@forEach
                    val local = locals[remote.localId]
                    if (local == null) {
                        orphans += WatchServerTombstoneEntity(remote.localId, scope, now)
                        return@forEach
                    }
                    val existing = states[local.id]
                    val sameRevision = existing?.serverWatchId == remote.watchId &&
                            existing.serverRevision == remote.revision.toLong()
                    val takePresence = when (mode) {
                        ListMode.HYDRATE -> !sameRevision || remote.eventSeq >= existing!!.eventSeq
                        ListMode.REREAD -> !sameRevision
                        ListMode.REFRESH -> !sameRevision || listBehindCursor && remote.eventSeq >= existing!!.eventSeq
                        ListMode.REPLACE -> true
                    }
                    // In any mode: a reread would store the finished backfill with the last seen from before it
                    val backfillFinished = sameRevision && existing!!.backfill == BACKFILL_PENDING &&
                            remote.backfill != BACKFILL_PENDING
                    val takeLastSeen = takePresence || mode == ListMode.REFRESH || backfillFinished
                    val observed = (existing ?: pendingState(local.id, now))
                        .observed(remote, takePresence = takePresence, takeLastSeen = takeLastSeen, now = now)
                    server.upsertState(
                        when (remote.definitionMatch(local)) {
                            DefinitionMatch.SAME -> observed.copy(
                                uploadState = UPLOAD_SYNCED,
                                ackedDefinitionRevision = local.definitionRevision,
                                uploadBlockedAt = null,
                            ).withBreadth(remote.breadth)

                            DefinitionMatch.DIFFERENT -> when {
                                existing?.uploadState == UPLOAD_REJECTED_INVALID -> observed
                                existing?.uploadState == UPLOAD_FILTERS_UNAVAILABLE && local.shape() is Shape.Filter ->
                                    observed

                                else -> observed.copy(uploadState = UPLOAD_PENDING, uploadBlockedAt = null)
                            }.copy(ackedDefinitionRevision = null).withBreadth(null)

                            // A clean one keeps its upload state and acknowledgement while the server copy is
                            // the one it acknowledged. A pending local edit is held, sending it would overwrite
                            // a server copy that may be the newer one, and a changed server copy may not be ours.
                            DefinitionMatch.NOT_COMPARABLE -> when {
                                existing == null -> observed.copy(uploadState = UPLOAD_NOT_COMPARABLE)
                                local.decodedFilter != null && (!sameRevision || isDirty(local, existing)) ->
                                    observed.copy(
                                        uploadState = when (existing.uploadState) {
                                            UPLOAD_REJECTED_INVALID -> UPLOAD_REJECTED_INVALID
                                            else -> UPLOAD_NOT_COMPARABLE
                                        },
                                        ackedDefinitionRevision = null,
                                        uploadBlockedAt = null,
                                    )

                                else -> observed
                            }.withBreadth(null)
                        }.settingsAcknowledged(local, sent?.get(local.id), selectionResponse = sent != null)
                            .aircraftAlertsFrom(local, list.cursor)
                    )
                }
                if (orphans.isNotEmpty()) {
                    log(TAG, INFO) { "applyList(): ${orphans.size} server watches without a local one" }
                    server.insertTombstones(orphans)
                }

                val listedIds = listed.map { it.localId }.toSet()
                val vanished = states.values.filter { it.serverWatchId != null && it.watchId !in listedIds }
                if (vanished.isNotEmpty()) {
                    log(TAG, INFO) { "applyList(): ${vanished.size} watches are gone from the server (state=${list.state})" }
                    vanished.forEach { server.upsertState(it.unmapped(now)) }
                    server.deleteRollupsFor(vanished.map { it.watchId }.toSet())
                }

                writeSync { sync ->
                    sync.copy(
                        listRevision = list.revision,
                        listState = list.state,
                        eventCursor = if (expired || sync.eventCursor == null || mode == ListMode.REPLACE) {
                            list.cursor
                        } else {
                            sync.eventCursor
                        },
                    )
                }
            }
            listApplied = true
        }

        private fun pendingState(watchId: WatchId, now: Instant) = WatchServerStateEntity(
            watchId = watchId,
            installationId = scope,
            uploadState = UPLOAD_PENDING,
            updatedAt = now,
        )

        private fun WatchServerStateEntity.observed(
            remote: WatchListWatch,
            takePresence: Boolean,
            takeLastSeen: Boolean,
            now: Instant,
        ): WatchServerStateEntity {
            // A last match is only known to hold for the server watch and revision it was observed under
            val sameDefinition = serverWatchId == remote.watchId && serverRevision == remote.revision.toLong()
            return copy(
                installationId = scope,
                serverWatchId = remote.watchId,
                serverRevision = remote.revision.toLong(),
                status = remote.status,
                pauseReason = remote.pauseReason,
                backfill = remote.backfill,
                presence = if (takePresence) remote.presence else presence,
                eventSeq = if (takePresence) remote.eventSeq else eventSeq,
                lastSeenAt = if (takeLastSeen) remote.lastSeenAt?.let { Instant.ofEpochMilli(it) } else lastSeenAt,
                lastSeenAircraftId = if (takeLastSeen) remote.lastSeenAircraftId else lastSeenAircraftId,
                lastSeenCallsign = if (takeLastSeen) remote.lastSeenCallsign else lastSeenCallsign,
                lastMatchSeq = lastMatchSeq.takeIf { sameDefinition },
                lastMatchAt = lastMatchAt.takeIf { sameDefinition },
                lastMatchAircraftIds = lastMatchAircraftIds.takeIf { sameDefinition },
                lastMatchTotal = lastMatchTotal.takeIf { sameDefinition },
                // Omitted while the server serves no aircraft events, which says nothing about what it stored
                serverAlertSettings = remote.alertSettings?.canonicalSettings(),
                // Settings belong to the server watch, one created again starts with none
                ackedSettingsGeneration = ackedSettingsGeneration.takeIf { serverWatchId == remote.watchId },
                aircraftAlertsFromSeq = aircraftAlertsFromSeq.takeIf { serverWatchId == remote.watchId },
                pendingAircraftAlertsFromSeq = pendingAircraftAlertsFromSeq.takeIf { serverWatchId == remote.watchId },
                updatedAt = now,
            )
        }

        /** Its figures change without a revision change; null clears them. */
        private fun WatchServerStateEntity.withBreadth(breadth: WatchListBreadth?) = copy(
            breadthState = breadth?.state,
            breadthCause = breadth?.cause,
            breadthCandidates = breadth?.candidates,
            breadthCandidateLimit = breadth?.candidateLimit,
            breadthDay = breadth?.day,
            breadthHoursOverLimit = breadth?.hoursOverLimit,
            breadthTooBroadHours = breadth?.tooBroadHours,
            breadthMatchLimit = breadth?.matchLimit,
        )

        /**
         * After [observed]: the server holds the settings [watch] wants for its current generation, or
         * with [sent] those the selection sent, never a change made since. Outside a [selectionResponse],
         * other reported settings withdraw the current generation's acknowledgement, e.g. after another
         * client's selection.
         */
        private fun WatchServerStateEntity.settingsAcknowledged(
            watch: Watch,
            sent: SentSettings?,
            selectionResponse: Boolean,
        ): WatchServerStateEntity {
            val reported = serverAlertSettings ?: return this
            if (sent != null) return if (reported == sent.value) copy(ackedSettingsGeneration = sent.generation) else this
            return when {
                reported == watch.desiredSettings() -> copy(ackedSettingsGeneration = watch.settingsGeneration)
                !selectionResponse && ackedSettingsGeneration == watch.settingsGeneration ->
                    copy(ackedSettingsGeneration = null)

                else -> this
            }
        }

        /**
         * After [settingsAcknowledged]: a boundary lasts while the server reports `matched` and the watch wants it,
         * also across changes of its other settings. The first list acknowledging the current settings with
         * `matched` sets it to the cursor of the list the acknowledged selection was built from, else to this
         * list's [cursor].
         */
        private fun WatchServerStateEntity.aircraftAlertsFrom(watch: Watch, cursor: Long): WatchServerStateEntity {
            val held = AircraftEvent.MATCHED in reportedEvents(serverAlertSettings) &&
                    AircraftEvent.MATCHED in watch.subscribedEvents()
            return when {
                !held -> copy(aircraftAlertsFromSeq = null, pendingAircraftAlertsFromSeq = null)
                aircraftAlertsFromSeq != null -> copy(pendingAircraftAlertsFromSeq = null)
                ackedSettingsGeneration != watch.settingsGeneration -> this
                else -> copy(
                    aircraftAlertsFromSeq = pendingAircraftAlertsFromSeq
                        ?.takeIf { sentSettingsGeneration == ackedSettingsGeneration }
                        ?: cursor,
                    pendingAircraftAlertsFromSeq = null,
                )
            }
        }

        /**
         * The server no longer holds the watch, it is uploaded again as a new one; a refused definition
         * only once it changed, a blocked one once its block is lifted. The presence stays as the
         * create's baseline, valid while the local definition is still
         * [WatchServerStateEntity.ackedDefinitionRevision].
         */
        private fun WatchServerStateEntity.unmapped(now: Instant) = WatchServerStateEntity(
            watchId = watchId,
            installationId = scope,
            uploadState = when (uploadState) {
                UPLOAD_REJECTED_INVALID, UPLOAD_FILTERS_UNAVAILABLE -> uploadState
                else -> UPLOAD_PENDING
            },
            uploadBlockedAt = uploadBlockedAt.takeIf { uploadState == UPLOAD_FILTERS_UNAVAILABLE },
            // The policy that refused its alert settings refuses them for the new server watch too
            settingsBlockedAt = settingsBlockedAt,
            sentGeneration = sentGeneration,
            ackedDefinitionRevision = ackedDefinitionRevision,
            presence = presence?.takeIf { it in CONCLUSIVE_PRESENCE },
            lastSeenAt = lastSeenAt,
            lastSeenAircraftId = lastSeenAircraftId,
            lastSeenCallsign = lastSeenCallsign,
            updatedAt = now,
        )

        /** False when the cap stopped it. */
        private suspend fun deleteTombstones(): Boolean {
            for (tombstone in watchDb.server.getTombstones(scope)) {
                if (!spend()) return false
                log(TAG) { "deleteTombstones(): ${tombstone.watchId}" }
                request { endpoint.deleteWatch(it, tombstone.watchId) }
                watchDb.serverTransaction {
                    server.deleteTombstone(tombstone.watchId)
                    // A watch restored under the same id has to be created again
                    server.getState(tombstone.watchId)?.let { server.upsertState(it.unmapped(now())) }
                    // The answer carries no list revision, the stored one is outdated now
                    writeSync { it.copy(listRevision = null) }
                }
            }
            return true
        }

        /** False when the cap stopped it. */
        private suspend fun putWatches(): Boolean {
            val (watches, states) = watchDb.serverTransaction {
                watches().sortedWith(CREATION_ORDER) to server.getAllStates().associateBy { it.watchId }
            }
            for (watch in watches) {
                if (!needsUpload(watch, states[watch.id], watches.size)) continue
                if (!spend()) return false
                upload(watch.id)
                if (exhausted) return false
            }
            return true
        }

        private fun isDirty(watch: Watch, state: WatchServerStateEntity?): Boolean = state == null ||
                state.serverWatchId == null ||
                state.serverRevision == null ||
                state.ackedDefinitionRevision != watch.definitionRevision

        /** The server holds this local definition and this build can read it, so its events apply to the watch. */
        private fun isDefinitionCurrent(watch: Watch, state: WatchServerStateEntity?): Boolean =
            !isDirty(watch, state) && watch.decodedFilter != null

        /**
         * The shape this run may send [watch] in, null while it may send none. A watch it can't send
         * never counts as remaining work, so it holds back nothing else.
         */
        private fun sendableShape(watch: Watch, state: WatchServerStateEntity?): Shape? =
            if (state?.uploadState == UPLOAD_NOT_COMPARABLE) null else when (val shape = watch.shape()) {
                is Shape.Legacy -> shape
                is Shape.Filter -> shape.takeIf { access.offersWatchFilters && !filtersRefused && !isFilterBlocked(state) }
                null -> null
            }

        /** Refused as [ServerCodes.WATCH_FILTERS_UNAVAILABLE] under this run's policy or a newer one. */
        private fun isFilterBlocked(state: WatchServerStateEntity?): Boolean {
            if (state?.uploadState != UPLOAD_FILTERS_UNAVAILABLE) return false
            val blockedAt = state.uploadBlockedAt ?: return false
            return !access.fetchedAt.isAfter(blockedAt)
        }

        private fun needsUpload(watch: Watch, state: WatchServerStateEntity?, localCount: Int): Boolean {
            if (sendableShape(watch, state) == null) return false
            if (state == null) return true
            return when (state.uploadState) {
                // Every definition change raises the generation too
                UPLOAD_REJECTED_INVALID -> state.sentGeneration != watch.localGeneration
                UPLOAD_REJECTED_STORAGE -> maxStored?.let { localCount <= it } == true
                UPLOAD_NOT_COMPARABLE -> false
                else -> isDirty(watch, state)
            }
        }

        private suspend fun upload(id: WatchId) {
            var conflictRetried = false
            var notFoundRetried = false
            while (true) {
                val upload = prepare(id) ?: return
                val mutation = try {
                    request { endpoint.upsertWatch(it, id, upload.body) }.mutation
                } catch (e: ServerApiException) {
                    when (e.code) {
                        ServerCodes.INVALID_REQUEST -> {
                            if (upload.isCreate) {
                                log(TAG, WARN) { "upload($id): refused as invalid" }
                                reject(id, UPLOAD_REJECTED_INVALID)
                            } else {
                                log(TAG, WARN) { "upload($id): edit refused as invalid, deleting the server copy" }
                                retire(id)
                            }
                            return
                        }

                        ServerCodes.STORED_WATCH_LIMIT -> {
                            log(TAG, WARN) { "upload($id): no room to store it" }
                            reject(id, UPLOAD_REJECTED_STORAGE)
                            return
                        }

                        ServerCodes.WATCH_FILTERS_UNAVAILABLE -> {
                            if (upload.body.filter == null) throw e
                            // No verdict on the definition, it waits for a policy that offers filters again
                            log(TAG, WARN) { "upload($id): the server takes no filter watches now" }
                            filtersRefused = true
                            blockFilters(id)
                            accessRepo.refreshThrottled("watch-filters-unavailable")
                            return
                        }

                        ServerCodes.REVISION_CONFLICT -> {
                            if (conflictRetried) throw e
                            conflictRetried = true
                            reread()
                        }

                        ServerCodes.WATCH_NOT_FOUND -> {
                            if (notFoundRetried) throw e
                            notFoundRetried = true
                            unmap(id)
                        }

                        else -> throw e
                    }
                    if (!spend()) return
                    continue
                }
                acknowledge(id, upload, mutation)
                if (upload.isCreate) created++ else edited++
                return
            }
        }

        /** Builds the request from the watch as it is now and marks it as in flight; null when nothing is to send. */
        private suspend fun prepare(id: WatchId): Upload? = watchDb.serverTransaction {
            val watch = watches().firstOrNull { it.id == id } ?: return@serverTransaction null
            val state = server.getState(id)
            val shape = sendableShape(watch, state) ?: return@serverTransaction null
            if (state != null && !isDirty(watch, state)) return@serverTransaction null

            val serverRevision = if (state?.serverWatchId != null) state.serverRevision else null
            val isCreate = serverRevision == null
            val expectedWatchRevision = serverRevision?.toInt()
            val baseline = if (isCreate) baselineOf(watch, state) else null
            val body = when (shape) {
                is Shape.Legacy -> WatchUpsertRequest(
                    type = shape.definition.type,
                    value = shape.definition.value,
                    latitude = shape.definition.latitude,
                    longitude = shape.definition.longitude,
                    radiusKm = shape.definition.radiusKm,
                    minAltitudeFt = shape.definition.minAltitudeFt,
                    maxAltitudeFt = shape.definition.maxAltitudeFt,
                    expectedWatchRevision = expectedWatchRevision,
                    baseline = baseline,
                )

                is Shape.Filter -> WatchUpsertRequest(
                    filter = WatchFilterCodec.canonicalObject(shape.filter),
                    expectedWatchRevision = expectedWatchRevision,
                    baseline = baseline,
                )
            }
            val now = now()
            server.upsertState(
                (state ?: pendingState(id, now)).copy(
                    uploadState = UPLOAD_PENDING,
                    sentGeneration = watch.localGeneration,
                    uploadBlockedAt = null,
                    updatedAt = now,
                )
            )
            Upload(
                body = body,
                isCreate = isCreate,
                definitionRevision = watch.definitionRevision,
            )
        }

        /** What the server last knew about this definition, null when it knew nothing conclusive. */
        private fun baselineOf(watch: Watch, state: WatchServerStateEntity?): String? {
            val known = state?.presence
            if (known in CONCLUSIVE_PRESENCE && state?.ackedDefinitionRevision == watch.definitionRevision) return known
            return null
        }

        /** Acknowledges what was sent, a watch that changed meanwhile stays dirty. */
        private suspend fun acknowledge(id: WatchId, upload: Upload, mutation: WatchMutationResponse) =
            watchDb.serverTransaction {
                val now = now()
                // The answer's list revision also covers what it changed for other watches, e.g. one it
                // promoted to active; only a list read takes those
                writeSync { it.copy(listRevision = null) }
                // Deleted while in flight: its tombstone removes the server copy
                val state = server.getState(id) ?: return@serverTransaction
                val watch = watches().firstOrNull { it.id == id } ?: return@serverTransaction
                val remote = mutation.watch
                val revisionChanged = state.serverWatchId != remote.watchId ||
                        state.serverRevision != remote.revision.toLong()
                // An answer for a definition edited since describes the old one
                val breadth = remote.breadth.takeIf { upload.definitionRevision == watch.definitionRevision }
                server.upsertState(
                    state.observed(remote, takePresence = revisionChanged, takeLastSeen = revisionChanged, now = now).copy(
                        uploadState = UPLOAD_SYNCED,
                        ackedDefinitionRevision = upload.definitionRevision,
                        uploadBlockedAt = null,
                    ).withBreadth(breadth).settingsAcknowledged(watch, sent = null, selectionResponse = false)
                )
            }

        private suspend fun reject(id: WatchId, uploadState: String) = watchDb.serverTransaction {
            val state = server.getState(id) ?: return@serverTransaction
            server.upsertState(state.copy(uploadState = uploadState, uploadBlockedAt = null, updatedAt = now()))
        }

        /** Keeps the server copy and its mapping, the server goes on evaluating what it holds. */
        private suspend fun blockFilters(id: WatchId) = watchDb.serverTransaction {
            val state = server.getState(id) ?: return@serverTransaction
            server.upsertState(
                state.copy(uploadState = UPLOAD_FILTERS_UNAVAILABLE, uploadBlockedAt = access.fetchedAt, updatedAt = now())
            )
        }

        private suspend fun unmap(id: WatchId) = watchDb.serverTransaction {
            val state = server.getState(id) ?: return@serverTransaction
            server.upsertState(state.unmapped(now()))
            server.deleteRollupsFor(setOf(id))
        }

        /**
         * The server keeps the old definition of a refused edit and would go on matching it. Its copy is
         * deleted through a tombstone, and the watch stays refused until it changes again.
         */
        private suspend fun retire(id: WatchId) = watchDb.serverTransaction {
            val state = server.getState(id) ?: return@serverTransaction
            val now = now()
            server.upsertState(state.unmapped(now).copy(uploadState = UPLOAD_REJECTED_INVALID))
            server.insertTombstones(listOf(WatchServerTombstoneEntity(id, scope, now)))
            server.deleteRollupsFor(setOf(id))
        }

        /** Generation 0 was never set, so the default never clears or rewrites what the server stored. */
        private fun settingsPending(watch: Watch, state: WatchServerStateEntity?): Boolean =
            watch.settingsGeneration > 0 && state?.ackedSettingsGeneration != watch.settingsGeneration

        /** Refused under this run's policy or a newer one. */
        private fun isSettingsBlocked(state: WatchServerStateEntity): Boolean {
            val blockedAt = state.settingsBlockedAt ?: return false
            return !access.fetchedAt.isAfter(blockedAt)
        }

        /** Only a watch the server holds at its current definition can be named in a selection. */
        private fun settingsEligible(watch: Watch, state: WatchServerStateEntity?): Boolean {
            if (state == null || !settingsPending(watch, state) || !isDefinitionCurrent(watch, state)) return false
            if (!access.offersWatchAircraftEvents || settingsRefused || isSettingsBlocked(state)) return false
            return watch.desiredSettings() != null
        }

        private suspend fun anySettingsEligible(): Boolean = watchDb.serverTransaction {
            val states = server.getAllStates().associateBy { it.watchId }
            watches().any { settingsEligible(it, states[it.id]) }
        }

        /**
         * One selection carries every eligible change, built from a list read right before: a selection
         * names every stored watch, and the server's order and enabled states are only known from it.
         */
        private suspend fun sendAlertSettings() {
            if (!anySettingsEligible()) return
            var conflictRetried = false
            while (true) {
                val list = try {
                    request { endpoint.watchList(it) }
                } catch (e: ServerApiException) {
                    val wait = e.readDeferral() ?: throw e
                    log(TAG, WARN) { "sendAlertSettings(): ${e.code}, left to a later run" }
                    resumeBy(now().plus(wait))
                    return
                }
                applyList(list, ListMode.REREAD)
                val selection = buildSelection(list) ?: return
                if (!spend()) return
                markSent(selection)
                val response = try {
                    request { token ->
                        log(TAG, INFO) {
                            "selection(): sent ${selection.request.watches.size} entries, " +
                                    "${selection.sent.size} with alert settings, list revision ${list.revision}"
                        }
                        endpoint.putSelection(token, selection.request)
                    }
                } catch (e: ServerApiException) {
                    when (e.code) {
                        ServerCodes.REVISION_CONFLICT -> {
                            if (!conflictRetried) {
                                conflictRetried = true
                                continue
                            }
                            log(TAG, WARN) { "sendAlertSettings(): conflicted again, left to a later run" }
                        }

                        ServerCodes.WATCH_AIRCRAFT_EVENTS_UNAVAILABLE -> {
                            log(TAG, WARN) { "sendAlertSettings(): the server takes no alert settings now" }
                            settingsRefused = true
                            blockSettings(selection.sent.keys)
                            accessRepo.refreshThrottled("watch-aircraft-events-unavailable")
                        }

                        // No verdict on a watch, the settings wait for a newer policy
                        ServerCodes.INVALID_REQUEST -> {
                            log(TAG, WARN) { "sendAlertSettings(): selection refused as invalid" }
                            blockSettings(selection.sent.keys)
                        }

                        else -> throw e
                    }
                    return
                }
                applyList(response, ListMode.REREAD, selection.sent)
                return
            }
        }

        /** Null when no entry changes a setting. */
        private suspend fun buildSelection(list: WatchListResponse): Selection? = watchDb.serverTransaction {
            if (list.state == LIST_EXPIRED) return@serverTransaction null
            val watches = watches().associateBy { it.id }
            val states = server.getAllStates().associateBy { it.watchId }
            val sent = mutableMapOf<WatchId, SentSettings>()
            list.watches.forEach { remote ->
                val watch = watches[remote.localId] ?: return@forEach
                val state = states[remote.localId]
                if (state?.serverWatchId != remote.watchId || !settingsEligible(watch, state)) return@forEach
                val desired = watch.desiredSettings() ?: return@forEach
                if (desired == remote.alertSettings?.canonicalSettings()) return@forEach
                sent[watch.id] = SentSettings(watch.settingsGeneration, desired, list.cursor)
            }
            if (sent.isEmpty()) return@serverTransaction null

            if (list.watches.any { it.enabled == null }) {
                log(TAG, WARN) { "buildSelection(): the list lacks an enabled state, leaving the settings to a newer policy" }
                writeSettingsBlock(sent.keys)
                return@serverTransaction null
            }
            val entries = list.watches.map { remote ->
                SelectionEntry(
                    localId = remote.localId,
                    enabled = remote.enabled!!,
                    alertSettings = sent[remote.localId]?.let { Json.parseToJsonElement(it.value).jsonObject },
                )
            }
            Selection(SelectionRequest(expectedListRevision = list.revision, watches = entries), sent)
        }

        /** Stored before the selection goes: its answer may be lost, or carry a cursor past events it changed. */
        private suspend fun markSent(selection: Selection) = watchDb.serverTransaction {
            val now = now()
            selection.sent.forEach { (id, settings) ->
                val state = server.getState(id) ?: return@forEach
                server.upsertState(
                    state.copy(
                        sentSettingsGeneration = settings.generation,
                        sentAlertSettings = settings.value,
                        // An established boundary outlasts this selection, it needs no new one
                        pendingAircraftAlertsFromSeq = settings.listCursor.takeIf {
                            state.aircraftAlertsFromSeq == null && AircraftEvent.MATCHED in reportedEvents(settings.value)
                        },
                        updatedAt = now,
                    )
                )
            }
        }

        /** Keeps the desired settings, they wait for a policy newer than this run's. */
        private suspend fun WatchDatabase.ServerWriter.writeSettingsBlock(ids: Set<WatchId>) {
            val now = now()
            ids.forEach { id ->
                server.getState(id)?.let { server.upsertState(it.copy(settingsBlockedAt = access.fetchedAt, updatedAt = now)) }
            }
        }

        private suspend fun blockSettings(ids: Set<WatchId>) = watchDb.serverTransaction { writeSettingsBlock(ids) }
    }

    companion object {
        private const val MAX_MUTATIONS_PER_RUN = 40
        private const val MAX_EVENT_PAGES_PER_RUN = 10
        private const val EVENT_PAGE_LIMIT = 200
        private val EVENT_RETENTION: Duration = Duration.ofDays(7)
        private const val MAX_ROLLUP_PAGES_PER_RUN = 5
        private const val ROLLUP_PAGE_LIMIT = 1000
        private val ROLLUP_RETENTION: Duration = Duration.ofDays(31)
        private val LIST_DELETED_DEFERRAL: Duration = Duration.ofHours(24)

        private const val LIST_EXPIRED = "expired"
        private const val PRESENCE_PRESENT = "present"
        private const val PRESENCE_ABSENT = "absent"
        private const val EVENT_MATCHED = "matched"
        private const val EVENT_CLEARED = "cleared"
        private const val EVENT_AIRCRAFT_MATCHED = "aircraft_matched"
        private const val EVENT_AIRCRAFT_UNMATCHED = "aircraft_unmatched"
        private const val REASON_LEFT = "left"
        private const val REASON_LOST = "lost"
        private val CONCLUSIVE_PRESENCE = setOf(PRESENCE_PRESENT, PRESENCE_ABSENT)

        private val CREATION_ORDER = compareBy<Watch>({ it.addedAt }, { it.id })

        private val TAG = logTag("Watch", "List", "Sync")

        /** Refusals that hold uploads back until the server's hint, instead of failing the run. */
        private fun ServerApiException.uploadDeferral(): Duration? = when (code) {
            ServerCodes.WATCH_LIST_DELETED -> LIST_DELETED_DEFERRAL
            ServerCodes.WATCHLIST_UNAVAILABLE,
            ServerCodes.WATCH_MUTATION_BUDGET_EXCEEDED,
            ServerCodes.QUOTA_EXCEEDED,
            ServerCodes.DATABASE_UNAVAILABLE -> retryAfter

            else -> null
        }

        /** Refusals of a read that hold polls back until the server's hint, instead of failing the run. */
        private fun ServerApiException.readDeferral(): Duration? = when (code) {
            ServerCodes.WATCH_LIST_DELETED -> LIST_DELETED_DEFERRAL
            ServerCodes.INSTALLATION_RATE_EXCEEDED,
            ServerCodes.QUOTA_EXCEEDED,
            ServerCodes.DATABASE_UNAVAILABLE -> retryAfter

            else -> null
        }

        private fun String?.splitCsv(): List<String> = this?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

        /** Null for a kind or a reason this build doesn't know. */
        private fun aircraftEventOf(kind: String, reason: String?): AircraftEvent? = when (kind) {
            EVENT_AIRCRAFT_MATCHED -> AircraftEvent.MATCHED
            EVENT_AIRCRAFT_UNMATCHED -> when (reason) {
                REASON_LEFT -> AircraftEvent.LEFT
                REASON_LOST -> AircraftEvent.LOST
                else -> null
            }

            else -> null
        }

        /** The aircraft events the user wants alerts for, none for stored settings this build can't decode. */
        private fun Watch.subscribedEvents(): Set<AircraftEvent> = reportedEvents(alertSettings)

        private fun reportedEvents(encoded: String?): Set<AircraftEvent> =
            encoded?.let { WatchAlertSettings.decode(it) }?.aircraftEvents.orEmpty()

        private val PER_WATCH = MapSerializer(String.serializer(), Int.serializer())

        private fun decodePerWatch(text: String?): Map<WatchId, Int> {
            if (text == null) return emptyMap()
            return try {
                Json.decodeFromString(PER_WATCH, text)
            } catch (e: IllegalArgumentException) {
                log(TAG, WARN) { "decodePerWatch(): unreadable $text, counting from zero" }
                emptyMap()
            }
        }

        private fun encodePerWatch(perWatch: Map<WatchId, Int>): String? =
            perWatch.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(PER_WATCH, it) }

        private const val TYPE_FILTER = "filter"

        /** Null for a filter this build can't decode. */
        private fun Watch.shape(): Shape? = decodedFilter?.let { filter ->
            LegacyWatchFilter.definitionOf(filter)?.let { Shape.Legacy(it) } ?: Shape.Filter(filter)
        }

        private val NO_ALERT_SETTINGS = WatchAlertSettings().encode()

        /** The canonical encoding, null for stored settings this build can't decode. */
        private fun Watch.desiredSettings(): String? {
            val stored = alertSettings ?: return NO_ALERT_SETTINGS
            return WatchAlertSettings.decode(stored)?.encode()
        }

        /** Settings this build can't decode stay as the server sent them and never equal a local value. */
        private fun JsonObject.canonicalSettings(): String {
            val text = toString()
            return WatchAlertSettings.decode(text)?.encode() ?: text
        }

        private enum class DefinitionMatch {
            SAME,
            DIFFERENT,

            /** One of the two filters doesn't decode, the server copy can't be told apart from an outdated one. */
            NOT_COMPARABLE,
        }

        /** A legacy and a filter server copy of the same filter both match it. */
        private fun WatchListWatch.definitionMatch(watch: Watch): DefinitionMatch {
            val local = watch.decodedFilter ?: return DefinitionMatch.NOT_COMPARABLE
            val remote = if (type == TYPE_FILTER) {
                val raw = filter ?: return DefinitionMatch.NOT_COMPARABLE
                val decoded = WatchFilterCodec.decodeStored(raw.toString(), WatchFilterCodec.FORMAT_VERSION)
                (decoded as? WatchFilterCodec.StoredResult.Decoded)?.filter ?: return DefinitionMatch.NOT_COMPARABLE
            } else {
                LegacyWatchFilter.of(
                    WatchDefinition(
                        type = type,
                        value = value,
                        latitude = latitude,
                        longitude = longitude,
                        radiusKm = radiusKm,
                        minAltitudeFt = minAltitudeFt,
                        maxAltitudeFt = maxAltitudeFt,
                    )
                )
            }
            if (remote == null) return DefinitionMatch.NOT_COMPARABLE
            return if (sameFilter(remote, local)) DefinitionMatch.SAME else DefinitionMatch.DIFFERENT
        }

        /** The area by IEEE comparison, as the wire's numbers compare: a latitude of -0.0 is 0.0. */
        private fun sameFilter(a: WatchFilter, b: WatchFilter): Boolean {
            val areaA = a.area
            val areaB = b.area
            val sameArea = if (areaA == null || areaB == null) {
                areaA == areaB
            } else {
                areaA.latitude == areaB.latitude && areaA.longitude == areaB.longitude && areaA.radiusKm == areaB.radiusKm
            }
            return sameArea && a.copy(area = null) == b.copy(area = null)
        }
    }
}

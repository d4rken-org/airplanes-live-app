package eu.darken.apl.watch.core.server

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.http.HttpModule
import eu.darken.apl.main.core.BackgroundSync
import eu.darken.apl.main.core.BackgroundSyncLevel
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.server.api.WatchListWatch
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_SYNCED
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity.Companion.PHASE_HYDRATE
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity.Companion.PHASE_LIVE
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.EVENTS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.NO_SETTINGS
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.ROLLUPS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider
import java.time.Duration
import java.time.Instant

/**
 * A user who synced on v11 upgrades: the v11 database file is opened through every migration the app
 * registers, and the sync runs on the result against a fake of the server's watch list contract that
 * holds the watches as v11 uploaded them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchListSyncMigrationAcceptanceTest(
    private val filters: Boolean,
    private val aircraftEvents: Boolean,
) {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val json = ServerModule.serverJson()
    private val monotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }
    private val serverClock = ServerClock(monotonicClock).apply { noteServerTime(NOW.toEpochMilli()) }

    private lateinit var mockWebServer: MockWebServer
    private lateinit var fake: FakeWatchListServer
    private lateinit var endpoint: ServerEndpoint
    private lateinit var db: WatchDatabase
    private lateinit var sync: WatchListSync
    private val compatStore = TestCompatibilityStore()

    private val sessionManager = mockk<SessionManager>()
    private val accessRepo = mockk<AccessRepo>(relaxed = true)
    private val alerts = mockk<WatchServerAlerts>(relaxed = true)
    private val backgroundSync = mockk<BackgroundSync>()
    private val backfillFollowUp = mockk<WatchBackfillFollowUp>()

    @Before
    fun setup() {
        context.deleteDatabase(DB_NAME)
        fake = FakeWatchListServer(json, NOW).apply {
            filtersOn = filters
            aircraftEventsOn = aircraftEvents
        }
        mockWebServer = MockWebServer().apply {
            dispatcher = fake
            start()
        }
        endpoint = ServerEndpoint(
            baseClient = HttpModule().baseHttpClient(),
            json = json,
            dispatcherProvider = TestDispatcherProvider(),
            serverClock = serverClock,
            compatibility = compatStore.holder(),
        ).apply {
            baseUrl = mockWebServer.url("/").toString()
        }

        every { accessRepo.state } returns MutableStateFlow(access())
        coEvery { sessionManager.authedAs<Any?>(any()) } coAnswers {
            firstArg<suspend (String, String) -> Any?>().invoke(INSTALLATION, "token")
        }
        every { backgroundSync.level } returns MutableStateFlow(BackgroundSyncLevel.BALANCED)
        coEvery { backfillFollowUp.isOpen(any()) } returns false
    }

    @After
    fun teardown() {
        mockWebServer.shutdown()
        context.deleteDatabase(DB_NAME)
        compatStore.close()
    }

    private fun access() = AccessState(
        installationId = INSTALLATION,
        fetchedAt = NOW,
        tier = AccessState.Tier.FEEDER,
        restricted = false,
        allowanceScope = "principal",
        limits = TierPolicy(
            viewingIntervalSeconds = 5,
            maxRadiusNm = 25,
            watchTypes = listOf("hex", "callsign", "squawk", "location"),
        ),
        usage = Usage(
            resetsAt = NOW.plus(Duration.ofHours(12)).toEpochMilli(),
            viewing = Allowance(used = 0, remaining = 0),
            search = Allowance(used = 0, remaining = 0),
            watch = Allowance(used = 0, remaining = 0),
        ),
        installationRequests = RequestLimits(RequestRate(1.0, 3), RequestRate(1.0, 3), RequestRate(1.0, 3), 3),
        aircraftOperations = listOfNotNull(
            AccessState.OPERATION_WATCHLIST,
            AccessState.OPERATION_WATCH_FILTERS.takeIf { filters },
            AccessState.OPERATION_WATCH_AIRCRAFT_EVENTS.takeIf { aircraftEvents },
        ),
    )

    /** Writes the v11 file with [rows], then opens it as the app does. */
    private suspend fun upgrade(rows: List<String>) {
        val path = context.getDatabasePath(DB_NAME)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { v11 ->
            V11_SCHEMA.forEach { v11.execSQL(it) }
            v11.execSQL(CREATE_ROOM_MASTER)
            v11.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V11_IDENTITY_HASH')")
            rows.forEach { v11.execSQL(it) }
            v11.version = 11
        }
        db = WatchDatabase(context)
        // The first read runs the migrations
        db.snapshot()
        sync = WatchListSync(
            sessionManager = sessionManager,
            endpoint = endpoint,
            accessRepo = accessRepo,
            watchDb = db,
            serverClock = serverClock,
            alerts = alerts,
            backgroundSync = backgroundSync,
            backfillFollowUp = backfillFollowUp,
            clock = monotonicClock,
        )
    }

    /** The server's copy of what v11 uploaded, with the list position the v11 sync row stored. */
    private fun serverHolds(watches: List<Synced>, extra: List<WatchListWatch> = emptyList()) {
        fake.watches += watches.map { it.asRemote() } + extra
        fake.revision = LIST_REVISION
        fake.cursor = EVENT_CURSOR
        fake.rollupSeq = ROLLUP_CURSOR
    }

    private fun Synced.asRemote() = remote(
        localId = id,
        serverId = serverId,
        revision = serverRevision,
        definition = definition,
        presence = presence,
        eventSeq = eventSeq,
        lastSeenAt = lastSeenAt,
        lastSeenAircraftId = lastSeenAircraftId,
        lastSeenCallsign = lastSeenCallsign,
    )

    private fun remote(
        localId: String,
        serverId: String,
        revision: Int,
        definition: WatchDefinition,
        presence: String,
        eventSeq: Long,
        lastSeenAt: Instant? = null,
        lastSeenAircraftId: String? = null,
        lastSeenCallsign: String? = null,
    ) = WatchListWatch(
        localId = localId,
        watchId = serverId,
        type = definition.type,
        value = definition.value,
        latitude = definition.latitude,
        longitude = definition.longitude,
        radiusKm = definition.radiusKm,
        minAltitudeFt = definition.minAltitudeFt,
        maxAltitudeFt = definition.maxAltitudeFt,
        revision = revision,
        status = "active",
        createdAt = CREATED.toEpochMilli(),
        updatedAt = CREATED.toEpochMilli(),
        presence = presence,
        lastSeenAt = lastSeenAt?.toEpochMilli(),
        lastSeenAircraftId = lastSeenAircraftId,
        lastSeenCallsign = lastSeenCallsign,
        eventSeq = eventSeq,
        backfill = "done",
        enabled = true,
        alertSettings = if (aircraftEvents) Json.parseToJsonElement(NO_SETTINGS).jsonObject else null,
    )

    private fun mutations(from: Int = 0) = fake.calls.drop(from)
        .filter { it.method != "GET" }
        .map { it.method to it.path }

    private fun listReads(from: Int = 0) = fake.calls.drop(from).count { it.method == "GET" && it.path == LIST_PATH }

    /** Every request the fake recorded, of every run, was a read. */
    private suspend fun serverSawNoWrite() {
        mutations().shouldBeEmpty()
        fake.calls.forEach { call ->
            withClue("${call.method} ${call.path}") {
                call.method shouldBe "GET"
                (call.path.substringBefore('?') in READ_PATHS) shouldBe true
            }
        }
        db.server.getTombstones(INSTALLATION).shouldBeEmpty()
    }

    /** With [serverIds], each watch is mapped to the server watch v11 stored for it. */
    private suspend fun everyWatchSynced(serverIds: Map<WatchId, Pair<String, Long>>? = null) {
        val watches = db.snapshot()
        val states = db.server.getAllStates().associateBy { it.watchId }
        states.keys shouldBe watches.map { it.id }.toSet()
        watches.forEach { watch ->
            withClue(watch.id) {
                states.getValue(watch.id).apply {
                    installationId shouldBe INSTALLATION
                    uploadState shouldBe UPLOAD_SYNCED
                    ackedDefinitionRevision shouldBe watch.definitionRevision
                    if (serverIds != null) {
                        (serverWatchId to serverRevision) shouldBe serverIds.getValue(watch.id)
                    }
                    if (aircraftEvents) {
                        serverAlertSettings shouldBe NO_SETTINGS
                        ackedSettingsGeneration shouldBe 0L
                    } else {
                        serverAlertSettings shouldBe null
                        ackedSettingsGeneration shouldBe null
                    }
                }
            }
        }
    }

    private fun Map<WatchId, Watch>.showTheV11Values() {
        keys shouldBe setOf(HEX, FLIGHT, SQUAWK, AREA_MIN, AREA_MAX)
        getValue(HEX).shouldBeInstanceOf<AircraftWatch>().apply {
            hex shouldBe "3C6444"
            lastRegistration shouldBe "D-AIHA"
            name shouldBe null
            note shouldBe "Lufthansa"
            isNotificationEnabled shouldBe true
            addedAt shouldBe createdAt(0)
            definitionRevision shouldBe 2L
            localGeneration shouldBe 5L
        }
        getValue(FLIGHT).shouldBeInstanceOf<FlightWatch>().apply {
            callsign shouldBe "DLH400"
            note shouldBe ""
            isNotificationEnabled shouldBe false
            addedAt shouldBe createdAt(1)
            definitionRevision shouldBe 0L
            localGeneration shouldBe 1L
        }
        getValue(SQUAWK).shouldBeInstanceOf<SquawkWatch>().apply {
            code shouldBe "7700"
            note shouldBe "emergency"
            isNotificationEnabled shouldBe true
            addedAt shouldBe createdAt(2)
            definitionRevision shouldBe 0L
        }
        getValue(AREA_MIN).shouldBeInstanceOf<LocationWatch>().apply {
            label shouldBe "Frankfurt"
            latitude shouldBe 50.11
            longitude shouldBe 8.68
            radiusInMeters shouldBe 3333.3f
            minAltitudeFt shouldBe 1000
            maxAltitudeFt shouldBe null
            note shouldBe "home"
            isNotificationEnabled shouldBe true
            addedAt shouldBe createdAt(3)
            definitionRevision shouldBe 4L
            localGeneration shouldBe 7L
        }
        getValue(AREA_MAX).shouldBeInstanceOf<LocationWatch>().apply {
            label shouldBe "Munich"
            latitude shouldBe 48.1
            longitude shouldBe 11.5
            radiusInMeters shouldBe 25000f
            minAltitudeFt shouldBe null
            maxAltitudeFt shouldBe 10000
            note shouldBe ""
            isNotificationEnabled shouldBe false
            addedAt shouldBe createdAt(4)
            definitionRevision shouldBe 1L
        }
    }

    @Test
    fun `a v11 user who synced upgrades without the server seeing a write`() = runBlocking<Unit> {
        upgrade(v11Rows(phase = PHASE_LIVE, states = SYNCED.map { it.stateRow() }))
        serverHolds(SYNCED)
        val migrated = db.snapshot().associateBy { it.id }
        migrated.showTheV11Values()

        sync.run("upgrade", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)
        listReads() shouldBeGreaterThan 0

        val second = fake.calls.size
        sync.run("again", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)
        listReads(second) shouldBeGreaterThan 0

        // A list revision the stored one doesn't know has the events phase read the list again
        val third = fake.calls.size
        fake.revision++
        sync.run("list revision moved") shouldBe WatchListSync.Result.Done(moreWork = false)
        listReads(third) shouldBeGreaterThan 0
        db.server.getSync(INSTALLATION)!!.apply {
            phase shouldBe PHASE_LIVE
            listRevision shouldBe fake.revision
        }

        serverSawNoWrite()
        everyWatchSynced(SERVER_IDS)
        db.snapshot().associateBy { it.id } shouldBe migrated
    }

    @Test
    fun `a v11 user who synced and is in the hydrate phase is hydrated without a write`() = runBlocking<Unit> {
        upgrade(v11Rows(phase = PHASE_HYDRATE, states = SYNCED.map { it.stateRow() }))
        serverHolds(SYNCED)
        val migrated = db.snapshot().associateBy { it.id }

        sync.run("upgrade") shouldBe WatchListSync.Result.Done(moreWork = false)

        listReads() shouldBeGreaterThan 0
        db.server.getSync(INSTALLATION)!!.phase shouldBe PHASE_LIVE
        serverSawNoWrite()
        everyWatchSynced(SERVER_IDS)
        db.snapshot().associateBy { it.id } shouldBe migrated
    }

    @Test
    fun `a v11 user who synced but has no sync row is hydrated without a write`() = runBlocking<Unit> {
        upgrade(v11Rows(phase = null, states = SYNCED.map { it.stateRow() }))
        serverHolds(SYNCED)
        val migrated = db.snapshot().associateBy { it.id }

        sync.run("upgrade") shouldBe WatchListSync.Result.Done(moreWork = false)

        listReads() shouldBeGreaterThan 0
        db.server.getSync(INSTALLATION)!!.phase shouldBe PHASE_LIVE
        serverSawNoWrite()
        everyWatchSynced(SERVER_IDS)
        db.snapshot().associateBy { it.id } shouldBe migrated
    }

    @Test
    fun `pending v11 work is the only thing a v11 user's upgrade writes`() = runBlocking<Unit> {
        val synced = SYNCED.filter { it.id != AREA_MIN }
        // An upload whose answer never came, and a deletion not sent yet
        val pendingCreate = listOf(
            AREA_MIN, INSTALLATION, null, null, UPLOAD_PENDING, 7, null, null, null, null, 0, null, null, null,
            null, null, null, null, null, UPDATED,
        ).sqlRow()
        upgrade(
            v11Rows(phase = PHASE_LIVE, states = synced.map { it.stateRow() } + pendingCreate) + (
                    "INSERT INTO watch_server_tombstones (watch_id, installation_id, deleted_at) VALUES " +
                            listOf(GONE, INSTALLATION, ago(30)).sqlRow()
                    )
        )
        serverHolds(
            synced,
            extra = listOf(
                remote(GONE, "server-gone", 1, WatchDefinition(type = "hex", value = "A1B2C3"), "absent", 12),
            ),
        )
        db.server.getState(AREA_MIN)!!.ackedDefinitionRevision shouldBe null

        sync.run("upgrade", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

        mutations() shouldBe listOf(
            "DELETE" to WATCHES_PATH + GONE,
            "PUT" to WATCHES_PATH + AREA_MIN,
        )
        fake.calls.single { it.method == "PUT" }.body shouldBe
                """{"type":"location","latitude":50.11,"longitude":8.68,"radiusKm":3.333300048828125,"minAltitudeFt":1000}"""
        fake.watches.map { it.localId }.toSet() shouldBe setOf(HEX, FLIGHT, SQUAWK, AREA_MIN, AREA_MAX)
        db.server.getTombstones(INSTALLATION).shouldBeEmpty()
        everyWatchSynced()

        val second = fake.calls.size
        sync.run("again", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)
        mutations(second).shouldBeEmpty()
    }

    /** One watch as v11 stored its server state, and as the server holds it. */
    private class Synced(
        val id: WatchId,
        val serverId: String,
        val serverRevision: Int,
        /** As the server stores it: the type lowercase, the value trimmed and uppercased. */
        val definition: WatchDefinition,
        val sentGeneration: Long,
        val ackedRevision: Long,
        val presence: String,
        val eventSeq: Long,
        val lastSeenAt: Instant? = null,
        val lastSeenAircraftId: String? = null,
        val lastSeenCallsign: String? = null,
        val lastMatchSeq: Long? = null,
        val lastMatchAt: Instant? = null,
        val lastMatchAircraftIds: String? = null,
        val lastMatchTotal: Int? = null,
    ) {
        fun stateRow(): String = listOf(
            id, INSTALLATION, serverId, serverRevision, UPLOAD_SYNCED, sentGeneration, ackedRevision, "active", null,
            presence, eventSeq, lastSeenAt, lastSeenAircraftId, lastSeenCallsign, "done", lastMatchSeq, lastMatchAt,
            lastMatchAircraftIds, lastMatchTotal, UPDATED,
        ).sqlRow()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "watch_filters={0}, watch_aircraft_events={1}")
        fun capabilities(): List<Array<Any>> = listOf(false, true).flatMap { filters ->
            listOf(false, true).map { events -> arrayOf<Any>(filters, events) }
        }

        private const val DB_NAME = "watch"
        private val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
        private val CREATED: Instant = NOW.minus(Duration.ofDays(30))
        private val UPDATED: Instant = NOW.minus(Duration.ofMinutes(15))
        private const val INSTALLATION = "installation-a"

        private const val LIST_REVISION = 12L
        private const val EVENT_CURSOR = 41L
        private const val ROLLUP_CURSOR = 7L

        private const val HEX = "w-hex"
        private const val FLIGHT = "w-flight"
        private const val SQUAWK = "w-squawk"
        private const val AREA_MIN = "w-area-min"
        private const val AREA_MAX = "w-area-max"
        private const val GONE = "w-gone"

        private val READ_PATHS = setOf(LIST_PATH, EVENTS_PATH, ROLLUPS_PATH)

        private fun createdAt(index: Int): Instant = CREATED.plus(Duration.ofMinutes(index.toLong()))

        private fun ago(minutes: Long): Instant = NOW.minus(Duration.ofMinutes(minutes))

        private val SYNCED = listOf(
            Synced(
                id = HEX,
                serverId = "server-hex",
                serverRevision = 3,
                definition = WatchDefinition(type = "hex", value = "3C6444"),
                sentGeneration = 5,
                ackedRevision = 2,
                presence = "present",
                eventSeq = 41,
                lastSeenAt = ago(20),
                lastSeenAircraftId = "3c6444",
                lastSeenCallsign = "DLH4AB",
                lastMatchSeq = 41,
                lastMatchAt = ago(20),
                lastMatchAircraftIds = "3c6444",
                lastMatchTotal = 1,
            ),
            Synced(
                id = FLIGHT,
                serverId = "server-flight",
                serverRevision = 1,
                definition = WatchDefinition(type = "callsign", value = "DLH400"),
                sentGeneration = 1,
                ackedRevision = 0,
                presence = "absent",
                eventSeq = 30,
                lastSeenAt = ago(3L * 24 * 60),
                lastSeenAircraftId = "3c4b26",
                lastSeenCallsign = "DLH400",
            ),
            Synced(
                id = SQUAWK,
                serverId = "server-squawk",
                serverRevision = 1,
                definition = WatchDefinition(type = "squawk", value = "7700"),
                sentGeneration = 0,
                ackedRevision = 0,
                presence = "absent",
                eventSeq = 0,
            ),
            Synced(
                id = AREA_MIN,
                serverId = "server-area-min",
                serverRevision = 5,
                definition = WatchDefinition(
                    type = "location",
                    latitude = 50.11,
                    longitude = 8.68,
                    radiusKm = 3.333300048828125,
                    minAltitudeFt = 1000,
                ),
                sentGeneration = 7,
                ackedRevision = 4,
                presence = "present",
                eventSeq = 39,
                lastSeenAt = ago(60),
                lastSeenAircraftId = "4b1805",
                lastSeenCallsign = "SWR12",
                lastMatchSeq = 39,
                lastMatchAt = ago(60),
                lastMatchAircraftIds = "4b1805,3c6444",
                lastMatchTotal = 2,
            ),
            Synced(
                id = AREA_MAX,
                serverId = "server-area-max",
                serverRevision = 2,
                definition = WatchDefinition(
                    type = "location",
                    latitude = 48.1,
                    longitude = 11.5,
                    radiusKm = 25.0,
                    maxAltitudeFt = 10000,
                ),
                sentGeneration = 2,
                ackedRevision = 1,
                presence = "absent",
                eventSeq = 35,
                lastSeenAt = ago(2L * 24 * 60),
                lastSeenAircraftId = "3c65a3",
                lastSeenCallsign = "DLH4AB",
            ),
        )

        private val SERVER_IDS = SYNCED.associate { it.id to (it.serverId to it.serverRevision.toLong()) }

        private fun Any?.sql(): String = when (this) {
            null -> "NULL"
            is String -> "'$this'"
            is Instant -> toEpochMilli().toString()
            else -> toString()
        }

        private fun List<Any?>.sqlRow(): String = joinToString(", ", prefix = "(", postfix = ")") { it.sql() }

        /** The rows of a v11 user's file; without a [phase] there is no sync row. */
        private fun v11Rows(phase: String?, states: List<String>): List<String> = listOfNotNull(
            "INSERT INTO watch_base (id, created_at, type, notification_enabled, user_note, location_latitude, " +
                    "location_longitude, location_radius, location_min_altitude_ft, location_max_altitude_ft, " +
                    "definition_revision, local_generation) VALUES " +
                    "('$HEX', ${createdAt(0).sql()}, 'aircraft', 1, 'Lufthansa', NULL, NULL, NULL, NULL, NULL, 2, 5), " +
                    "('$FLIGHT', ${createdAt(1).sql()}, 'flight', 0, '', NULL, NULL, NULL, NULL, NULL, 0, 1), " +
                    "('$SQUAWK', ${createdAt(2).sql()}, 'squawk', 1, 'emergency', NULL, NULL, NULL, NULL, NULL, 0, 0), " +
                    // Room bound the Float radius widened: 3333.3f is 3333.300048828125
                    "('$AREA_MIN', ${createdAt(3).sql()}, 'location', 1, 'home', 50.11, 8.68, 3333.300048828125, " +
                    "1000, NULL, 4, 7), " +
                    "('$AREA_MAX', ${createdAt(4).sql()}, 'location', 0, '', 48.1, 11.5, 25000.0, NULL, 10000, 1, 2)",
            "INSERT INTO watch_aircraft (id, hex_code, last_registration) VALUES ('$HEX', '3C6444', 'D-AIHA')",
            "INSERT INTO watch_flight (id, callsign) VALUES ('$FLIGHT', 'dlh400 ')",
            "INSERT INTO watch_squawk (id, code) VALUES ('$SQUAWK', '7700')",
            "INSERT INTO watch_location (id, label) VALUES ('$AREA_MIN', 'Frankfurt'), ('$AREA_MAX', 'Munich')",
            "INSERT INTO watch_server_state (watch_id, installation_id, server_watch_id, server_revision, upload_state, " +
                    "sent_generation, acked_definition_revision, status, pause_reason, presence, event_seq, " +
                    "last_seen_at, last_seen_aircraft_id, last_seen_callsign, backfill, last_match_seq, last_match_at, " +
                    "last_match_aircraft_ids, last_match_total, updated_at) VALUES " + states.joinToString(", "),
            phase?.let {
                "INSERT INTO watch_server_sync (installation_id, list_revision, list_state, event_cursor, rollup_cursor, " +
                        "phase, last_poll_at, uploads_not_before, events_not_before, rollups_not_before, poll_run_id, " +
                        "poll_run_individual, updated_at) VALUES " +
                        listOf(
                            INSTALLATION, LIST_REVISION, "active", EVENT_CURSOR, ROLLUP_CURSOR, it, UPDATED, null, null,
                            null, null, 0, UPDATED,
                        ).sqlRow()
            },
            "INSERT INTO watch_server_rollups (server_watch_id, revision, hour, source, watch_id, installation_id, seq, " +
                    "evaluation_basis, aircraft_count, coverage, covered_minutes, is_final, last_seen_at, " +
                    "last_seen_aircraft_id, last_seen_callsign) VALUES " +
                    listOf(
                        "server-hex", 3, ago(120), "live", HEX, INSTALLATION, 6, "recent_messages", 1, "full", 60, 1,
                        null, null, null,
                    ).sqlRow() + ", " +
                    listOf(
                        "server-area-min", 5, ago(60), "live", AREA_MIN, INSTALLATION, 7, "recent_messages", 2,
                        "partial", 30, 0, ago(60), "4b1805", "SWR12",
                    ).sqlRow(),
            "INSERT INTO watch_notification_outbox (id, installation_id, kind, watch_id, event_seq, aircraft_ids, " +
                    "total_matching, observed_at, callsign, summary_count, summary_watch_ids, created_at, aircraft) " +
                    "VALUES " +
                    listOf(
                        "event:41", INSTALLATION, "individual", HEX, 41, "3c6444", 1, ago(20), "DLH4AB", 0, null,
                        ago(19), null,
                    ).sqlRow(),
        )

        private const val V11_IDENTITY_HASH = "d22fa2a848eaaf4486ac247fd02c0156"

        private const val CREATE_ROOM_MASTER =
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"

        /** As Room created it, copied from schemas/.../WatchRoomDb/11.json. */
        private val V11_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `watch_base` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `type` TEXT NOT NULL, `notification_enabled` INTEGER NOT NULL, `user_note` TEXT NOT NULL, `location_latitude` REAL, `location_longitude` REAL, `location_radius` REAL, `location_min_altitude_ft` INTEGER, `location_max_altitude_ft` INTEGER, `definition_revision` INTEGER NOT NULL DEFAULT 0, `local_generation` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_flight` (`id` TEXT NOT NULL, `callsign` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_squawk` (`id` TEXT NOT NULL, `code` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_aircraft` (`id` TEXT NOT NULL, `hex_code` TEXT NOT NULL, `last_registration` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_location` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`id`) REFERENCES `watch_base`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `watch_server_state` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `server_watch_id` TEXT, `server_revision` INTEGER, `upload_state` TEXT NOT NULL, `sent_generation` INTEGER, `acked_definition_revision` INTEGER, `status` TEXT, `pause_reason` TEXT, `presence` TEXT, `event_seq` INTEGER NOT NULL DEFAULT 0, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, `backfill` TEXT, `last_match_seq` INTEGER, `last_match_at` INTEGER, `last_match_aircraft_ids` TEXT, `last_match_total` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_tombstones` (`watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, PRIMARY KEY(`watch_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_sync` (`installation_id` TEXT NOT NULL, `list_revision` INTEGER, `list_state` TEXT, `event_cursor` INTEGER, `rollup_cursor` INTEGER, `phase` TEXT NOT NULL, `last_poll_at` INTEGER, `uploads_not_before` INTEGER, `events_not_before` INTEGER, `rollups_not_before` INTEGER, `poll_run_id` TEXT, `poll_run_individual` INTEGER NOT NULL DEFAULT 0, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`installation_id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_events` (`seq` INTEGER NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `observed_at` INTEGER NOT NULL, `server_watch_id` TEXT, `watch_id` TEXT, `revision` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `gap_from` INTEGER, `gap_until` INTEGER, `received_at` INTEGER NOT NULL, PRIMARY KEY(`seq`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_observed_at` ON `watch_server_events` (`observed_at`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_events_server_watch_id_revision` ON `watch_server_events` (`server_watch_id`, `revision`)",
            "CREATE TABLE IF NOT EXISTS `watch_notification_outbox` (`id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `watch_id` TEXT, `event_seq` INTEGER, `aircraft_ids` TEXT, `total_matching` INTEGER, `observed_at` INTEGER, `callsign` TEXT, `summary_count` INTEGER NOT NULL DEFAULT 0, `summary_watch_ids` TEXT, `created_at` INTEGER NOT NULL, `aircraft` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `watch_server_rollups` (`server_watch_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `hour` INTEGER NOT NULL, `source` TEXT NOT NULL, `watch_id` TEXT NOT NULL, `installation_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, `evaluation_basis` TEXT NOT NULL, `aircraft_count` INTEGER NOT NULL, `coverage` TEXT NOT NULL, `covered_minutes` INTEGER, `is_final` INTEGER NOT NULL, `last_seen_at` INTEGER, `last_seen_aircraft_id` TEXT, `last_seen_callsign` TEXT, PRIMARY KEY(`server_watch_id`, `revision`, `hour`, `source`))",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_watch_id_hour` ON `watch_server_rollups` (`watch_id`, `hour`)",
            "CREATE INDEX IF NOT EXISTS `index_watch_server_rollups_hour` ON `watch_server_rollups` (`hour`)",
        )
    }
}

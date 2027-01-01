package eu.darken.apl.watch.core.server

import androidx.room.Room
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
import eu.darken.apl.server.api.SelectionRequest
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.WatchListBreadth
import eu.darken.apl.server.api.WatchListWatch
import eu.darken.apl.server.api.WatchUpsertRequest
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.WatchRoomDb
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.EVENTS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.ROLLUPS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.SELECTION_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.types.Watch
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.filterWatchRow
import java.time.Duration
import java.time.Instant

/** The setup of WatchListSyncTest, shared by the sync test classes that need a real database and the fake server. */
internal abstract class SyncTestHarness {

    protected val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    protected val json = ServerModule.serverJson()
    private val monotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }
    protected val serverClock = ServerClock(monotonicClock).apply { noteServerTime(NOW.toEpochMilli()) }

    protected lateinit var db: WatchDatabase
    protected lateinit var mockWebServer: MockWebServer
    protected lateinit var fake: FakeWatchListServer
    protected lateinit var sync: WatchListSync
    private lateinit var endpoint: ServerEndpoint
    private val compatStore = TestCompatibilityStore()

    protected val sessionManager = mockk<SessionManager>()
    protected val accessRepo = mockk<AccessRepo>(relaxed = true)
    protected val accessState = MutableStateFlow<AccessState?>(null)

    protected val alerts = mockk<WatchServerAlerts>(relaxed = true)
    private val syncLevel = MutableStateFlow(BackgroundSyncLevel.BALANCED)
    private val backgroundSync = mockk<BackgroundSync>()
    private val backfillFollowUp = mockk<WatchBackfillFollowUp>()

    @Before
    fun harnessSetup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)

        fake = FakeWatchListServer(json, NOW)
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

        every { accessRepo.state } returns accessState
        accessState.value = access()
        coEvery { sessionManager.authedAs<Any?>(any()) } coAnswers {
            firstArg<suspend (String, String) -> Any?>().invoke(INSTALLATION_A, "token")
        }
        every { backgroundSync.level } returns syncLevel
        coEvery { backfillFollowUp.isOpen(any()) } returns false

        sync = newSync()
    }

    /** Another instance on the same database and server, as after a process restart. */
    protected fun newSync() = WatchListSync(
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

    @After
    fun harnessTeardown() {
        mockWebServer.shutdown()
        context.deleteDatabase("watch")
        compatStore.close()
    }

    protected fun access(
        filters: Boolean = false,
        aircraftEvents: Boolean = false,
        fetchedAt: Instant = NOW,
        tier: AccessState.Tier = AccessState.Tier.FEEDER,
        watchTypes: List<String> = PRO_WATCH_TYPES,
    ) = AccessState(
        installationId = INSTALLATION_A,
        fetchedAt = fetchedAt,
        tier = tier,
        restricted = false,
        allowanceScope = "principal",
        limits = TierPolicy(
            viewingIntervalSeconds = 5,
            viewingBurst = 3,
            viewingPerDay = 25_000,
            searchesPerDay = 25,
            watchesPerDay = 1000,
            maxRadiusNm = 25,
            maxLocationWatchRadiusKm = 250,
            watchTypes = watchTypes,
            maxActiveWatches = 10,
            maxStoredWatches = 50,
        ),
        usage = Usage(
            resetsAt = NOW.plus(Duration.ofHours(12)).toEpochMilli(),
            viewing = Allowance(25_000, 0, 0, 25_000),
            search = Allowance(25, 0, 0, 25),
            watch = Allowance(1000, 0, 0, 1000),
        ),
        installationRequests = RequestLimits(RequestRate(1.0, 3), RequestRate(1.0, 3), RequestRate(1.0, 3), 3),
        aircraftOperations = listOfNotNull(
            AccessState.OPERATION_WATCHLIST,
            AccessState.OPERATION_WATCH_FILTERS.takeIf { filters },
            AccessState.OPERATION_WATCH_AIRCRAFT_EVENTS.takeIf { aircraftEvents },
        ),
    )

    protected fun upserts(from: Int = 0): List<Pair<String, WatchUpsertRequest>> = fake.calls.drop(from)
        .filter { it.method == "PUT" && it.path.startsWith(WATCHES_PATH) }
        .map { it.path.removePrefix(WATCHES_PATH) to json.decodeFromString<WatchUpsertRequest>(it.body) }

    /** Path and raw body of every upsert, as the server reads them. */
    protected fun rawUpserts(from: Int = 0): List<Pair<String, String>> = fake.calls.drop(from)
        .filter { it.method == "PUT" && it.path.startsWith(WATCHES_PATH) }
        .map { it.path.removePrefix(WATCHES_PATH) to it.body }

    /** Every request except the event and rollup polls. */
    protected fun requests(from: Int = 0): List<Pair<String, String>> = fake.calls.drop(from)
        .filterNot { it.path.startsWith(EVENTS_PATH) || it.path.startsWith(ROLLUPS_PATH) }
        .map { it.method to it.path }

    /** Every PUT and DELETE, selections included. */
    protected fun mutations(from: Int = 0): List<Pair<String, String>> = fake.calls.drop(from)
        .filter { it.method != "GET" }
        .map { it.method to it.path }

    protected fun selections(from: Int = 0): List<SelectionRequest> = fake.calls.drop(from)
        .filter { it.method == "PUT" && it.path == SELECTION_PATH }
        .map { json.decodeFromString<SelectionRequest>(it.body) }

    /** Waits out the millisecond the watch was created in, watches created within one would tie in creation order. */
    protected suspend fun <W : Watch> created(create: suspend () -> W): W {
        val watch = create()
        while (Instant.now().toEpochMilli() <= watch.addedAt.toEpochMilli()) Thread.sleep(1)
        return watch
    }

    protected fun remoteOf(id: WatchId): WatchListWatch = fake.watches.single { it.localId == id }

    protected fun replaceRemote(localId: String, change: (WatchListWatch) -> WatchListWatch) {
        val index = fake.watches.indexOfFirst { it.localId == localId }
        fake.watches[index] = change(fake.watches[index])
    }

    protected suspend fun filterWatchOf(filter: String): Watch =
        created { db.importing { insert(filterWatchRow(filter = filter)) } }

    /** Stands in for an editor of filter watches, which the app doesn't have yet. */
    protected suspend fun editFilter(id: WatchId, filter: String) {
        val other = Room.databaseBuilder(context, WatchRoomDb::class.java, "watch").build()
        try {
            other.watches().updateFilter(id, filter, WatchFilterCodec.FORMAT_VERSION)
            other.watches().startNewDefinition(id)
        } finally {
            other.close()
        }
    }

    protected fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    protected fun aircraftEventsOn(fetchedAt: Instant = NOW) {
        accessState.value = access(aircraftEvents = true, fetchedAt = fetchedAt)
        fake.aircraftEventsOn = true
    }

    companion object {
        val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
        const val INSTALLATION_A = "installation-a"

        val PRO_WATCH_TYPES = listOf("hex", "callsign", "squawk", "location")

        const val MATCHED_SETTINGS = """{"aircraftEvents":["matched"]}"""
        val MATCHED = WatchAlertSettings(setOf(WatchAlertSettings.AircraftEvent.MATCHED))

        const val SQUAWKS = """{"squawk":["7600","7700"]}"""
        const val SQUAWK_AREA = """{"squawk":["7700"],"area":{"latitude":50.0,"longitude":8.5,"radiusKm":5.0}}"""

        val CANDIDATES_BREADTH =
            WatchListBreadth(state = "too_broad", cause = "candidates", candidates = 1234, candidateLimit = 1000)
    }
}

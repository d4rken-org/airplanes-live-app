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
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.WatchEventAircraft
import eu.darken.apl.server.api.WatchListBreadth
import eu.darken.apl.server.api.WatchListWatch
import eu.darken.apl.server.api.WatchUpsertRequest
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.alerts.WatchAlertAircraft
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.WatchRoomDb
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchServerRollupEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerSyncEntity
import eu.darken.apl.watch.core.db.server.WatchServerTombstoneEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.EVENTS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.NO_SETTINGS
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.ROLLUPS_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.SELECTION_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow
import java.io.IOException
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchListSyncTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val json = ServerModule.serverJson()
    private val monotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }
    private val serverClock = ServerClock(monotonicClock).apply { noteServerTime(NOW.toEpochMilli()) }

    private lateinit var db: WatchDatabase
    private lateinit var mockWebServer: MockWebServer
    private lateinit var fake: FakeWatchListServer
    private lateinit var sync: WatchListSync
    private val compatStore = TestCompatibilityStore()

    private val sessionManager = mockk<SessionManager>()
    private val accessRepo = mockk<AccessRepo>(relaxed = true)
    private val accessState = MutableStateFlow<AccessState?>(null)

    private val alerts = mockk<WatchServerAlerts>(relaxed = true)
    private val syncLevel = MutableStateFlow(BackgroundSyncLevel.BALANCED)
    private val backgroundSync = mockk<BackgroundSync>()

    /** Whether the follow-up period for pending backfills is still open. */
    private var periodOpen = false
    private val backfillFollowUp = mockk<WatchBackfillFollowUp>()

    private var authCalls = 0

    /** The installation the session yields on the n-th authed call of a run, counting from 1. */
    private var identity: (call: Int) -> String = { INSTALLATION_A }

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)

        fake = FakeWatchListServer(json, NOW)
        mockWebServer = MockWebServer().apply {
            dispatcher = fake
            start()
        }
        val endpoint = ServerEndpoint(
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
            authCalls++
            firstArg<suspend (String, String) -> Any?>().invoke(identity(authCalls), "token")
        }
        every { backgroundSync.level } returns syncLevel
        coEvery { backfillFollowUp.isOpen(any()) } answers { periodOpen }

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

    @After
    fun teardown() {
        mockWebServer.shutdown()
        context.deleteDatabase("watch")
        compatStore.close()
    }

    private fun access(
        installationId: String = INSTALLATION_A,
        watchList: Boolean = true,
        maxActive: Int? = 10,
        maxStored: Int? = 50,
        filters: Boolean = false,
        aircraftEvents: Boolean = false,
        fetchedAt: Instant = NOW,
    ) = AccessState(
        installationId = installationId,
        fetchedAt = fetchedAt,
        tier = AccessState.Tier.FEEDER,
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
            watchTypes = listOf("hex", "callsign", "squawk", "location"),
            maxActiveWatches = maxActive,
            maxStoredWatches = maxStored,
        ),
        usage = Usage(
            resetsAt = NOW.plus(Duration.ofHours(12)).toEpochMilli(),
            viewing = Allowance(25_000, 0, 0, 25_000),
            search = Allowance(25, 0, 0, 25),
            watch = Allowance(1000, 0, 0, 1000),
        ),
        installationRequests = RequestLimits(RequestRate(1.0, 3), RequestRate(1.0, 3), RequestRate(1.0, 3), 3),
        aircraftOperations = listOfNotNull(
            AccessState.OPERATION_WATCHLIST.takeIf { watchList },
            AccessState.OPERATION_WATCH_FILTERS.takeIf { filters },
            AccessState.OPERATION_WATCH_AIRCRAFT_EVENTS.takeIf { aircraftEvents },
        ),
    )

    private fun upserts(): List<Pair<String, WatchUpsertRequest>> = fake.calls
        .filter { it.method == "PUT" && it.path.startsWith(WATCHES_PATH) }
        .map { it.path.removePrefix(WATCHES_PATH) to json.decodeFromString<WatchUpsertRequest>(it.body) }

    /** Every request except the event and rollup polls, see [eventPolls] and [rollupPolls]. */
    private fun requests(from: Int = 0) = fake.calls.drop(from)
        .filterNot { it.path.startsWith(EVENTS_PATH) || it.path.startsWith(ROLLUPS_PATH) }
        .map { it.method to it.path }

    /** The `after` of each event poll. */
    private fun eventPolls(from: Int = 0) = fake.calls.drop(from)
        .filter { it.path.startsWith(EVENTS_PATH) }
        .map { "http://fake${it.path}".toHttpUrl().queryParameter("after")!!.toLong() }

    /** The `after` of each rollup poll. */
    private fun rollupPolls(from: Int = 0) = fake.calls.drop(from)
        .filter { it.path.startsWith(ROLLUPS_PATH) }
        .map { "http://fake${it.path}".toHttpUrl().queryParameter("after")!!.toLong() }

    private suspend fun syncState() = db.server.getSync(INSTALLATION_A)!!

    private suspend fun storedRollups() = db.server.allRollupsSince(Instant.EPOCH).first()

    /** Waits out the millisecond the watch was created in, watches created within one would tie in creation order. */
    private suspend fun <W : Watch> created(create: suspend () -> W): W {
        val watch = create()
        while (Instant.now().toEpochMilli() <= watch.addedAt.toEpochMilli()) Thread.sleep(1)
        return watch
    }

    private fun hexes(count: Int) = Array(count) { "3C65%02X".format(it) }

    /** Creates aircraft watches with alerts on and brings them onto the server, polled up to the newest event. */
    private suspend fun synced(vararg hexes: String, notify: Boolean = true): List<Watch> {
        val watches = hexes.map { hex ->
            val watch = created { db.createAircraft(hex, "") }
            if (notify) db.updateNotification(watch.id, true)
            watch.id
        }
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        val local = localWatches()
        return watches.map { local.getValue(it) }
    }

    private fun remoteOf(watch: Watch) = fake.watches.single { it.localId == watch.id }

    private suspend fun localWatches() = db.serverTransaction { watches() }.associateBy { it.id }

    private fun rollup(watchId: String, serverWatchId: String) = WatchServerRollupEntity(
        serverWatchId = serverWatchId,
        revision = 1,
        hour = NOW.minus(Duration.ofHours(2)),
        source = "live",
        watchId = watchId,
        installationId = INSTALLATION_A,
        seq = 1,
        evaluationBasis = "recent_messages",
        aircraftCount = 1,
        coverage = "full",
        isFinal = true,
    )

    @Test
    fun `a baseline only comes from what the server knew about the current definition`() = runBlocking<Unit> {
        val kept = created { db.createAircraft("3C65A3", "") }
        val moved = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        db.updateLocation(moved.id, 51.0, 9.0, 5_000f, null, null, "Home")
        val unknown = created { db.createSquawk("7700", "") }
        db.server.upsertSync(
            WatchServerSyncEntity(
                installationId = INSTALLATION_A,
                listRevision = 5,
                eventCursor = 7,
                phase = WatchServerSyncEntity.PHASE_HYDRATE,
                updatedAt = NOW,
            )
        )
        listOf(kept.id to "absent", moved.id to "absent", unknown.id to "unknown").forEachIndexed { index, (id, presence) ->
            db.server.upsertState(
                WatchServerStateEntity(
                    watchId = id,
                    installationId = INSTALLATION_A,
                    serverWatchId = "expired-$index",
                    serverRevision = 1,
                    uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                    // The moved watch's presence is of the definition before the move
                    ackedDefinitionRevision = 0,
                    presence = presence,
                    updatedAt = NOW,
                )
            )
        }
        fake.state = "expired"

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first to it.second.baseline } shouldBe
                listOf(kept.id to "absent", moved.id to null, unknown.id to null)
    }

    @Test
    fun `the first sync uploads every watch in creation order without a baseline and sends no selection`() = runBlocking<Unit> {
        val aircraft = created { db.createAircraft("3C65A3", "") }
        val flight = created { db.createFlight("DLH123", "") }
        val squawk = created { db.createSquawk("7700", "") }
        fake.cursor = 42

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        // A create answers only for itself, the events page has the list read again
        requests() shouldBe listOf(
            "GET" to LIST_PATH,
            "PUT" to WATCHES_PATH + aircraft.id,
            "PUT" to WATCHES_PATH + flight.id,
            "PUT" to WATCHES_PATH + squawk.id,
            "GET" to LIST_PATH,
        )
        // Without the server's word nothing is known about what a new watch matches
        upserts().map { it.second.baseline } shouldBe listOf(null, null, null)
        upserts().forEach { (_, body) -> body.expectedWatchRevision shouldBe null }
        fake.calls.filter { it.method == "PUT" }.forEach { call ->
            call.body.contains("enabled") shouldBe false
            call.body.contains("priority") shouldBe false
        }
        upserts()[0].second.apply {
            type shouldBe "hex"
            value shouldBe "3C65A3"
        }

        db.server.getAllStates().apply {
            size shouldBe 3
            forEach {
                it.installationId shouldBe INSTALLATION_A
                it.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                it.ackedDefinitionRevision shouldBe 0L
                it.serverWatchId shouldBe fake.watches.single { remote -> remote.localId == it.watchId }.watchId
            }
        }
        db.server.getSync(INSTALLATION_A)!!.apply {
            phase shouldBe WatchServerSyncEntity.PHASE_LIVE
            eventCursor shouldBe 42L
            listRevision shouldBe fake.revision
        }
    }

    @Test
    fun `watches past the active limit are uploaded in creation order and taken as paused from the server`() =
        runBlocking<Unit> {
            val watches = hexes(12).map { hex -> created { db.createAircraft(hex, "") } }

            sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests() shouldBe listOf("GET" to LIST_PATH) +
                    watches.map { "PUT" to WATCHES_PATH + it.id } +
                    listOf("GET" to LIST_PATH)
            syncState().phase shouldBe WatchServerSyncEntity.PHASE_LIVE
            val states = db.server.getAllStates().associateBy { it.watchId }
            // (status, pauseReason) per watch, in creation order
            watches.map { states.getValue(it.id).run { status to pauseReason } } shouldBe
                    List(10) { "active" to null } + List(2) { "paused" to "over_limit" }
        }

    @Test
    fun `a lower active limit is taken from the server without changing the local watches`() = runBlocking<Unit> {
        accessState.value = access(maxActive = 50)
        fake.maxActive = 50
        val watches = synced(*hexes(12))
        db.server.getAllStates().map { it.status }.distinct() shouldBe listOf("active")
        val local = localWatches()

        accessState.value = access(maxActive = 10)
        fake.maxActive = 10
        val before = fake.calls.size

        sync.run("downgrade") shouldBe WatchListSync.Result.Done(moreWork = false)

        // The server's pauses raised the list revision the events page names
        requests(before) shouldBe listOf("GET" to LIST_PATH)
        localWatches() shouldBe local
        val states = db.server.getAllStates().associateBy { it.watchId }
        watches.map { states.getValue(it.id).run { status to pauseReason } } shouldBe
                List(10) { "active" to null } + List(2) { "paused" to "over_limit" }
    }

    @Test
    fun `deleting an active watch takes the one the server promoted`() = runBlocking<Unit> {
        val watches = synced(*hexes(11))
        db.server.getState(watches[10].id)!!.pauseReason shouldBe "over_limit"

        db.deleteWatch(watches[0].id)
        sync.run("delete") shouldBe WatchListSync.Result.Done(moreWork = false)

        fake.watches.none { it.localId == watches[0].id } shouldBe true
        db.server.getState(watches[10].id)!!.apply {
            status shouldBe "active"
            pauseReason shouldBe null
        }
    }

    @Test
    fun `a create after a delete in the same run still takes the watch the delete promoted`() = runBlocking<Unit> {
        val watches = synced(*hexes(11))
        db.deleteWatch(watches[0].id)
        val added = db.createAircraft("3C65FF", "")
        val before = fake.calls.size

        sync.run("delete and create") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(before) shouldBe listOf(
            "DELETE" to WATCHES_PATH + watches[0].id,
            "PUT" to WATCHES_PATH + added.id,
            "GET" to LIST_PATH,
        )
        db.server.getState(watches[10].id)!!.apply {
            status shouldBe "active"
            pauseReason shouldBe null
        }
        db.server.getState(added.id)!!.apply {
            status shouldBe "paused"
            pauseReason shouldBe "over_limit"
        }
    }

    @Test
    fun `an edit that frees an active slot takes the watch the server promoted`() = runBlocking<Unit> {
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        val watches = synced(*hexes(10))
        db.server.getState(watches[9].id)!!.pauseReason shouldBe "over_limit"

        // Wider than the tier's areas take a slot for
        db.updateLocation(area.id, 50.0, 8.5, 300_000f, null, null, "Home")
        sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().last().apply {
            first shouldBe area.id
            second.expectedWatchRevision shouldBe 1
        }
        db.server.getState(area.id)!!.apply {
            status shouldBe "paused"
            pauseReason shouldBe "tier"
        }
        db.server.getState(watches[9].id)!!.apply {
            status shouldBe "active"
            pauseReason shouldBe null
        }
    }

    @Test
    fun `an edit the server refuses as invalid has its server copy deleted until the watch changes again`() =
        runBlocking<Unit> {
            val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
            val watches = synced(*hexes(10))
            val held = remoteOf(area)
            fake.intercept = { call ->
                val refused = call.method == "PUT" && call.path == WATCHES_PATH + area.id &&
                        (json.decodeFromString<WatchUpsertRequest>(call.body).latitude ?: 0.0) > 90.0
                if (refused) problem(400, "invalid_request") else null
            }

            db.updateLocation(area.id, 95.0, 8.5, 5_000f, null, null, "Home")
            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = true)

            db.server.getTombstones(INSTALLATION_A).map { it.watchId } shouldBe listOf(area.id)
            db.server.getState(area.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }

            val before = fake.calls.size
            sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

            // Unchanged, the refused definition is not sent again
            requests(before) shouldBe listOf(
                "DELETE" to WATCHES_PATH + area.id,
                "GET" to LIST_PATH,
            )
            fake.watches.none { it.localId == area.id } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            db.server.getState(area.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }
            db.server.getState(watches[9].id)!!.apply {
                status shouldBe "active"
                pauseReason shouldBe null
            }

            db.updateLocation(area.id, 51.0, 8.5, 5_000f, null, null, "Home")
            sync.run("corrected") shouldBe WatchListSync.Result.Done(moreWork = false)

            upserts().last().apply {
                first shouldBe area.id
                second.latitude shouldBe 51.0
                second.expectedWatchRevision shouldBe null
            }
            val recreated = remoteOf(area)
            recreated.watchId shouldNotBe held.watchId
            db.server.getState(area.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe recreated.watchId
                // Created again, it comes after the others
                status shouldBe "paused"
                pauseReason shouldBe "over_limit"
            }
        }

    @Test
    fun `a periodic run that reads the list keeps a refused edit unmapped until its copy is deleted`() =
        runBlocking<Unit> {
            val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
            synced(*hexes(10))
            fake.intercept = { call ->
                val refused = call.method == "PUT" && call.path == WATCHES_PATH + area.id &&
                        (json.decodeFromString<WatchUpsertRequest>(call.body).latitude ?: 0.0) > 90.0
                if (refused) problem(400, "invalid_request") else null
            }

            db.updateLocation(area.id, 95.0, 8.5, 5_000f, null, null, "Home")
            sync.run("refused", periodic = true)

            val refusedAt = fake.calls.indexOfLast { it.method == "PUT" && it.path == WATCHES_PATH + area.id }
            requests(refusedAt + 1) shouldContain ("GET" to LIST_PATH)
            db.server.getTombstones(INSTALLATION_A).map { it.watchId } shouldBe listOf(area.id)
            db.server.getState(area.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }

            sync.run("next")

            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.none { it.localId == area.id } shouldBe true
            db.server.getState(area.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
                serverWatchId shouldBe null
                serverRevision shouldBe null
            }
        }

    @Test
    fun `a list reread after another edit in the same run keeps a refused edit unmapped`() = runBlocking<Unit> {
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        // Only an area has a definition that can be edited, aircraft watches change only their note
        val other = created { db.createLocation(48.0, 11.5, 5_000f, null, null, "Work", "") }
        synced(*hexes(10))
        fake.intercept = { call ->
            val refused = call.method == "PUT" && call.path == WATCHES_PATH + area.id &&
                    (json.decodeFromString<WatchUpsertRequest>(call.body).latitude ?: 0.0) > 90.0
            if (refused) problem(400, "invalid_request") else null
        }

        db.updateLocation(area.id, 95.0, 8.5, 5_000f, null, null, "Home")
        db.updateLocation(other.id, 49.0, 11.5, 5_000f, null, null, "Work")
        sync.run("refused")

        // The other edit went through
        remoteOf(other).latitude shouldBe 49.0
        val lastPut = fake.calls.indexOfLast { it.method == "PUT" }
        requests(lastPut + 1) shouldContain ("GET" to LIST_PATH)
        db.server.getTombstones(INSTALLATION_A).map { it.watchId } shouldBe listOf(area.id)
        db.server.getState(area.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
            serverWatchId shouldBe null
            serverRevision shouldBe null
        }
    }

    @Test
    fun `a watch the server refuses as invalid is left out and the others go on`() = runBlocking<Unit> {
        val first = created { db.createAircraft("3C65A3", "") }
        val second = created { db.createAircraft("3C65A4", "") }
        val third = created { db.createAircraft("3C65A5", "") }
        fake.intercept = { call ->
            if (call.method == "PUT" && call.path == WATCHES_PATH + second.id) problem(400, "invalid_request") else null
        }

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(first.id, second.id, third.id)
        db.server.getState(second.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_REJECTED_INVALID
        db.server.getState(first.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        db.server.getState(third.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        fake.watches.map { it.localId } shouldBe listOf(first.id, third.id)

        // Unchanged, it is not sent again
        val before = fake.calls.size
        sync.run("again") shouldBe WatchListSync.Result.Done(moreWork = false)
        requests(before).shouldBeEmpty()
    }

    @Test
    fun `a watch refused for an outdated app stays pending and is not sent again until the app is served`() =
        runBlocking<Unit> {
            val watch = db.createAircraft("3C65A3", "")
            fake.intercept = { call ->
                if (call.method == "PUT" && call.path == WATCHES_PATH + watch.id) {
                    problem(403, ServerCodes.APP_UPDATE_REQUIRED)
                } else {
                    null
                }
            }

            shouldThrow<ServerApiException> { sync.run("first") }.code shouldBe ServerCodes.APP_UPDATE_REQUIRED

            upserts().map { it.first } shouldBe listOf(watch.id)
            db.server.getState(watch.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_PENDING
            fake.watches.shouldBeEmpty()

            val before = fake.calls.size
            shouldThrow<ServerApiException> { sync.run("second") }.code shouldBe ServerCodes.APP_UPDATE_REQUIRED
            fake.calls.size shouldBe before
            db.server.getState(watch.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_PENDING
        }

    @Test
    fun `a session that enrolled as a new installation starts over from scratch`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        db.server.upsertSync(
            WatchServerSyncEntity(
                installationId = INSTALLATION_A,
                listRevision = 7,
                eventCursor = 9,
                phase = WatchServerSyncEntity.PHASE_LIVE,
                updatedAt = NOW,
            )
        )
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = watch.id,
                installationId = INSTALLATION_A,
                serverWatchId = "server-of-a",
                serverRevision = 1,
                uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                ackedDefinitionRevision = 0,
                updatedAt = NOW,
            )
        )
        db.server.insertTombstones(listOf(WatchServerTombstoneEntity("deleted-under-a", INSTALLATION_A, NOW)))
        identity = { INSTALLATION_B }
        accessState.value = access(installationId = INSTALLATION_B)

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        // Nothing of A is sent as B, the tombstone of A is not B's to delete
        requests() shouldBe listOf(
            "GET" to LIST_PATH,
            "PUT" to WATCHES_PATH + watch.id,
            "GET" to LIST_PATH,
        )
        upserts().single().second.expectedWatchRevision shouldBe null
        db.server.getSync(INSTALLATION_A) shouldBe null
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        db.server.getSync(INSTALLATION_B)!!.phase shouldBe WatchServerSyncEntity.PHASE_LIVE
        db.server.getState(watch.id)!!.apply {
            installationId shouldBe INSTALLATION_B
            serverWatchId shouldBe fake.watches.single().watchId
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        }
    }

    @Test
    fun `a session that changes installation mid run aborts it and drops the server state`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        // The scope and the list are fetched as A, the first upload would go out as B
        identity = { call -> if (call <= 2) INSTALLATION_A else INSTALLATION_B }

        sync.run("test") shouldBe WatchListSync.Result.Aborted

        requests() shouldBe listOf("GET" to LIST_PATH)
        db.server.getSync(INSTALLATION_A) shouldBe null
        db.server.getAllStates().shouldBeEmpty()
    }

    @Test
    fun `an area moved while its upload is in flight is acknowledged as sent and edited on the next run`() = runBlocking<Unit> {
        val watch = db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "")
        var moved = false
        fake.intercept = { call ->
            if (call.method == "PUT" && call.path == WATCHES_PATH + watch.id && !moved) {
                moved = true
                runBlocking { db.updateLocation(watch.id, 51.0, 9.0, 5_000f, null, null, "Home") }
            }
            null
        }

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = true)

        upserts().single().second.latitude shouldBe 50.0
        fake.watches.single().apply {
            revision shouldBe 1
            latitude shouldBe 50.0
        }
        localWatches().getValue(watch.id).definitionRevision shouldBe 1L
        db.server.getState(watch.id)!!.apply {
            serverWatchId shouldBe fake.watches.single().watchId
            serverRevision shouldBe 1L
            ackedDefinitionRevision shouldNotBe 1L
        }

        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().last().second.apply {
            expectedWatchRevision shouldBe 1
            latitude shouldBe 51.0
            longitude shouldBe 9.0
            radiusKm shouldBe 5.0
            baseline shouldBe null
        }
        db.server.getState(watch.id)!!.apply {
            serverRevision shouldBe 2L
            ackedDefinitionRevision shouldBe 1L
        }
        fake.watches.single().latitude shouldBe 51.0
    }

    @Test
    fun `a change of the altitude band alone is uploaded as an edit`() = runBlocking<Unit> {
        val area = db.createLocation(50.0, 8.5, 5_000f, 1_000, 10_000, "Home", "")
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        fake.watches.single().apply {
            minAltitudeFt shouldBe 1_000
            maxAltitudeFt shouldBe 10_000
        }

        db.updateLocation(area.id, 50.0, 8.5, 5_000f, 1_000, null, "Home")
        sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().last().second.apply {
            expectedWatchRevision shouldBe 1
            minAltitudeFt shouldBe 1_000
            maxAltitudeFt shouldBe null
        }
        fake.watches.single().apply {
            revision shouldBe 2
            maxAltitudeFt shouldBe null
        }
        db.server.getState(area.id)!!.apply {
            serverRevision shouldBe 2L
            ackedDefinitionRevision shouldBe 1L
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        }
    }

    @Test
    fun `a listed area is in sync only with the same altitude band`() = runBlocking<Unit> {
        val same = created { db.createLocation(50.0, 8.5, 5_000f, 1_000, 10_000, "Home", "") }
        val other = created { db.createLocation(48.0, 11.5, 5_000f, 1_000, 10_000, "Work", "") }
        fake.seedLocation(same.id, 50.0, 8.5, 5.0, minAltitudeFt = 1_000, maxAltitudeFt = 10_000)
        fake.seedLocation(other.id, 48.0, 11.5, 5.0, minAltitudeFt = 1_000, maxAltitudeFt = null)

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(other.id)
        upserts().single().second.apply {
            expectedWatchRevision shouldBe 1
            maxAltitudeFt shouldBe 10_000
        }
        db.server.getState(same.id)!!.apply {
            serverRevision shouldBe 1L
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        }
        fake.watches.single { it.localId == other.id }.maxAltitudeFt shouldBe 10_000
    }

    @Test
    fun `a watch deleted while its create is in flight is deleted on the server by the next run`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        var deleted = false
        fake.intercept = { call ->
            if (call.method == "PUT" && call.path == WATCHES_PATH + watch.id && !deleted) {
                deleted = true
                runBlocking { db.deleteWatch(watch.id) }
            }
            null
        }

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = true)

        db.server.getTombstones(INSTALLATION_A).map { it.watchId } shouldBe listOf(watch.id)
        db.server.getState(watch.id) shouldBe null
        fake.watches.single().localId shouldBe watch.id

        val before = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        // The delete answers no list revision, the event poll's newer one has the list read again
        requests(before) shouldBe listOf(
            "DELETE" to WATCHES_PATH + watch.id,
            "GET" to LIST_PATH,
        )
        fake.watches.shouldBeEmpty()
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
    }

    @Test
    fun `an expired list registers the watches again with their last known presence`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        db.server.upsertSync(
            WatchServerSyncEntity(
                installationId = INSTALLATION_A,
                listRevision = 5,
                eventCursor = 7,
                phase = WatchServerSyncEntity.PHASE_HYDRATE,
                updatedAt = NOW,
            )
        )
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = watch.id,
                installationId = INSTALLATION_A,
                serverWatchId = "expired-1",
                serverRevision = 1,
                uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                ackedDefinitionRevision = 0,
                presence = "present",
                eventSeq = 3,
                updatedAt = NOW,
            )
        )
        db.server.upsertRollups(listOf(rollup(watch.id, "expired-1")))
        fake.state = "expired"
        fake.cursor = 2

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().single().second.apply {
            baseline shouldBe "present"
            expectedWatchRevision shouldBe null
        }
        db.server.getState(watch.id)!!.apply {
            serverWatchId shouldBe fake.watches.single().watchId
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            presence shouldBe "present"
            eventSeq shouldBe 0L
        }
        db.server.getSync(INSTALLATION_A)!!.eventCursor shouldBe 2L
        db.server.rollupsSince(watch.id, Instant.EPOCH).first().shouldBeEmpty()
    }

    @Test
    fun `a mapped watch missing from the list is registered again and loses its rollups`() = runBlocking<Unit> {
        val kept = db.createAircraft("3C65A3", "")
        val missing = db.createAircraft("3C65A4", "")
        val keptRemote = fake.seed(kept.id, "3C65A3", presence = "present")
        db.server.upsertSync(
            WatchServerSyncEntity(
                installationId = INSTALLATION_A,
                listRevision = 5,
                eventCursor = 7,
                phase = WatchServerSyncEntity.PHASE_HYDRATE,
                updatedAt = NOW,
            )
        )
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = kept.id,
                installationId = INSTALLATION_A,
                serverWatchId = keptRemote.watchId,
                serverRevision = 1,
                uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                ackedDefinitionRevision = 0,
                presence = "present",
                updatedAt = NOW,
            )
        )
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = missing.id,
                installationId = INSTALLATION_A,
                serverWatchId = "gone-1",
                serverRevision = 2,
                uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                ackedDefinitionRevision = 0,
                presence = "absent",
                updatedAt = NOW,
            )
        )
        db.server.upsertRollups(listOf(rollup(kept.id, keptRemote.watchId), rollup(missing.id, "gone-1")))

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(missing.id)
        upserts().single().second.baseline shouldBe "absent"
        db.server.getState(missing.id)!!.serverWatchId shouldBe fake.watches.single { it.localId == missing.id }.watchId
        db.server.rollupsSince(missing.id, Instant.EPOCH).first().shouldBeEmpty()
        db.server.rollupsSince(kept.id, Instant.EPOCH).first().size shouldBe 1
        // The event cursor from before the hydration is kept
        db.server.getSync(INSTALLATION_A)!!.eventCursor shouldBe 7L
    }

    @Test
    fun `an unavailable watch list holds uploads back until its retry hint`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        fake.intercept = { call ->
            if (call.method == "PUT" && call.path == WATCHES_PATH + watch.id) {
                problem(503, "watchlist_unavailable", retryAfterHeader = "3600")
            } else {
                null
            }
        }
        val until = NOW.plus(Duration.ofHours(1))

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false, resumeAt = until)

        db.server.getSync(INSTALLATION_A)!!.uploadsNotBefore shouldBe until

        val before = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false, resumeAt = until)
        requests(before).shouldBeEmpty()
    }

    @Test
    fun `nothing is sent when the server offers no watch list`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        accessState.value = access(watchList = false)

        sync.run("test") shouldBe WatchListSync.Result.Inactive

        fake.calls.shouldBeEmpty()
        coVerify(exactly = 0) { sessionManager.authedAs<Any?>(any()) }
        db.server.getSync(INSTALLATION_A) shouldBe null
    }

    @Test
    fun `nothing is sent when the access is for another installation`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        accessState.value = access(installationId = INSTALLATION_B)

        sync.run("test") shouldBe WatchListSync.Result.Inactive

        fake.calls.shouldBeEmpty()
        db.server.getSync(INSTALLATION_A) shouldBe null
        db.server.getSync(INSTALLATION_B) shouldBe null
    }

    @Test
    fun `a new match of a synced watch is applied and alerted under the watch`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val matched = fake.event("matched", remoteOf(watch), observedAt = NOW.minus(Duration.ofMinutes(1)))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            eventSeq shouldBe matched.seq
            lastMatchSeq shouldBe matched.seq
            lastMatchAt shouldBe NOW.minus(Duration.ofMinutes(1))
            lastMatchAircraftIds shouldBe "3C65A3"
            lastMatchTotal shouldBe 1
        }
        coVerify(exactly = 1) {
            alerts.postAlert(
                match { it.id == watch.id }, listOf("3C65A3"), 1, NOW.minus(Duration.ofMinutes(1)), null, any(), any(),
            )
        }
        coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        db.server.getEvents().map { it.seq } shouldBe listOf(matched.seq)
        syncState().apply {
            eventCursor shouldBe matched.seq
            lastPollAt shouldBe NOW
        }
    }

    @Test
    fun `a page with a new list revision is applied before the list is read again`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(
            status = "paused",
            pauseReason = "lease_expired",
            presence = "absent",
            lastSeenAt = NOW.minus(Duration.ofHours(1)).toEpochMilli(),
            lastSeenAircraftId = "3C65A3",
        )
        fake.revision++
        val matched = fake.event("matched", remote)
        val before = fake.calls.size

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(watch.id)!!.apply {
            status shouldBe "paused"
            pauseReason shouldBe "lease_expired"
            // The list is older than the applied match
            presence shouldBe "present"
            eventSeq shouldBe matched.seq
            lastSeenAt shouldBe NOW.minus(Duration.ofHours(1))
        }
        syncState().apply {
            listRevision shouldBe fake.revision
            eventCursor shouldBe matched.seq
        }
        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
    }

    @Test
    fun `an event of an older revision is stored but neither applied nor alerted`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val stale = fake.event("matched", remoteOf(watch), revision = 0)

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getEvents().map { it.seq } shouldBe listOf(stale.seq)
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "unknown"
            eventSeq shouldBe 0L
            lastMatchSeq shouldBe null
        }
        syncState().eventCursor shouldBe stale.seq
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an event of a watch whose edit is not uploaded yet is stored but neither applied nor alerted`() = runBlocking<Unit> {
        val area = db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "")
        db.updateNotification(area.id, true)
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        val remote = fake.watches.single()
        db.updateLocation(area.id, 51.0, 9.0, 5_000f, null, null, "Home")
        fake.intercept = { call ->
            if (call.method == "PUT") problem(503, "watchlist_unavailable", retryAfterHeader = "3600") else null
        }
        val matched = fake.event("matched", remote)

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false, resumeAt = NOW.plus(Duration.ofHours(1)))

        db.server.getEvents().map { it.seq } shouldBe listOf(matched.seq)
        db.server.getState(area.id)!!.apply {
            serverRevision shouldBe 1L
            presence shouldBe "unknown"
            eventSeq shouldBe 0L
            lastMatchSeq shouldBe null
        }
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a match of a watch without alerts is applied quietly`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3", notify = false)
        val matched = fake.event("matched", remoteOf(watch))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            eventSeq shouldBe matched.seq
            lastMatchSeq shouldBe matched.seq
        }
        db.server.getOutbox().shouldBeEmpty()
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
    }

    @Test
    fun `an alert that failed to post after its commit is posted by the next run`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        var posts = 0
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (++posts == 1) throw IllegalStateException("killed while posting")
        }
        val matched = fake.event("matched", remoteOf(watch))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().map { it.id } shouldBe listOf(WatchNotificationOutboxEntity.individualId(matched.seq))
        db.server.getState(watch.id)!!.eventSeq shouldBe matched.seq

        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().shouldBeEmpty()
        coVerify(exactly = 2) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
    }

    @Test
    fun `a match's callsign is kept in the outbox and handed to the alert`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        var posts = 0
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (++posts == 1) throw IllegalStateException("killed while posting")
        }
        val matched = fake.event("matched", remoteOf(watch), aircraftIds = listOf("3C65A3", "4B1805"), callsign = "DLH4AB")

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().single().apply {
            id shouldBe WatchNotificationOutboxEntity.individualId(matched.seq)
            aircraftIds shouldBe "3C65A3,4B1805"
            callsign shouldBe "DLH4AB"
        }

        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().shouldBeEmpty()
        coVerify(exactly = 2) {
            alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3", "4B1805"), 2, any(), "DLH4AB", any(), any())
        }
    }

    @Test
    fun `a match without a callsign alerts without one`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        fake.event("matched", remoteOf(watch))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), null, any(), any()) }
    }

    @Test
    fun `a match's aircraft snapshot is kept in the outbox and handed to the alert`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        var posts = 0
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (++posts == 1) throw IllegalStateException("killed while posting")
        }
        fake.event(
            "matched",
            remoteOf(watch),
            aircraft = WatchEventAircraft(
                registration = "D-AIBL",
                aircraftType = "A319",
                operator = "",
                squawk = "7700",
                emergency = "general",
                altitudeFeet = 35_012.6,
                onGround = false,
                groundSpeedKnots = 451.5,
                verticalRateFeetPerMinute = -640.4,
                trackDegrees = 271.3,
            ),
        )
        val expected = WatchAlertAircraft(
            registration = "D-AIBL",
            aircraftType = "A319",
            operator = null,
            squawk = "7700",
            emergency = "general",
            altitudeFt = 35_013,
            onGround = false,
            groundSpeedKt = 451.5,
            verticalRateFpm = -640,
            trackDeg = 271.3,
        )

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().single().aircraft.shouldNotBeNull()

        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getOutbox().shouldBeEmpty()
        coVerify(exactly = 2) {
            alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), expected, any())
        }
    }

    @Test
    fun `a match without an aircraft snapshot alerts without one`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        fake.event("matched", remoteOf(watch))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), null, any()) }
    }

    @Test
    fun `an outbox row with an undecodable aircraft snapshot alerts without it and is removed`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val snapshot = WatchAlertAircraft(registration = "D-AIBL", altitudeFt = 35_000)
        fun row(seq: Long, aircraft: String, observedAt: Instant) = WatchNotificationOutboxEntity(
            id = WatchNotificationOutboxEntity.individualId(seq),
            installationId = INSTALLATION_A,
            kind = WatchNotificationOutboxEntity.KIND_INDIVIDUAL,
            watchId = watch.id,
            eventSeq = seq,
            aircraftIds = "3C65A3",
            totalMatching = 1,
            observedAt = observedAt,
            createdAt = NOW,
            aircraft = aircraft,
        )
        val garbageAt = NOW.minusSeconds(60)
        db.server.upsertOutbox(listOf(row(101, "{not json", garbageAt), row(102, snapshot.encode(), NOW)))

        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 2) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, garbageAt, any(), null, any())
        }
        coVerify(exactly = 1) {
            alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, NOW, any(), snapshot, any())
        }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `after a long gap old matches go into one summary and recent ones alert`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        db.server.upsertSync(syncState().copy(lastPollAt = NOW.minus(Duration.ofHours(5))))
        // The expected gap is 60 min + 10 min flex + 15 min grace
        fake.event("matched", remote, observedAt = NOW.minus(Duration.ofHours(4)))
        fake.event("cleared", remote, observedAt = NOW.minus(Duration.ofHours(3)))
        val recent = fake.event("matched", remote, observedAt = NOW.minus(Duration.ofMinutes(10)))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 1) { alerts.postSummary(sightings = 1, watches = 1) }
        coVerify(exactly = 1) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            lastMatchSeq shouldBe recent.seq
        }
        db.server.getOutbox().shouldBeEmpty()
        syncState().lastPollAt shouldBe NOW
    }

    /** Each of [count] watches matched about 5 hours ago, the last poll that caught up was 6 hours ago. */
    private suspend fun sixHourGap(count: Int): List<Watch> {
        val watches = synced(*Array(count) { "3C65B$it" })
        db.server.upsertSync(syncState().copy(lastPollAt = NOW.minus(Duration.ofHours(6))))
        watches.forEachIndexed { index, watch ->
            fake.event("matched", remoteOf(watch), observedAt = NOW.minus(Duration.ofHours(5)).plusSeconds(index * 60L))
        }
        return watches
    }

    @Test
    fun `on slow a poll on schedule alerts each new match on its own`() = runBlocking<Unit> {
        syncLevel.value = BackgroundSyncLevel.SLOW
        val watches = sixHourGap(count = 3)

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 3) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        watches.forEach { watch ->
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        }
        coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `on balanced the same gap puts the matches into one summary`() = runBlocking<Unit> {
        sixHourGap(count = 3)

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 3, watches = 3) }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `at most five matches of a run alert on their own, across its pages`() = runBlocking<Unit> {
        val watches = synced("3C65A1", "3C65A2", "3C65A3", "3C65A4", "3C65A5", "3C65A6", "3C65A7")
        fake.eventPageSize = 4
        val matches = watches.map { fake.event("matched", remoteOf(it)) }
        val before = fake.calls.size

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        eventPolls(before) shouldBe listOf(0L, matches[3].seq)
        coVerify(exactly = 5) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        watches.take(5).forEach { watch ->
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 2, watches = 2) }
        syncState().apply {
            pollRunId shouldBe null
            pollRunIndividual shouldBe 0
        }
        db.server.getOutbox().shouldBeEmpty()
    }

    @Test
    fun `a poll run cut short after a page is resumed with the alerts it already used`() = runBlocking<Unit> {
        val watches = synced("3C65A1", "3C65A2", "3C65A3", "3C65A4", "3C65A5", "3C65A6", "3C65A7")
        fake.eventPageSize = 4
        val matches = watches.map { fake.event("matched", remoteOf(it)) }
        var polls = 0
        fake.intercept = { call ->
            if (call.path.startsWith(EVENTS_PATH) && ++polls == 2) problem(500, "internal_error") else null
        }

        shouldThrow<ServerApiException> { sync.run("cut short") }

        val runId = syncState().run {
            eventCursor shouldBe matches[3].seq
            pollRunIndividual shouldBe 4
            lastPollAt shouldBe NOW
            pollRunId.shouldNotBeNull()
        }
        db.server.getOutbox().map { it.id } shouldBe
                matches.take(4).map { WatchNotificationOutboxEntity.individualId(it.seq) }
        // Keeps the summary in the outbox to show which poll run it belongs to
        coEvery { alerts.postSummary(any(), any()) } throws IllegalStateException("killed while posting")

        sync.run("resume") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 5) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        watches.take(5).forEach { watch ->
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 2, watches = 2) }
        db.server.getOutbox().single().apply {
            id shouldBe WatchNotificationOutboxEntity.summaryId(runId)
            summaryCount shouldBe 2
        }
        syncState().apply {
            eventCursor shouldBe matches.last().seq
            pollRunId shouldBe null
            pollRunIndividual shouldBe 0
            lastPollAt shouldBe NOW
        }
    }

    @Test
    fun `a poll run stopped by the page cap is resumed with the alerts it already used`() = runBlocking<Unit> {
        val watches = synced("3C65A1", "3C65A2", "3C65A3", "3C65A4", "3C65A5", "3C65A6", "3C65A7")
        fake.eventPageSize = 1
        repeat(6) { fake.gap() }
        val matches = watches.map { fake.event("matched", remoteOf(it)) }

        sync.run("capped") shouldBe WatchListSync.Result.Done(moreWork = true)

        coVerify(exactly = 4) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        val runId = syncState().run {
            eventCursor shouldBe matches[3].seq
            pollRunIndividual shouldBe 4
            pollRunId.shouldNotBeNull()
        }
        // Keeps the summary in the outbox to show which poll run it belongs to
        coEvery { alerts.postSummary(any(), any()) } throws IllegalStateException("killed while posting")

        sync.run("resume") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 5) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 2, watches = 2) }
        db.server.getOutbox().single().apply {
            id shouldBe WatchNotificationOutboxEntity.summaryId(runId)
            summaryCount shouldBe 2
        }
        syncState().apply {
            eventCursor shouldBe matches.last().seq
            pollRunId shouldBe null
            pollRunIndividual shouldBe 0
        }
    }

    @Test
    fun diagF4aMovedAreaDropsTheLastMatchOfTheOldArea() = runBlocking<Unit> {
        val watch = db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "")
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        val synced = db.server.getState(watch.id)!!
        synced.serverRevision shouldBe 1L
        db.server.upsertState(
            synced.copy(
                lastMatchSeq = 7,
                lastMatchAt = NOW.minus(Duration.ofMinutes(5)),
                lastMatchAircraftIds = "3C65A3",
                lastMatchTotal = 1,
            )
        )

        db.updateLocation(watch.id, 51.0, 9.0, 5_000f, null, null, "Home")
        sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().last().second.expectedWatchRevision shouldBe 1
        db.server.getState(watch.id)!!.apply {
            serverRevision shouldBe 2L
            ackedDefinitionRevision shouldBe 1L
            lastMatchSeq shouldBe null
            lastMatchAt shouldBe null
            lastMatchAircraftIds shouldBe null
            lastMatchTotal shouldBe null
        }
    }

    @Test
    fun diagF5InterruptedPollRunPostsOneSummaryOnlyAfterCatchingUp() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        db.server.upsertSync(syncState().copy(lastPollAt = NOW.minus(Duration.ofHours(5))))
        fake.eventPageSize = 2
        // All four are older than the expected gap, so each only counts towards the run's summary
        repeat(4) { fake.event("matched", remote, observedAt = NOW.minus(Duration.ofHours(4)).plusSeconds(60L * it)) }
        var polls = 0
        fake.intercept = { call ->
            if (call.path.startsWith(EVENTS_PATH) && ++polls == 2) problem(500, "internal_error") else null
        }

        shouldThrow<ServerApiException> { sync.run("cut short") }

        syncState().pollRunId.shouldNotBeNull()
        coVerify(exactly = 0) { alerts.postSummary(any(), any()) }

        sync.run("resume") shouldBe WatchListSync.Result.Done(moreWork = false)

        syncState().pollRunId shouldBe null
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { alerts.postSummary(any(), any()) }
        coVerify(exactly = 1) { alerts.postSummary(sightings = 4, watches = 1) }
    }

    @Test
    fun `a poll run after one that caught up starts with a new id and a full alert budget`() = runBlocking<Unit> {
        val watches = synced("3C65A1", "3C65A2", "3C65A3", "3C65A4", "3C65A5", "3C65A6", "3C65A7")
        fake.eventPageSize = 4
        // Keeps the summaries in the outbox to show which poll run each belongs to
        coEvery { alerts.postSummary(any(), any()) } throws IllegalStateException("killed while posting")
        watches.forEach { fake.event("matched", remoteOf(it)) }

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)

        val first = db.server.getOutbox().single()
        syncState().pollRunId shouldBe null
        watches.forEach { fake.event("matched", remoteOf(it)) }

        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        coVerify(exactly = 10) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        val summaries = db.server.getOutbox()
        summaries.map { it.summaryCount } shouldBe listOf(2, 2)
        summaries.map { it.id }.toSet().size shouldBe 2
        summaries.map { it.id } shouldContain first.id
        syncState().pollRunId shouldBe null
    }

    @Test
    fun `an expired cursor takes the state from the list without alerting the missed events`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.event("matched", remote)
        fake.event("cleared", remote)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(
            presence = "absent",
            eventSeq = 2,
            lastSeenAt = NOW.minus(Duration.ofMinutes(30)).toEpochMilli(),
            lastSeenAircraftId = "3C65A3",
        )
        fake.expiredBefore = fake.cursor
        val before = fake.calls.size

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        eventPolls(before) shouldBe listOf(0L, 2L)
        requests(before) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "absent"
            eventSeq shouldBe 2L
            lastSeenAt shouldBe NOW.minus(Duration.ofMinutes(30))
            lastSeenAircraftId shouldBe "3C65A3"
        }
        syncState().eventCursor shouldBe 2L
        db.server.getEvents().shouldBeEmpty()
        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
    }

    @Test
    fun `a run polls at most ten pages and asks for another run`() = runBlocking<Unit> {
        synced("3C65A3")
        db.server.upsertSync(syncState().copy(lastPollAt = NOW.minus(Duration.ofHours(1))))
        fake.eventPageSize = 1
        repeat(12) { fake.gap() }
        val before = fake.calls.size

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = true)

        eventPolls(before) shouldBe (0L until 10L).toList()
        syncState().apply {
            eventCursor shouldBe 10L
            // Not read up to the newest event yet
            lastPollAt shouldBe NOW.minus(Duration.ofHours(1))
        }

        val second = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        eventPolls(second) shouldBe listOf(10L, 11L)
        syncState().apply {
            eventCursor shouldBe 12L
            lastPollAt shouldBe NOW
        }
        db.server.getEvents().size shouldBe 12
    }

    @Test
    fun `a throttled poll holds polls back without failing the run or its uploads`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        fake.intercept = { call ->
            if (call.path.startsWith(EVENTS_PATH)) {
                problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
            } else {
                null
            }
        }

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(watch.id)
        db.server.getState(watch.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        eventPolls() shouldBe listOf(0L)
        syncState().eventsNotBefore shouldBe NOW.plus(Duration.ofSeconds(30))

        val before = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        eventPolls(before).shouldBeEmpty()
    }

    @Test
    fun `no events are polled before the list was read`() = runBlocking<Unit> {
        db.createAircraft("3C65A3", "")
        val until = NOW.plus(Duration.ofHours(1))
        db.server.upsertSync(
            WatchServerSyncEntity(
                installationId = INSTALLATION_A,
                phase = WatchServerSyncEntity.PHASE_HYDRATE,
                uploadsNotBefore = until,
                updatedAt = NOW,
            )
        )

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false, resumeAt = until)

        fake.calls.shouldBeEmpty()
        syncState().eventCursor shouldBe null
    }

    @Test
    fun `alerts are posted right after the events phase`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        var callsAtPost = -1
        coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } coAnswers { callsAtPost = fake.calls.size }
        fake.event("matched", remoteOf(watch))

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        // Nothing a later phase sends goes out before the post
        callsAtPost shouldBe fake.calls.indexOfLast { it.path.startsWith(EVENTS_PATH) } + 1
    }

    @Test
    fun `a periodic run refreshes the last sightings and takes no presence the cursor has not reached`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(
            presence = "present",
            eventSeq = 5,
            lastSeenAt = NOW.minus(Duration.ofMinutes(10)).toEpochMilli(),
            lastSeenAircraftId = "3C65A3",
        )
        // The list knows events the polls have not delivered yet
        fake.cursor = 5

        val before = fake.calls.size
        sync.run("quiet") shouldBe WatchListSync.Result.Done(moreWork = false)
        requests(before).shouldBeEmpty()

        sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            lastSeenAt shouldBe NOW.minus(Duration.ofMinutes(10))
            lastSeenAircraftId shouldBe "3C65A3"
            presence shouldBe "unknown"
            eventSeq shouldBe 0L
        }

        // Once the cursor passed the list's, its presence is taken too
        fake.gap()
        sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            eventSeq shouldBe 5L
        }
        syncState().eventCursor shouldBe 6L
    }

    @Test
    fun `a last sighting's callsign is taken and dropped together with its aircraft`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(
            lastSeenAt = NOW.minus(Duration.ofMinutes(10)).toEpochMilli(),
            lastSeenAircraftId = "3C65A3",
            lastSeenCallsign = "DLH4AB",
        )

        sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            lastSeenAircraftId shouldBe "3C65A3"
            lastSeenCallsign shouldBe "DLH4AB"
        }

        // A later sighting without a callsign leaves none of the earlier one's
        fake.watches[fake.watches.indexOf(remoteOf(watch))] = remoteOf(watch).copy(
            lastSeenAt = NOW.minus(Duration.ofMinutes(5)).toEpochMilli(),
            lastSeenAircraftId = "4B1805",
            lastSeenCallsign = null,
        )

        sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            lastSeenAt shouldBe NOW.minus(Duration.ofMinutes(5))
            lastSeenAircraftId shouldBe "4B1805"
            lastSeenCallsign shouldBe null
        }
    }

    @Test
    fun `rollups are read from the start in pages, each stored with its cursor`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        syncState().rollupCursor shouldBe 0L
        val remote = remoteOf(watch)
        fake.rollupPageSize = 2
        val first = fake.rollup(
            remote,
            hour = NOW.minus(Duration.ofHours(30)),
            count = 2,
            coverage = "full",
            source = "history",
            lastSeenAt = NOW.minus(Duration.ofHours(29)),
        )
        (1..4).forEach { fake.rollup(remote, NOW.minus(Duration.ofHours(it.toLong())), count = 0, coverage = "full") }
        val before = fake.calls.size

        sync.run("rollups") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(before) shouldBe listOf(0L, 2L, 4L)
        syncState().rollupCursor shouldBe 5L
        val stored = storedRollups()
        stored.size shouldBe 5
        stored.first().apply {
            serverWatchId shouldBe remote.watchId
            watchId shouldBe watch.id
            installationId shouldBe INSTALLATION_A
            revision shouldBe 1L
            hour shouldBe NOW.minus(Duration.ofHours(30))
            source shouldBe "history"
            seq shouldBe first.seq
            aircraftCount shouldBe 2
            coverage shouldBe "full"
            isFinal shouldBe true
            lastSeenAt shouldBe NOW.minus(Duration.ofHours(29))
            lastSeenAircraftId shouldBe "3C65A3"
            lastSeenCallsign shouldBe null
        }
    }

    @Test
    fun `a rollup's last sighting is stored with its callsign`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        fake.rollup(
            remoteOf(watch),
            hour = NOW.minus(Duration.ofHours(1)),
            count = 1,
            coverage = "full",
            lastSeenAt = NOW.minus(Duration.ofMinutes(50)),
            lastSeenCallsign = "DLH4AB",
        )

        sync.run("rollups") shouldBe WatchListSync.Result.Done(moreWork = false)

        storedRollups().single().apply {
            lastSeenAt shouldBe NOW.minus(Duration.ofMinutes(50))
            lastSeenAircraftId shouldBe "3C65A3"
            lastSeenCallsign shouldBe "DLH4AB"
        }
    }

    @Test
    fun `a later copy of a rollup hour replaces the stored one`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        val hour = NOW.minus(Duration.ofMinutes(30))
        fake.rollup(remote, hour = hour, count = 1, coverage = "partial", final = false)
        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)
        storedRollups().single().isFinal shouldBe false

        fake.rollup(remote, hour = hour, count = 3, coverage = "full")
        val before = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(before) shouldBe listOf(1L)
        storedRollups().single().apply {
            seq shouldBe 2L
            aircraftCount shouldBe 3
            coverage shouldBe "full"
            isFinal shouldBe true
        }
        syncState().rollupCursor shouldBe 2L
    }

    @Test
    fun `an expired rollup cursor reads every rollup again and replaces the stored ones`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        val dropped = fake.rollup(remote, hour = NOW.minus(Duration.ofHours(3)), count = 1, coverage = "full")
        val kept = NOW.minus(Duration.ofHours(2))
        fake.rollup(remote, hour = kept, count = 0, coverage = "partial", final = false)
        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)
        storedRollups().size shouldBe 2

        fake.rollups.remove(dropped)
        fake.rollup(remote, hour = kept, count = 2, coverage = "full")
        fake.rollupsExpiredBefore = fake.rollupSeq
        val before = fake.calls.size

        sync.run("expired") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(before) shouldBe listOf(2L, 0L)
        storedRollups().single().apply {
            hour shouldBe kept
            aircraftCount shouldBe 2
        }
        syncState().rollupCursor shouldBe 3L
    }

    @Test
    fun `old rollup hours are pruned every run and those of unknown server watches once the list was read`() =
        runBlocking<Unit> {
            val (watch) = synced("3C65A3")
            val remote = remoteOf(watch)
            val recent = NOW.minus(Duration.ofHours(1))
            fake.rollup(remote, hour = recent, count = 1, coverage = "full")
            sync.run("bootstrap") shouldBe WatchListSync.Result.Done(moreWork = false)

            fake.rollup(remote, hour = NOW.minus(Duration.ofDays(32)), count = 1, coverage = "full", source = "history")
            fake.rollup(
                remote.copy(watchId = "server-unknown", localId = "unknown-local"),
                hour = recent,
                count = 1,
                coverage = "full",
            )
            sync.run("incremental") shouldBe WatchListSync.Result.Done(moreWork = false)

            // Stored by identity until a list read tells whether the server watch is still there
            storedRollups().map { it.serverWatchId to it.hour }.toSet() shouldBe setOf(
                remote.watchId to recent,
                "server-unknown" to recent,
            )

            sync.run("periodic", periodic = true) shouldBe WatchListSync.Result.Done(moreWork = false)

            storedRollups().map { it.serverWatchId to it.hour } shouldBe listOf(remote.watchId to recent)
        }

    @Test
    fun `a run reads at most five rollup pages and asks for another run`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.rollupPageSize = 1
        (1..6).forEach { fake.rollup(remote, NOW.minus(Duration.ofHours(it.toLong())), count = 0, coverage = "full") }
        val before = fake.calls.size

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = true)

        rollupPolls(before) shouldBe (0L until 5L).toList()
        syncState().rollupCursor shouldBe 5L

        val second = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(second) shouldBe listOf(5L)
        storedRollups().size shouldBe 6
    }

    @Test
    fun `a failing rollup read leaves the run's events and alerts in place`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val matched = fake.event("matched", remoteOf(watch))
        fake.intercept = { call -> if (call.path.startsWith(ROLLUPS_PATH)) problem(500, "internal") else null }
        val before = fake.calls.size

        sync.run("poll") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(before) shouldBe listOf(0L)
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            lastMatchSeq shouldBe matched.seq
        }
        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
        db.server.getOutbox().shouldBeEmpty()
        syncState().apply {
            eventCursor shouldBe matched.seq
            rollupsNotBefore shouldBe null
        }
    }

    @Test
    fun `a throttled rollup read holds rollups back until the retry hint`() = runBlocking<Unit> {
        synced("3C65A3")
        fake.intercept = { call ->
            if (call.path.startsWith(ROLLUPS_PATH)) {
                problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
            } else {
                null
            }
        }
        val before = fake.calls.size

        sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(before) shouldBe listOf(0L)
        syncState().apply {
            rollupsNotBefore shouldBe NOW.plus(Duration.ofSeconds(30))
            eventsNotBefore shouldBe null
        }

        val second = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        rollupPolls(second).shouldBeEmpty()
    }

    @Test
    fun `a requested reread reads the list on the next run only`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        val remote = remoteOf(watch)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(revision = remote.revision + 1)
        val before = fake.calls.size

        sync.run("plain") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(before).shouldBeEmpty()
        db.server.getState(watch.id)!!.serverRevision shouldBe remote.revision.toLong()

        sync.requestReread()
        val requested = fake.calls.size
        sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(requested) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(watch.id)!!.serverRevision shouldBe remote.revision.toLong() + 1

        val after = fake.calls.size
        sync.run("after") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(after).shouldBeEmpty()
    }

    @Test
    fun `a throttled requested reread stays pending without failing the run`() = runBlocking<Unit> {
        synced("3C65A3")
        fake.intercept = { call ->
            if (call.method == "GET" && call.path == LIST_PATH) {
                problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
            } else {
                null
            }
        }
        sync.requestReread()
        val before = fake.calls.size

        sync.run("throttled") shouldBe WatchListSync.Result.Done(
            moreWork = false,
            resumeAt = NOW.plus(Duration.ofSeconds(30)),
        )

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        eventPolls(before) shouldBe listOf(0L)

        fake.intercept = { null }
        val second = fake.calls.size
        sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(second) shouldBe listOf("GET" to LIST_PATH)
    }

    @Test
    fun `a throttled requested reread with nothing else pending resumes after the retry hint`() = runBlocking<Unit> {
        synced("3C65A3")
        fake.intercept = { call ->
            if (call.method == "GET" && call.path == LIST_PATH) {
                problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
            } else {
                null
            }
        }
        sync.requestReread()
        val before = fake.calls.size

        val result = sync.run("throttled").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        result.resumeAt shouldBe NOW.plus(Duration.ofSeconds(30))
    }

    @Test
    fun `a later upload hold keeps the earlier resume of a throttled requested reread`() = runBlocking<Unit> {
        synced("3C65A3")
        val added = db.createAircraft("4B1805", "")
        fake.intercept = { call ->
            when {
                call.method == "GET" && call.path == LIST_PATH ->
                    problem(429, "installation_rate_exceeded", retryAfterHeader = "30")

                call.method == "PUT" -> problem(503, "watchlist_unavailable", retryAfterHeader = "3600")
                else -> null
            }
        }
        sync.requestReread()

        val result = sync.run("throttled").shouldBeInstanceOf<WatchListSync.Result.Done>()

        upserts().last().first shouldBe added.id
        syncState().uploadsNotBefore shouldBe NOW.plus(Duration.ofHours(1))
        result.resumeAt shouldBe NOW.plus(Duration.ofSeconds(30))
    }

    /** Creates an aircraft watch the server answers with a pending backfill and brings it onto the server. */
    private suspend fun backfilling(hex: String = "3C65A3"): Watch {
        fake.newBackfill = "pending"
        val id = created { db.createAircraft(hex, "") }.id
        sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>()
        fake.newBackfill = "done"
        db.server.getState(id)!!.backfill shouldBe "pending"
        return localWatches().getValue(id)
    }

    private fun pendingKey(watch: Watch) = remoteOf(watch).let {
        WatchListSync.PendingBackfill(watch.id, it.watchId, it.revision.toLong())
    }

    /** The server finished the backfill of [watch]'s revision and found the watch's aircraft two hours ago. */
    private fun finishBackfill(watch: Watch) {
        val remote = remoteOf(watch)
        fake.watches[fake.watches.indexOf(remote)] = remote.copy(
            backfill = "done",
            lastSeenAt = NOW.minus(Duration.ofHours(2)).toEpochMilli(),
            lastSeenAircraftId = remote.value,
        )
    }

    @Test
    fun `a create answered with a pending backfill reports the watch at its revision`() = runBlocking<Unit> {
        periodOpen = true
        fake.newBackfill = "pending"
        val watch = created { db.createAircraft("3C65A3", "") }

        val result = sync.run("create").shouldBeInstanceOf<WatchListSync.Result.Done>()

        result.pendingBackfills shouldBe setOf(WatchListSync.PendingBackfill(watch.id, remoteOf(watch).watchId, 1L))
        result.backfillNotBefore shouldBe null
        result.moreWork shouldBe false
    }

    @Test
    fun `an edit answered with a pending backfill reports the watch at its new revision`() = runBlocking<Unit> {
        periodOpen = true
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        fake.newBackfill = "pending"

        db.updateLocation(area.id, 51.0, 9.0, 5_000f, null, null, "Home")
        val result = sync.run("edit").shouldBeInstanceOf<WatchListSync.Result.Done>()

        result.pendingBackfills shouldBe setOf(WatchListSync.PendingBackfill(area.id, remoteOf(area).watchId, 2L))
    }

    @Test
    fun `a pending backfill of a definition not uploaded yet is not reported and reads no list`() = runBlocking<Unit> {
        periodOpen = true
        fake.newBackfill = "pending"
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>().pendingBackfills.map { it.watchId } shouldBe
                listOf(area.id)
        // The edit stays local, its upload is held back
        fake.intercept = { call ->
            if (call.method == "PUT") problem(503, "watchlist_unavailable", retryAfterHeader = "3600") else null
        }
        db.updateLocation(area.id, 51.0, 9.0, 5_000f, null, null, "Home")
        val before = fake.calls.size

        sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false, resumeAt = NOW.plus(Duration.ofHours(1)))

        requests(before) shouldBe listOf("PUT" to WATCHES_PATH + area.id)
        db.server.getState(area.id)!!.backfill shouldBe "pending"
    }

    @Test
    fun `a finished or skipped backfill is not reported and reads no list`() = runBlocking<Unit> {
        periodOpen = true
        val (done) = synced("3C65A3")
        fake.newBackfill = "skipped"
        val skipped = created { db.createAircraft("4B1805", "") }

        sync.run("create") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(done.id)!!.backfill shouldBe "done"
        db.server.getState(skipped.id)!!.backfill shouldBe "skipped"
        val before = fake.calls.size
        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)
        requests(before).shouldBeEmpty()
    }

    @Test
    fun `a pending backfill has a later run read the list and take the last seen once it finished`() =
        runBlocking<Unit> {
            periodOpen = true
            val watch = backfilling()
            finishBackfill(watch)
            val before = fake.calls.size

            sync.run("follow-up") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf("GET" to LIST_PATH)
            rollupPolls(before) shouldBe listOf(0L)
            db.server.getState(watch.id)!!.apply {
                backfill shouldBe "done"
                lastSeenAt shouldBe NOW.minus(Duration.ofHours(2))
                lastSeenAircraftId shouldBe "3C65A3"
            }
            coVerify { backfillFollowUp.isOpen(NOW) }
        }

    @Test
    fun `a pending backfill reads no list once its follow-up period closed`() = runBlocking<Unit> {
        val watch = backfilling()
        finishBackfill(watch)
        periodOpen = false
        val before = fake.calls.size

        val result = sync.run("closed").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before).shouldBeEmpty()
        result.pendingBackfills shouldBe setOf(pendingKey(watch))
        db.server.getState(watch.id)!!.apply {
            backfill shouldBe "pending"
            lastSeenAt shouldBe null
        }
    }

    @Test
    fun `a requested reread that sees a backfill finish takes its last seen`() = runBlocking<Unit> {
        periodOpen = true
        val watch = backfilling()
        finishBackfill(watch)
        sync.requestReread()
        val before = fake.calls.size

        sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(watch.id)!!.apply {
            serverRevision shouldBe 1L
            backfill shouldBe "done"
            lastSeenAt shouldBe NOW.minus(Duration.ofHours(2))
            lastSeenAircraftId shouldBe "3C65A3"
        }
    }

    @Test
    fun `a backfill seen finishing stays reported until a run read every rollup`() = runBlocking<Unit> {
        periodOpen = true
        val watch = backfilling()
        finishBackfill(watch)
        fake.intercept = { call -> if (call.path.startsWith(ROLLUPS_PATH)) problem(500, "internal") else null }
        val before = fake.calls.size

        val result = sync.run("rollups fail").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        rollupPolls(before) shouldBe listOf(0L)
        db.server.getState(watch.id)!!.backfill shouldBe "done"
        result.pendingBackfills.shouldBeEmpty()
        result.rollupsOwed shouldBe true

        fake.intercept = { null }
        val next = fake.calls.size
        sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(next).shouldBeEmpty()
        rollupPolls(next) shouldBe listOf(0L)
        db.server.getState(watch.id)!!.backfill shouldBe "done"
    }

    @Test
    fun `an events hold sets when a pending backfill can be read next`() = runBlocking<Unit> {
        periodOpen = true
        val watch = backfilling()
        val until = NOW.plus(Duration.ofSeconds(30))
        db.server.upsertSync(syncState().copy(eventsNotBefore = until))
        val before = fake.calls.size

        val result = sync.run("held").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before).shouldBeEmpty()
        result.pendingBackfills shouldBe setOf(pendingKey(watch))
        result.backfillNotBefore shouldBe until
    }

    @Test
    fun `a throttled requested reread sets when a pending backfill can be read next and reads no second list`() =
        runBlocking<Unit> {
            periodOpen = true
            val watch = backfilling()
            fake.intercept = { call ->
                if (call.method == "GET" && call.path == LIST_PATH) {
                    problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
                } else {
                    null
                }
            }
            sync.requestReread()
            val before = fake.calls.size

            val result = sync.run("throttled").shouldBeInstanceOf<WatchListSync.Result.Done>()

            requests(before) shouldBe listOf("GET" to LIST_PATH)
            result.pendingBackfills shouldBe setOf(pendingKey(watch))
            result.resumeAt shouldBe NOW.plus(Duration.ofSeconds(30))
            result.backfillNotBefore shouldBe NOW.plus(Duration.ofSeconds(30))
        }

    @Test
    fun `a backfill seen finishing while rollups are held is read next after the rollup hold`() = runBlocking<Unit> {
        periodOpen = true
        val watch = backfilling()
        finishBackfill(watch)
        val hold = NOW.plus(Duration.ofMinutes(2))
        db.server.upsertSync(syncState().copy(rollupsNotBefore = hold))
        val before = fake.calls.size

        val result = sync.run("rollups held").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before) shouldBe listOf("GET" to LIST_PATH)
        rollupPolls(before).shouldBeEmpty()
        result.pendingBackfills.shouldBeEmpty()
        result.rollupsOwed shouldBe true
        result.backfillNotBefore shouldBe hold
    }

    @Test
    fun `a backfill seen finishing does not report the next revision uploaded in the same run`() = runBlocking<Unit> {
        periodOpen = true
        fake.newBackfill = "pending"
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>().pendingBackfills shouldBe
                setOf(WatchListSync.PendingBackfill(area.id, remoteOf(area).watchId, 1L))
        finishBackfill(area)
        sync.requestReread()
        db.updateLocation(area.id, 51.0, 9.0, 5_000f, null, null, "Home")
        fake.newBackfill = "skipped"
        var stateAtUpload: WatchServerStateEntity? = null
        fake.intercept = { call ->
            when {
                call.path.startsWith(ROLLUPS_PATH) -> problem(500, "internal")
                call.method == "PUT" -> {
                    stateAtUpload = runBlocking { db.server.getState(area.id) }
                    null
                }

                else -> null
            }
        }
        val before = fake.calls.size

        val result = sync.run("reread and edit").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(before).take(2) shouldBe listOf("GET" to LIST_PATH, "PUT" to WATCHES_PATH + area.id)
        stateAtUpload!!.apply {
            serverRevision shouldBe 1L
            backfill shouldBe "done"
        }
        rollupPolls(before) shouldBe listOf(0L)
        db.server.getState(area.id)!!.apply {
            serverRevision shouldBe 2L
            backfill shouldBe "skipped"
        }
        result.pendingBackfills.shouldBeEmpty()
    }

    @Test
    fun `a run during the rollup hold keeps the rollups owed until a run read them`() =
        runBlocking<Unit> {
            periodOpen = true
            val watch = backfilling()
            finishBackfill(watch)
            db.server.upsertSync(syncState().copy(rollupsNotBefore = NOW.plus(Duration.ofMinutes(2))))
            sync.run("rollups held").shouldBeInstanceOf<WatchListSync.Result.Done>()

            val held = sync.run("still held").shouldBeInstanceOf<WatchListSync.Result.Done>()

            held.rollupsOwed shouldBe true
            db.server.getState(watch.id)!!.backfill shouldBe "done"

            db.server.upsertSync(syncState().copy(rollupsNotBefore = null))
            val next = fake.calls.size

            val result = sync.run("hold over").shouldBeInstanceOf<WatchListSync.Result.Done>()

            requests(next).shouldBeEmpty()
            rollupPolls(next).shouldNotBeEmpty()
            result.rollupsOwed shouldBe false
            result.pendingBackfills.shouldBeEmpty()
            db.server.getState(watch.id)!!.apply {
                backfill shouldBe "done"
                lastSeenAt shouldBe NOW.minus(Duration.ofHours(2))
                lastSeenAircraftId shouldBe "3C65A3"
            }
        }

    @Test
    fun `a failing rollup read outside a backfill follow-up owes no rollups`() = runBlocking<Unit> {
        synced("3C65A3")
        periodOpen = false
        fake.intercept = { call -> if (call.path.startsWith(ROLLUPS_PATH)) problem(500, "internal") else null }
        val before = fake.calls.size

        val result = sync.run("rollups fail").shouldBeInstanceOf<WatchListSync.Result.Done>()

        rollupPolls(before) shouldBe listOf(0L)
        result.rollupsOwed shouldBe false
        result.backfillNotBefore shouldBe null
    }

    @Test
    fun `a run hands over its result before another run makes a request`() = runBlocking<Unit> {
        synced("3C65A3")
        val handedOver = CompletableDeferred<WatchListSync.Result>()
        val release = CompletableDeferred<Unit>()
        val first = async {
            sync.run("first", onResult = { result ->
                handedOver.complete(result)
                release.await()
            })
        }
        handedOver.await()
        val before = fake.calls.size
        val second = async { sync.run("second") }

        delay(200)
        fake.calls.size shouldBe before

        release.complete(Unit)
        first.await() shouldBe handedOver.await()
        second.await().shouldBeInstanceOf<WatchListSync.Result.Done>()
        eventPolls(before).shouldNotBeEmpty()
    }

    @Test
    fun `a backfill seen finishing while the rollup read fails keeps the server's backfill state`() =
        runBlocking<Unit> {
            periodOpen = true
            val watch = backfilling()
            finishBackfill(watch)
            fake.intercept = { call -> if (call.path.startsWith(ROLLUPS_PATH)) problem(500, "internal") else null }
            val before = fake.calls.size

            sync.run("rollups fail").shouldBeInstanceOf<WatchListSync.Result.Done>()

            requests(before) shouldBe listOf("GET" to LIST_PATH)
            rollupPolls(before) shouldBe listOf(0L)
            db.server.getState(watch.id)!!.backfill shouldBe "done"
        }

    @Test
    fun `a rollup hold of a backfill seen finishing does not hold back the list read of another pending backfill`() =
        runBlocking<Unit> {
            periodOpen = true
            fake.newBackfill = "pending"
            val a = created { db.createAircraft("3C65A3", "") }
            val b = created { db.createAircraft("4B1805", "") }
            sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>()
            fake.newBackfill = "done"
            db.server.getState(a.id)!!.backfill shouldBe "pending"
            db.server.getState(b.id)!!.backfill shouldBe "pending"
            val keyB = pendingKey(b)
            finishBackfill(a)
            db.server.upsertSync(syncState().copy(rollupsNotBefore = NOW.plus(Duration.ofMinutes(20))))
            val before = fake.calls.size

            val result = sync.run("rollups held").shouldBeInstanceOf<WatchListSync.Result.Done>()

            requests(before) shouldBe listOf("GET" to LIST_PATH)
            rollupPolls(before).shouldBeEmpty()
            syncState().eventsNotBefore shouldBe null
            result.resumeAt shouldBe null
            result.pendingBackfills shouldContain keyB
            result.backfillNotBefore shouldBe null
        }

    @Test
    fun `a run during the rollup hold that reads no list still reports the rollup hold`() = runBlocking<Unit> {
        periodOpen = true
        val watch = backfilling()
        finishBackfill(watch)
        val rollupHold = NOW.plus(Duration.ofMinutes(2))
        db.server.upsertSync(syncState().copy(rollupsNotBefore = rollupHold))
        val first = fake.calls.size

        val result1 = sync.run("rollups held").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(first) shouldBe listOf("GET" to LIST_PATH)
        rollupPolls(first).shouldBeEmpty()
        result1.backfillNotBefore shouldBe rollupHold

        db.server.upsertSync(syncState().copy(eventsNotBefore = NOW.plus(Duration.ofSeconds(30))))
        val second = fake.calls.size

        val result2 = sync.run("events held").shouldBeInstanceOf<WatchListSync.Result.Done>()

        requests(second).shouldBeEmpty()
        rollupPolls(second).shouldBeEmpty()
        result2.backfillNotBefore shouldBe rollupHold
    }

    /** A watch the sync can't send yet: a filter without a legacy definition, or one kept opaque by the upgrade. */
    private suspend fun unsendable(opaque: Boolean, note: String): Watch = created {
        val row = if (opaque) {
            filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED, note = note)
        } else {
            filterWatchRow(note = note)
        }
        db.importing { insert(row) }
    }

    @Test
    fun `a watch the sync can't send is never uploaded, deleted or orphaned and leaves no work behind`() =
        runBlocking<Unit> {
            val aircraft = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(aircraft.id, true)
            val filterNew = unsendable(opaque = false, note = "filter, new")
            val opaqueNew = unsendable(opaque = true, note = "opaque, new")
            val filterHeld = unsendable(opaque = false, note = "filter, held")
            val opaqueHeld = unsendable(opaque = true, note = "opaque, held")
            val remoteFilter = fake.seed(filterHeld.id, "3C65B0", presence = "absent")
            val remoteOpaque = fake.seed(opaqueHeld.id, "3C65B1", presence = "present")
            // As the upgrade keeps the server state of a watch it could not convert
            db.server.upsertState(
                WatchServerStateEntity(
                    watchId = opaqueHeld.id,
                    installationId = INSTALLATION_A,
                    serverWatchId = remoteOpaque.watchId,
                    serverRevision = 1,
                    uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                    sentGeneration = 0,
                    ackedDefinitionRevision = 0,
                    updatedAt = NOW,
                )
            )

            sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)

            upserts().map { it.first } shouldBe listOf(aircraft.id)
            fake.calls.none { it.method == "DELETE" } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe setOf(filterHeld.id, opaqueHeld.id, aircraft.id)

            db.server.getState(filterNew.id) shouldBe null
            db.server.getState(opaqueNew.id) shouldBe null
            db.server.getState(opaqueHeld.id)!!.apply {
                serverWatchId shouldBe remoteOpaque.watchId
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                ackedDefinitionRevision shouldBe 0L
                sentGeneration shouldBe 0L
                presence shouldBe "present"
            }
            db.server.getState(filterHeld.id)!!.apply {
                serverWatchId shouldBe remoteFilter.watchId
                ackedDefinitionRevision shouldBe null
                presence shouldBe "absent"
            }
            db.server.getState(aircraft.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED

            // The server's list holds no copy without a local watch, so a reread changes nothing
            sync.requestReread()
            val matched = fake.event("matched", remoteOf(aircraft))
            val before = fake.calls.size
            sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf("GET" to LIST_PATH)
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe setOf(filterHeld.id, opaqueHeld.id, aircraft.id)
            db.server.getState(opaqueHeld.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            db.server.getState(aircraft.id)!!.lastMatchSeq shouldBe matched.seq
            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == aircraft.id }, listOf("3C65A3"), 1, any(), any(), any(), any())
            }
        }

    @Test
    fun `an edit of another watch still uploads while a watch the sync can't send is held`() = runBlocking<Unit> {
        val area = created { db.createLocation(50.0, 8.5, 5_000f, null, null, "Home", "") }
        val opaque = unsendable(opaque = true, note = "")
        fake.seed(opaque.id, "3C65B1", presence = "unknown")
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.updateLocation(area.id, 51.0, 8.5, 5_000f, null, null, "Home")
        sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(area.id, area.id)
        upserts().last().second.latitude shouldBe 51.0
        fake.watches.map { it.localId }.toSet() shouldBe setOf(area.id, opaque.id)
        db.server.getState(area.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            ackedDefinitionRevision shouldBe 1L
        }
    }

    /** Path and raw body of every upsert, as the server reads them. */
    private fun rawUpserts(from: Int = 0) = fake.calls.drop(from)
        .filter { it.method == "PUT" && it.path.startsWith(WATCHES_PATH) }
        .map { it.path.removePrefix(WATCHES_PATH) to it.body }

    private suspend fun filterWatchOf(filter: String): Watch = created { db.importing { insert(filterWatchRow(filter = filter)) } }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** Stands in for an editor of filter watches, which the app doesn't have yet. */
    private suspend fun editFilter(id: WatchId, filter: String) {
        val other = Room.databaseBuilder(context, WatchRoomDb::class.java, "watch").build()
        try {
            other.watches().updateFilter(id, filter, WatchFilterCodec.FORMAT_VERSION)
            other.watches().startNewDefinition(id)
        } finally {
            other.close()
        }
    }

    private fun WatchServerStateEntity.breadth() = WatchListBreadth(
        state = breadthState,
        cause = breadthCause,
        candidates = breadthCandidates,
        candidateLimit = breadthCandidateLimit,
        day = breadthDay,
        hoursOverLimit = breadthHoursOverLimit,
        tooBroadHours = breadthTooBroadHours,
        matchLimit = breadthMatchLimit,
    )

    @Test
    fun `legacy-equivalent watches upload the legacy bodies byte for byte, also while the server offers filters`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val aircraft = created { db.createAircraft("3C65A3", "") }
            val flight = created { db.createFlight("DLH123", "") }
            val squawk = created { db.createSquawk("7700", "") }
            val area = created { db.createLocation(50.0, 8.5, 3_333.3f, 1000, null, "Home", "") }
            val legacyFilter = filterWatchOf("""{"area":{"latitude":50.0,"longitude":8.5,"radiusKm":5.0},"altitudeFt":{"max":5000}}""")

            sync.run("create") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts() shouldBe listOf(
                aircraft.id to """{"type":"hex","value":"3C65A3"}""",
                flight.id to """{"type":"callsign","value":"DLH123"}""",
                squawk.id to """{"type":"squawk","value":"7700"}""",
                area.id to """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":3.333300048828125,"minAltitudeFt":1000}""",
                legacyFilter.id to """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":5.0,"maxAltitudeFt":5000}""",
            )

            db.updateLocation(area.id, 51.0, 8.5, 3_333.3f, 1000, 2000, "Home")
            val before = fake.calls.size
            sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(before) shouldBe listOf(
                area.id to """{"type":"location","latitude":51.0,"longitude":8.5,"radiusKm":3.333300048828125,"minAltitudeFt":1000,"maxAltitudeFt":2000,"expectedWatchRevision":1}""",
            )
            fake.watches.map { it.type }.toSet() shouldBe setOf("hex", "callsign", "squawk", "location")
        }

    @Test
    fun `a filter without a legacy definition goes in the filter shape only while the server offers filters`() =
        runBlocking<Unit> {
            val squawks = filterWatchOf(SQUAWKS)
            val held = filterWatchOf(SQUAWK_AREA)
            val aircraft = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(aircraft.id, true)
            val remoteHeld = fake.seedFilter(held.id, obj("""{"squawk":["7500"]}"""), presence = "absent")

            sync.run("without filters") shouldBe WatchListSync.Result.Done(moreWork = false)

            upserts().map { it.first } shouldBe listOf(aircraft.id)
            db.server.getState(squawks.id) shouldBe null
            db.server.getState(held.id)!!.apply {
                serverWatchId shouldBe remoteHeld.watchId
                ackedDefinitionRevision shouldBe null
                presence shouldBe "absent"
            }

            // The server's filter copy survives a list read, and the other watch's events still apply
            val matched = fake.event("matched", remoteOf(aircraft))
            sync.requestReread()
            sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

            upserts().map { it.first } shouldBe listOf(aircraft.id)
            fake.calls.none { it.method == "DELETE" } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe setOf(held.id, aircraft.id)
            db.server.getState(aircraft.id)!!.lastMatchSeq shouldBe matched.seq

            accessState.value = access(filters = true)
            fake.filtersOn = true
            val before = fake.calls.size
            sync.run("with filters") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts(before) shouldBe listOf(
                squawks.id to """{"filter":{"squawk":["7600","7700"]}}""",
                held.id to """{"filter":$SQUAWK_AREA,"expectedWatchRevision":1}""",
            )
            listOf(squawks, held).forEach { watch ->
                db.server.getState(watch.id)!!.apply {
                    uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                    ackedDefinitionRevision shouldBe 0L
                }
                remoteOf(watch).apply {
                    type shouldBe "filter"
                    value shouldBe null
                }
            }
        }

    @Test
    fun `a filter refused as unavailable waits for a newer policy that offers filters`() = runBlocking<Unit> {
        // The policy still lists filters while the server already stopped taking them
        accessState.value = access(filters = true)
        val squawks = filterWatchOf(SQUAWKS)
        val aircraft = created { db.createAircraft("3C65A3", "") }
        val remote = fake.seedFilter(squawks.id, obj("""{"squawk":["7500"]}"""), presence = "present")

        sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(squawks.id, aircraft.id)
        db.server.getState(squawks.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            uploadBlockedAt shouldBe NOW
            serverWatchId shouldBe remote.watchId
            serverRevision shouldBe 1L
            ackedDefinitionRevision shouldBe null
            presence shouldBe "present"
        }
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        fake.calls.none { it.method == "DELETE" } shouldBe true
        fake.watches.single { it.localId == squawks.id } shouldBe remote
        db.server.getState(aircraft.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        coVerify(exactly = 1) { accessRepo.refreshThrottled(any()) }

        val second = fake.calls.size
        sync.requestReread()
        sync.run("same policy") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(second) shouldBe listOf("GET" to LIST_PATH)
        db.server.getState(squawks.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
            uploadBlockedAt shouldBe NOW
        }

        accessState.value = access(filters = true, fetchedAt = NOW.plusSeconds(60))
        fake.filtersOn = true
        val third = fake.calls.size
        sync.run("newer policy") shouldBe WatchListSync.Result.Done(moreWork = false)

        rawUpserts(third) shouldBe listOf(
            squawks.id to """{"filter":{"squawk":["7600","7700"]},"expectedWatchRevision":1}""",
        )
        db.server.getState(squawks.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            uploadBlockedAt shouldBe null
            ackedDefinitionRevision shouldBe 0L
        }
    }

    @Test
    fun `a blocked filter edited to a legacy definition uploads at once in the legacy shape`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        val watch = filterWatchOf(SQUAWKS)

        sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_FILTERS_UNAVAILABLE
        fake.watches.shouldBeEmpty()

        editFilter(watch.id, """{"squawk":["7700"]}""")
        val before = fake.calls.size
        sync.run("legacy now") shouldBe WatchListSync.Result.Done(moreWork = false)

        rawUpserts(before) shouldBe listOf(watch.id to """{"type":"squawk","value":"7700"}""")
        db.server.getState(watch.id)!!.apply {
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            uploadBlockedAt shouldBe null
            ackedDefinitionRevision shouldBe 1L
        }
    }

    @Test
    fun `a server copy of the same filter is the same definition in either shape`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        val squawks = filterWatchOf(SQUAWKS)
        val legacyRemote = created { db.createAircraft("3C65A3", "") }
        val filterRemote = created { db.createAircraft("3C65A4", "") }
        // Not in canonical order, the server's copy still decodes to the same filter
        fake.seedFilter(squawks.id, obj("""{"squawk":["7700","7600"]}"""))
        fake.seed(legacyRemote.id, "3C65A3", presence = "absent")
        fake.seedFilter(filterRemote.id, obj("""{"hex":["3C65A4"]}"""))

        sync.run("test") shouldBe WatchListSync.Result.Done(moreWork = false)

        fake.calls.none { it.method == "PUT" || it.method == "DELETE" } shouldBe true
        listOf(squawks, legacyRemote, filterRemote).forEach { watch ->
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                ackedDefinitionRevision shouldBe 0L
            }
        }
    }

    @Test
    fun `a server filter this build can't decode and a local filter it can't decode are left as they are`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val squawks = filterWatchOf(SQUAWKS)
            val opaque = unsendable(opaque = true, note = "")
            val remoteSquawks = fake.seedFilter(
                squawks.id,
                obj("""{"squawk":["7600","7700"],"newerField":["X"]}"""),
                presence = "present",
            )
            val remoteOpaque = fake.seedFilter(opaque.id, obj(SQUAWKS))
            listOf(squawks.id to remoteSquawks, opaque.id to remoteOpaque).forEach { (id, remote) ->
                db.server.upsertState(
                    WatchServerStateEntity(
                        watchId = id,
                        installationId = INSTALLATION_A,
                        serverWatchId = remote.watchId,
                        serverRevision = 1,
                        uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                        sentGeneration = 0,
                        ackedDefinitionRevision = 0,
                        updatedAt = NOW,
                    )
                )
            }

            sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)
            sync.requestReread()
            sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

            fake.calls.none { it.method == "PUT" || it.method == "DELETE" } shouldBe true
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches shouldBe listOf(remoteSquawks, remoteOpaque)
            listOf(squawks.id to remoteSquawks, opaque.id to remoteOpaque).forEach { (id, remote) ->
                db.server.getState(id)!!.apply {
                    serverWatchId shouldBe remote.watchId
                    uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                    ackedDefinitionRevision shouldBe 0L
                }
            }
            db.server.getState(squawks.id)!!.presence shouldBe "present"
        }

    @Test
    fun `a server filter this build can't decode is never overwritten by a watch without a stored state`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val squawks = filterWatchOf(SQUAWKS)
            val remote = fake.seedFilter(squawks.id, obj("""{"squawk":["7600","7700"],"newerField":["X"]}"""))

            sync.run("first") shouldBe WatchListSync.Result.Done(moreWork = false)
            sync.requestReread()
            sync.run("second") shouldBe WatchListSync.Result.Done(moreWork = false)

            fake.calls.none { it.method == "PUT" || it.method == "DELETE" } shouldBe true
            fake.watches shouldBe listOf(remote)
            db.server.getState(squawks.id)!!.apply {
                serverWatchId shouldBe remote.watchId
                uploadState shouldBe WatchServerStateEntity.UPLOAD_NOT_COMPARABLE
                ackedDefinitionRevision shouldBe null
            }

            // Once the server's copy compares again, an outdated one is edited as usual
            val index = fake.watches.indexOfFirst { it.localId == squawks.id }
            fake.watches[index] = fake.watches[index].copy(filter = obj("""{"squawk":["7500"]}"""))
            sync.requestReread()
            sync.run("comparable") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts() shouldBe listOf(squawks.id to """{"filter":$SQUAWKS,"expectedWatchRevision":1}""")
            db.server.getState(squawks.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                ackedDefinitionRevision shouldBe 0L
            }
        }

    @Test
    fun `the breadth is taken from every list read and cleared when the server omits it`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        val watch = filterWatchOf(SQUAWK_AREA)
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        db.server.getState(watch.id)!!.breadth() shouldBe WatchListBreadth()

        listOf(PENDING_BREADTH, OK_BREADTH, CANDIDATES_BREADTH, DAY_BREADTH, null).forEach { breadth ->
            fake.setBreadth(watch.id, breadth)
            sync.requestReread()
            sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

            db.server.getState(watch.id)!!.apply {
                breadth() shouldBe (breadth ?: WatchListBreadth())
                serverRevision shouldBe 1L
            }
        }
        upserts().map { it.first } shouldBe listOf(watch.id)
    }

    @Test
    fun `the breadth of a mutation answer is stored and a local definition change clears it`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        // Leaves the mutation answers as the only source of breadth
        fake.intercept = { call ->
            if (call.method == "GET" && call.path == LIST_PATH) {
                problem(429, "installation_rate_exceeded", retryAfterHeader = "30")
            } else {
                null
            }
        }
        fake.newBreadth = CANDIDATES_BREADTH
        val watch = filterWatchOf(SQUAWK_AREA)
        val before = fake.calls.size

        sync.run("create")

        requests(before) shouldBe listOf("PUT" to WATCHES_PATH + watch.id, "GET" to LIST_PATH)
        db.server.getState(watch.id)!!.breadth() shouldBe CANDIDATES_BREADTH

        db.updateLocation(watch.id, 51.0, 8.5, 5_000f, null, null, "")

        db.server.getState(watch.id)!!.breadth() shouldBe WatchListBreadth()

        fake.newBreadth = DAY_BREADTH
        sync.run("edit")

        upserts().map { it.first } shouldBe listOf(watch.id, watch.id)
        db.server.getState(watch.id)!!.apply {
            breadth() shouldBe DAY_BREADTH
            ackedDefinitionRevision shouldBe 1L
        }
    }

    @Test
    fun `a pause reason the app doesn't know is stored as the server sent it`() = runBlocking<Unit> {
        accessState.value = access(filters = true)
        fake.filtersOn = true
        val watch = filterWatchOf(SQUAWKS)
        sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)
        val index = fake.watches.indexOfFirst { it.localId == watch.id }
        fake.watches[index] = fake.watches[index].copy(status = "paused", pauseReason = "too_broad")

        sync.requestReread()
        sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            status shouldBe "paused"
            pauseReason shouldBe "too_broad"
        }
    }

    @Test
    fun `a capped rollup count is stored as capped`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        fake.rollup(remoteOf(watch), NOW.minus(Duration.ofHours(2)), count = 1000, coverage = "full", countCapped = true)
        fake.rollup(remoteOf(watch), NOW.minus(Duration.ofHours(1)), count = 3, coverage = "full")

        sync.run("rollups") shouldBe WatchListSync.Result.Done(moreWork = false)

        storedRollups().map { it.aircraftCount to it.countCapped } shouldBe listOf(1000 to true, 3 to false)
    }

    private fun selections(from: Int = 0): List<SelectionRequest> = fake.calls.drop(from)
        .filter { it.method == "PUT" && it.path == SELECTION_PATH }
        .map { json.decodeFromString<SelectionRequest>(it.body) }

    /** The alert settings a selection carries, by local id. */
    private fun SelectionRequest.settings(): Map<String, String> =
        watches.mapNotNull { entry -> entry.alertSettings?.let { entry.localId to it.toString() } }.toMap()

    private fun aircraftEventsOn(fetchedAt: Instant = NOW) {
        accessState.value = access(aircraftEvents = true, fetchedAt = fetchedAt)
        fake.aircraftEventsOn = true
    }

    private fun replaceRemote(localId: String, change: (WatchListWatch) -> WatchListWatch) {
        val index = fake.watches.indexOfFirst { it.localId == localId }
        fake.watches[index] = change(fake.watches[index])
    }

    @Test
    fun `default alert settings are never uploaded, whether the server omits or reports them`() = runBlocking<Unit> {
        accessState.value = access(aircraftEvents = true)
        val aircraft = created { db.createAircraft("3C65A3", "") }
        val other = created { db.createAircraft("3C65A4", "") }
        fake.seed(aircraft.id, "3C65A3", presence = "absent")
        fake.seed(other.id, "3C65A4", presence = "absent")

        // The server serves no aircraft events, so it omits the settings
        sync.run("omitted") shouldBe WatchListSync.Result.Done(moreWork = false)

        listOf(aircraft, other).forEach { watch ->
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverAlertSettings shouldBe null
                ackedSettingsGeneration shouldBe null
            }
        }

        fake.aircraftEventsOn = true
        sync.requestReread()
        sync.run("reported") shouldBe WatchListSync.Result.Done(moreWork = false)

        listOf(aircraft, other).forEach { watch ->
            db.server.getState(watch.id)!!.apply {
                serverAlertSettings shouldBe NO_SETTINGS
                ackedSettingsGeneration shouldBe 0L
            }
        }

        fake.aircraftEventsOn = false
        sync.requestReread()
        sync.run("omitted again") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(aircraft.id)!!.apply {
            serverAlertSettings shouldBe null
            ackedSettingsGeneration shouldBe 0L
        }
        selections().shouldBeEmpty()
        fake.calls.none { it.method == "PUT" || it.method == "DELETE" } shouldBe true
    }

    @Test
    fun `a settings change goes in one selection that names every listed watch in the server's order`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val opaque = unsendable(opaque = true, note = "")
            fake.seed(opaque.id, "3C65B1", presence = "absent")
            val changed = created { db.createAircraft("3C65A3", "") }
            val disabled = created { db.createAircraft("3C65A4", "") }
            sync.run("setup") shouldBe WatchListSync.Result.Done(moreWork = false)

            replaceRemote(disabled.id) { it.copy(enabled = false, status = "paused", pauseReason = "user") }
            // Moved first by a selection of another client
            val moved = fake.watches.removeAt(fake.watches.indexOfFirst { it.localId == changed.id })
            fake.watches.add(0, moved)
            // A server watch without a local one, its tombstone is still pending when the selection goes
            fake.seed("orphan", "3C65FF", presence = "absent")
            val order = fake.watches.map { it.localId }
            val listRevision = fake.revision
            db.updateAlertSettings(changed.id, MATCHED)
            val before = fake.calls.size

            // The orphan's deletion is left to the next run
            sync.run("settings") shouldBe WatchListSync.Result.Done(moreWork = true)

            requests(before) shouldBe listOf("GET" to LIST_PATH, "PUT" to SELECTION_PATH)
            fake.calls.single { it.path == SELECTION_PATH }.body shouldBe
                    """{"expectedListRevision":$listRevision,"watches":[""" +
                    """{"localId":"${changed.id}","enabled":true,"alertSettings":$MATCHED_SETTINGS},""" +
                    """{"localId":"${opaque.id}","enabled":true},""" +
                    """{"localId":"${disabled.id}","enabled":false},""" +
                    """{"localId":"orphan","enabled":true}]}"""
            selections().single().watches.map { it.localId } shouldBe order
            remoteOf(localWatches().getValue(changed.id)).alertSettings shouldBe obj(MATCHED_SETTINGS)
            db.server.getState(changed.id)!!.apply {
                serverAlertSettings shouldBe MATCHED_SETTINGS
                sentSettingsGeneration shouldBe 1L
                sentAlertSettings shouldBe MATCHED_SETTINGS
                ackedSettingsGeneration shouldBe 1L
                settingsBlockedAt shouldBe null
            }
            syncState().listRevision shouldBe fake.revision

            val second = fake.calls.size
            sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

            // The delete's answer carries no list revision, the events page has the list read again
            requests(second) shouldBe listOf("DELETE" to WATCHES_PATH + "orphan", "GET" to LIST_PATH)
            selections().size shouldBe 1
        }

    @Test
    fun `alert settings wait for a policy that offers aircraft events`() = runBlocking<Unit> {
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)

        sync.run("without") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().shouldBeEmpty()
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe null

        aircraftEventsOn(fetchedAt = NOW.plusSeconds(60))
        sync.run("with") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().single().settings() shouldBe mapOf(watch.id to MATCHED_SETTINGS)
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 1L
    }

    @Test
    fun `a settings change made while its selection is in flight stays pending`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        val left = WatchAlertSettings(setOf(WatchAlertSettings.AircraftEvent.LEFT))
        fake.intercept = { call ->
            if (call.path == SELECTION_PATH) {
                fake.intercept = { null }
                runBlocking { db.updateAlertSettings(watch.id, left) }
            }
            null
        }

        sync.run("in flight") shouldBe WatchListSync.Result.Done(moreWork = true)

        db.server.getState(watch.id)!!.apply {
            serverAlertSettings shouldBe MATCHED_SETTINGS
            ackedSettingsGeneration shouldBe 1L
        }
        localWatches().getValue(watch.id).settingsGeneration shouldBe 2L

        sync.run("follow-up") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().map { it.settings() } shouldBe listOf(
            mapOf(watch.id to MATCHED_SETTINGS),
            mapOf(watch.id to """{"aircraftEvents":["left"]}"""),
        )
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 2L
    }

    @Test
    fun `a conflicting selection is rebuilt from a new list read and sent once more`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        fake.intercept = { call ->
            if (call.path == SELECTION_PATH) {
                fake.intercept = { null }
                fake.revision++
                problem(409, "revision_conflict")
            } else {
                null
            }
        }
        val first = fake.revision
        val before = fake.calls.size

        sync.run("conflict") shouldBe WatchListSync.Result.Done(moreWork = false)

        requests(before) shouldBe listOf(
            "GET" to LIST_PATH,
            "PUT" to SELECTION_PATH,
            "GET" to LIST_PATH,
            "PUT" to SELECTION_PATH,
        )
        selections().map { it.expectedListRevision } shouldBe listOf(first, first + 1)
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 1L
    }

    @Test
    fun `a selection whose answer was lost is acknowledged from the list read after the conflict`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = synced("3C65A3")
            db.updateAlertSettings(watch.id, MATCHED)
            // Committed, then answered as the retry after a lost answer would be
            fake.intercept = { call ->
                if (call.path == SELECTION_PATH) {
                    fake.intercept = { null }
                    fake.select(call)
                    problem(409, "revision_conflict")
                } else {
                    null
                }
            }
            val before = fake.calls.size

            sync.run("lost") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf("GET" to LIST_PATH, "PUT" to SELECTION_PATH, "GET" to LIST_PATH)
            db.server.getState(watch.id)!!.apply {
                serverAlertSettings shouldBe MATCHED_SETTINGS
                ackedSettingsGeneration shouldBe 1L
            }

            sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)
            selections().size shouldBe 1
        }

    @Test
    fun `a selection committed while a match is outstanding and whose answer was lost alerts the match once`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (watch) = synced("3C65A3")
            db.updateAlertSettings(watch.id, MATCHED)
            val matched = fake.event("matched", remoteOf(watch))
            // The server's list already shows the match the events poll has not read yet
            replaceRemote(watch.id) { it.copy(presence = "present", eventSeq = matched.seq) }
            // Committed, then the connection drops before the answer arrives
            fake.intercept = { call ->
                if (call.path == SELECTION_PATH) {
                    fake.intercept = { null }
                    fake.select(call).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                } else {
                    null
                }
            }

            shouldThrow<IOException> { sync.run("lost") }

            selections().size shouldBe 1
            remoteOf(watch).alertSettings shouldBe obj(MATCHED_SETTINGS)

            sync.run("recovery") shouldBe WatchListSync.Result.Done(moreWork = false)
            sync.run("next") shouldBe WatchListSync.Result.Done(moreWork = false)

            selections().size shouldBe 1
            db.server.getState(watch.id)!!.apply {
                serverAlertSettings shouldBe MATCHED_SETTINGS
                ackedSettingsGeneration shouldBe 1L
                lastMatchSeq shouldBe matched.seq
            }
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
            coVerify(exactly = 1) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a selection that conflicts twice is left to a later run without failing this one`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        fake.intercept = { call -> if (call.path == SELECTION_PATH) problem(409, "revision_conflict") else null }
        val matched = fake.event("matched", remoteOf(watch))

        sync.run("conflicts") shouldBe WatchListSync.Result.Done(moreWork = true)

        selections().size shouldBe 2
        db.server.getState(watch.id)!!.apply {
            ackedSettingsGeneration shouldBe 0L
            eventSeq shouldBe matched.seq
        }
        localWatches().getValue(watch.id).alertSettings shouldBe MATCHED_SETTINGS
    }

    @Test
    fun `alert settings refused as unavailable wait for a newer policy and hold back nothing else`() =
        runBlocking<Unit> {
            // The policy still lists aircraft events while the server already stopped serving them
            accessState.value = access(aircraftEvents = true)
            val (watch) = synced("3C65A3")
            db.updateAlertSettings(watch.id, MATCHED)
            val added = created { db.createAircraft("3C65A4", "") }
            val matched = fake.event("matched", remoteOf(watch))
            val before = fake.calls.size

            sync.run("refused") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(before) shouldBe listOf(
                "PUT" to WATCHES_PATH + added.id,
                "GET" to LIST_PATH,
                "PUT" to SELECTION_PATH,
            )
            db.server.getState(watch.id)!!.apply {
                settingsBlockedAt shouldBe NOW
                ackedSettingsGeneration shouldBe null
                serverWatchId shouldBe remoteOf(watch).watchId
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                eventSeq shouldBe matched.seq
            }
            localWatches().getValue(watch.id).alertSettings shouldBe MATCHED_SETTINGS
            db.server.getState(added.id)!!.uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.calls.none { it.method == "DELETE" } shouldBe true
            coVerify(exactly = 1) { accessRepo.refreshThrottled(any()) }
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }

            sync.run("same policy") shouldBe WatchListSync.Result.Done(moreWork = false)
            selections().size shouldBe 1

            aircraftEventsOn(fetchedAt = NOW.plusSeconds(60))
            sync.run("newer policy") shouldBe WatchListSync.Result.Done(moreWork = false)

            selections().last().settings() shouldBe mapOf(watch.id to MATCHED_SETTINGS)
            db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 1L
        }

    @Test
    fun `a selection refused as invalid keeps the watch on the server and its settings pending`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        fake.intercept = { call -> if (call.path == SELECTION_PATH) problem(400, "invalid_request") else null }

        sync.run("invalid") shouldBe WatchListSync.Result.Done(moreWork = false)

        db.server.getState(watch.id)!!.apply {
            settingsBlockedAt shouldBe NOW
            ackedSettingsGeneration shouldBe 0L
            serverWatchId shouldBe remoteOf(watch).watchId
            uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
        }
        localWatches().getValue(watch.id).alertSettings shouldBe MATCHED_SETTINGS
        db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
        fake.calls.none { it.method == "DELETE" } shouldBe true
        fake.watches.map { it.localId } shouldBe listOf(watch.id)
    }

    private suspend fun selectionAnswerWithNewerPresence(conflict: Boolean) {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        val matched = fake.event("matched", remoteOf(watch))
        // The server's list already shows the match the events poll has not read yet
        replaceRemote(watch.id) { it.copy(presence = "present", eventSeq = matched.seq) }
        if (conflict) {
            fake.intercept = { call ->
                if (call.path == SELECTION_PATH) {
                    fake.intercept = { null }
                    fake.revision++
                    problem(409, "revision_conflict")
                } else {
                    null
                }
            }
        }

        sync.run("select") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().size shouldBe if (conflict) 2 else 1
        db.server.getState(watch.id)!!.apply {
            presence shouldBe "present"
            eventSeq shouldBe matched.seq
            lastMatchSeq shouldBe matched.seq
            ackedSettingsGeneration shouldBe 1L
        }
        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, listOf("3C65A3"), 1, any(), any(), any(), any()) }
    }

    @Test
    fun `a selection answer with a presence the events poll has not applied leaves the match to alert`() =
        runBlocking<Unit> { selectionAnswerWithNewerPresence(conflict = false) }

    @Test
    fun `a list read after a conflicting selection leaves the match to alert`() =
        runBlocking<Unit> { selectionAnswerWithNewerPresence(conflict = true) }

    @Test
    fun `without aircraft events on offer a presence match alerts every notifying watch, delivered aircraft events alert the watches that want them`() =
        runBlocking<Unit> {
            aircraftEventsOn()
            val (pending, acknowledged) = synced("3C65A3", "3C65A4")
            db.updateAlertSettings(acknowledged.id, MATCHED)
            sync.run("acknowledge") shouldBe WatchListSync.Result.Done(moreWork = false)
            db.server.getState(acknowledged.id)!!.ackedSettingsGeneration shouldBe 1L

            db.updateAlertSettings(pending.id, MATCHED)
            accessState.value = access(aircraftEvents = false)
            val pendingMatch = fake.event("matched", remoteOf(pending))
            val pendingAircraft = fake.aircraftEvent("aircraft_matched", remoteOf(pending))
            val acknowledgedMatch = fake.event("matched", remoteOf(acknowledged))
            val acknowledgedAircraft = fake.aircraftEvent("aircraft_matched", remoteOf(acknowledged))
            // Left aircraft are not asked for
            fake.aircraftEvent("aircraft_unmatched", remoteOf(acknowledged))

            sync.run("events") shouldBe WatchListSync.Result.Done(moreWork = false)

            db.server.getState(pending.id)!!.apply {
                ackedSettingsGeneration shouldBe 0L
                presence shouldBe "present"
                eventSeq shouldBe pendingMatch.seq
            }
            db.server.getState(acknowledged.id)!!.apply {
                ackedSettingsGeneration shouldBe 1L
                presence shouldBe "present"
                eventSeq shouldBe acknowledgedMatch.seq
            }
            coVerify(exactly = 1) { alerts.postAlert(match { it.id == pending.id }, any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) {
                alerts.postAlert(match { it.id == acknowledged.id }, any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = 2) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postSummary(any(), any()) }
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == pending.id }, pendingAircraft.seq, MATCHED_EVENT, "3C65A3", any(), any(), any(), any(),
                )
            }
            coVerify(exactly = 1) {
                alerts.postAircraftAlert(
                    match { it.id == acknowledged.id },
                    acknowledgedAircraft.seq,
                    MATCHED_EVENT,
                    "3C65A4",
                    any(),
                    any(),
                    any(),
                    any(),
                )
            }
            coVerify(exactly = 2) { alerts.postAircraftAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { alerts.postWatchSummary(any(), any(), any()) }
        }

    @Test
    fun `a watch created again on the server has its alert settings sent again`() = runBlocking<Unit> {
        aircraftEventsOn()
        val (watch) = synced("3C65A3")
        db.updateAlertSettings(watch.id, MATCHED)
        sync.run("settings") shouldBe WatchListSync.Result.Done(moreWork = false)

        // Gone from the server while it serves no aircraft events: the new copy is created without settings
        accessState.value = access(aircraftEvents = false)
        fake.aircraftEventsOn = false
        fake.watches.removeAll { it.localId == watch.id }
        fake.revision++
        sync.requestReread()
        sync.run("vanished") shouldBe WatchListSync.Result.Done(moreWork = false)

        upserts().map { it.first } shouldBe listOf(watch.id, watch.id)
        db.server.getState(watch.id)!!.apply {
            serverWatchId shouldBe remoteOf(watch).watchId
            serverAlertSettings shouldBe null
            ackedSettingsGeneration shouldBe null
        }

        aircraftEventsOn(fetchedAt = NOW.plusSeconds(60))
        sync.run("resend") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().map { it.settings() } shouldBe List(2) { mapOf(watch.id to MATCHED_SETTINGS) }
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe 1L

        // Listed under another server watch, which starts with none
        replaceRemote(watch.id) { it.copy(watchId = "server-recreated", alertSettings = null) }
        fake.revision++
        sync.requestReread()
        sync.run("recreated") shouldBe WatchListSync.Result.Done(moreWork = false)

        selections().size shouldBe 3
        remoteOf(watch).alertSettings shouldBe obj(MATCHED_SETTINGS)
        db.server.getState(watch.id)!!.apply {
            serverWatchId shouldBe "server-recreated"
            ackedSettingsGeneration shouldBe 1L
        }
    }

    companion object {
        private val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
        private const val INSTALLATION_A = "installation-a"
        private const val INSTALLATION_B = "installation-b"

        private const val MATCHED_SETTINGS = """{"aircraftEvents":["matched"]}"""
        private val MATCHED_EVENT = WatchAlertSettings.AircraftEvent.MATCHED
        private val MATCHED = WatchAlertSettings(setOf(MATCHED_EVENT))

        /** Filters without a legacy definition, in canonical form. */
        private const val SQUAWKS = """{"squawk":["7600","7700"]}"""
        private const val SQUAWK_AREA = """{"squawk":["7700"],"area":{"latitude":50.0,"longitude":8.5,"radiusKm":5.0}}"""

        private val PENDING_BREADTH = WatchListBreadth(state = "pending")
        private val OK_BREADTH = WatchListBreadth(state = "ok")
        private val CANDIDATES_BREADTH =
            WatchListBreadth(state = "too_broad", cause = "candidates", candidates = 1234, candidateLimit = 1000)
        private val DAY_BREADTH = WatchListBreadth(
            state = "too_broad",
            cause = "runtime",
            day = 20_000,
            hoursOverLimit = 3,
            tooBroadHours = 5,
            matchLimit = 200,
        )
    }
}

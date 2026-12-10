package eu.darken.apl.main.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.db.AircraftDatabase
import eu.darken.apl.main.core.request.OperationRunner
import eu.darken.apl.main.core.request.OperationStore
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.AircraftObservation
import eu.darken.apl.server.api.AircraftPosition
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.MapAircraft
import eu.darken.apl.server.api.MapRequest
import eu.darken.apl.server.api.MapResponse
import eu.darken.apl.server.api.QueryMetadata
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.SelectedLastSeen
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.UsageUpdate
import eu.darken.apl.server.api.ViewingResponse
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The loop is driven on virtual time, so the endpoint and the cache are stubbed: a socket or a Room
 * executor completes outside the test scheduler, which would resume the loop only after the test
 * stopped advancing time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AircraftRepoViewingTest {

    private val database = mockk<AircraftDatabase>(relaxed = true)
    private val written = mutableListOf<Aircraft>()

    private val endpoint = mockk<ServerEndpoint>()
    private val sessionManager = mockk<SessionManager>()
    private val accessRepo = mockk<AccessRepo>(relaxed = true)
    private val accessState = MutableStateFlow<AccessState?>(null)
    private val compatState = MutableStateFlow<CompatState>(CompatState.Ok)
    private val compatibility = mockk<AppCompatibility>().apply {
        every { state } returns compatState
    }

    private var virtualTime: () -> Long = { 0L }
    private val monotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = virtualTime()
    }
    private val serverClock = ServerClock(monotonicClock)

    private var requestCount = 0
    private val answers = mutableListOf<CompletableDeferred<ViewingResponse>>()

    @Before
    fun setup() {
        requestCount = 0
        written.clear()
        answers.clear()
        coEvery { database.update(any()) } coAnswers { written.addAll(firstArg<Collection<Aircraft>>()) }
        every { accessRepo.state } returns accessState
        accessState.value = freePolicy()
        compatState.value = CompatState.Ok
        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            firstArg<suspend (String) -> Any>().invoke("token")
        }
    }

    private fun answerWithSnapshot() {
        coEvery { endpoint.ar(any(), any()) } coAnswers {
            requestCount++
            viewingResponse()
        }
    }

    /** One deferred per call, so a test decides in which order the requests are answered. */
    private fun answerWithDeferred() {
        coEvery { endpoint.ar(any(), any()) } coAnswers {
            requestCount++
            CompletableDeferred<ViewingResponse>().also { answers.add(it) }.await()
        }
    }

    private fun answerWithFailure(error: () -> Exception) {
        coEvery { endpoint.ar(any(), any()) } coAnswers {
            requestCount++
            throw error()
        }
    }

    private fun answerWithExhausted() {
        coEvery { endpoint.ar(any(), any()) } coAnswers {
            requestCount++
            throw ServerApiException(code = "daily_allowance_exhausted", status = 429, retryAfterSeconds = 60)
        }
    }

    private fun TestScope.createRepo(): AircraftRepo {
        virtualTime = { testScheduler.currentTime }
        val json = ServerModule.serverJson()
        val store = OperationStore(database, TestDispatcherProvider(), json)
        return AircraftRepo(
            appScope = CoroutineScope(Dispatchers.Unconfined),
            aircraftDatabase = database,
            endpoint = endpoint,
            sessionManager = sessionManager,
            accessRepo = accessRepo,
            requestCoordinator = RequestCoordinator(accessRepo, monotonicClock),
            operationRunner = OperationRunner(store, serverClock),
            operationStore = store,
            serverClock = serverClock,
            json = json,
            compatibility = compatibility,
        )
    }

    private fun freePolicy(resetsAt: Long = RESETS_AT) = AccessState(
        installationId = "installation",
        fetchedAt = Instant.EPOCH,
        tier = AccessState.Tier.FREE,
        restricted = false,
        allowanceScope = "principal",
        limits = TierPolicy(
            viewingIntervalSeconds = 5,
            viewingBurst = 3,
            viewingPerDay = 25000,
            searchesPerDay = 25,
            watchesPerDay = 1000,
            maxRadiusNm = 25,
            watchTypes = listOf("hex", "callsign"),
        ),
        usage = Usage(
            resetsAt = resetsAt,
            viewing = Allowance(25000, 0, 0, 25000),
            search = Allowance(25, 0, 0, 25),
            watch = Allowance(1000, 0, 0, 1000),
        ),
        installationRequests = RequestLimits(
            viewing = RequestRate(perSecond = 1000.0, burst = 1000),
            search = RequestRate(perSecond = 1000.0, burst = 1000),
            watch = RequestRate(perSecond = 1000.0, burst = 1000),
            concurrency = 3,
        ),
    )

    private fun arQuery() = flowOf(AircraftRepo.ViewingQuery.Ar(50.03, 8.57, 25.0))

    private fun viewingResponse(hex: String = "3c65a3") = ViewingResponse(
        serverTime = SERVER_TIME,
        metadata = QueryMetadata(
            sourceTime = SERVER_TIME,
            fetchedAt = SERVER_TIME,
            expiresAt = SERVER_TIME + 120_000,
            complete = true,
            stale = false,
        ),
        aircraft = listOf(
            AircraftObservation(
                id = hex,
                messageObservedAt = SERVER_TIME - 500,
                position = AircraftPosition(50.03, 8.57, SERVER_TIME - 500),
                callsign = "DLH453",
            )
        ),
        totalMatching = 1,
        capped = false,
        usage = UsageUpdate(
            scope = "principal",
            bucket = "VIEWING",
            resetsAt = RESETS_AT,
            allowance = Allowance(25000, 1, 0, 24999),
        ),
    )

    @Test
    fun `polling follows the viewing interval of the policy`() {
        runTest {
            val repo = createRepo()
            answerWithSnapshot()

            val emittedAt = mutableListOf<Long>()
            val states = mutableListOf<AircraftRepo.ViewingState>()
            val job = launch {
                repo.viewing(arQuery()).collect {
                    states.add(it)
                    emittedAt.add(testScheduler.currentTime)
                }
            }

            advanceTimeBy(11_000)
            job.cancel()

            emittedAt.take(3) shouldBe listOf(0L, 5_000L, 10_000L)
            states.first().shouldBeInstanceOf<AircraftRepo.ViewingState.Snapshot>()
        }
    }

    @Test
    fun `observations reach the cache stamped with the server time`() {
        runTest {
            val repo = createRepo()
            answerWithSnapshot()

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            job.cancel()

            written.first().apply {
                hex shouldBe "3C65A3"
                callsign shouldBe "DLH453"
                fetchedAt shouldBe Instant.ofEpochMilli(SERVER_TIME)
                messageSeenAt shouldBe Instant.ofEpochMilli(SERVER_TIME - 500)
            }
        }
    }

    @Test
    fun `a second viewing collector stops the first loop`() {
        runTest {
            val repo = createRepo()
            answerWithSnapshot()

            val firstStates = mutableListOf<AircraftRepo.ViewingState>()
            val first = launch { repo.viewing(arQuery()).collect { firstStates.add(it) } }
            advanceTimeBy(6_000)
            val firstCountBefore = firstStates.size

            val secondStates = mutableListOf<AircraftRepo.ViewingState>()
            val second = launch { repo.viewing(arQuery()).collect { secondStates.add(it) } }
            advanceTimeBy(11_000)

            firstStates.size shouldBe firstCountBefore
            (secondStates.size >= 2) shouldBe true

            first.cancel()
            second.cancel()
        }
    }

    @Test
    fun `an exhausted allowance stops requests until it resets`() {
        runTest {
            val repo = createRepo()
            answerWithExhausted()

            val states = mutableListOf<AircraftRepo.ViewingState>()
            val job = launch { repo.viewing(arQuery()).collect { states.add(it) } }
            advanceTimeBy(60_000)

            requestCount shouldBe 1
            states.last() shouldBe AircraftRepo.ViewingState.Waiting(
                AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(RESETS_AT))
            )

            answerWithSnapshot()
            accessState.value = freePolicy(resetsAt = RESETS_AT + 86_400_000)
            advanceTimeBy(1_000)
            job.cancel()

            requestCount shouldBe 2
        }
    }

    /** Like the endpoint, the refusal is recorded before it is thrown. */
    private fun answerWithUpdateRequired() {
        coEvery { endpoint.ar(any(), any()) } coAnswers {
            requestCount++
            compatState.value = CompatState.UpdateRequired
            throw ServerApiException(code = ServerCodes.APP_UPDATE_REQUIRED, status = 403)
        }
    }

    @Test
    fun `a refusal for an outdated app stops requests until the app is served again`() {
        runTest {
            val repo = createRepo()
            answerWithUpdateRequired()

            val states = mutableListOf<AircraftRepo.ViewingState>()
            val job = launch { repo.viewing(arQuery()).collect { states.add(it) } }
            advanceTimeBy(10 * 60_000)

            requestCount shouldBe 1
            states.last() shouldBe AircraftRepo.ViewingState.Waiting(AircraftRepo.ViewingState.Reason.UpdateRequired)

            answerWithSnapshot()
            compatState.value = CompatState.Ok
            runCurrent()
            job.cancel()

            requestCount shouldBe 2
            states.last().shouldBeInstanceOf<AircraftRepo.ViewingState.Snapshot>()
        }
    }

    @Test
    fun `a takeover during an exhaustion wait starts the new loop`() {
        runTest {
            val repo = createRepo()
            answerWithExhausted()

            val first = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            requestCount shouldBe 1

            answerWithSnapshot()
            val secondStates = mutableListOf<AircraftRepo.ViewingState>()
            // The rejection put the viewing bucket on hold for the retry hint it carried
            val second = launch { repo.viewing(arQuery()).collect { secondStates.add(it) } }
            advanceTimeBy(61_000)
            first.cancel()
            second.cancel()

            (requestCount >= 2) shouldBe true
            secondStates.last().shouldBeInstanceOf<AircraftRepo.ViewingState.Snapshot>()
        }
    }

    @Test
    fun `a takeover during an in flight request starts the new loop`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val firstStates = mutableListOf<AircraftRepo.ViewingState>()
            val first = launch { repo.viewing(arQuery()).collect { firstStates.add(it) } }
            advanceTimeBy(1_000)
            requestCount shouldBe 1

            val secondStates = mutableListOf<AircraftRepo.ViewingState>()
            val second = launch { repo.viewing(arQuery()).collect { secondStates.add(it) } }
            advanceTimeBy(1_000)
            requestCount shouldBe 2

            answers[1].complete(viewingResponse(hex = "bbbbbb"))
            advanceTimeBy(1_000)
            first.cancel()
            second.cancel()

            firstStates.none { it is AircraftRepo.ViewingState.Snapshot } shouldBe true
            secondStates.last().shouldBeInstanceOf<AircraftRepo.ViewingState.Snapshot>()
        }
    }

    @Test
    fun `a response of a superseded loop is dropped`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val states = mutableListOf<AircraftRepo.ViewingState>()
            val first = launch { repo.viewing(arQuery()).collect { states.add(it) } }
            advanceTimeBy(1_000)
            val second = launch { repo.viewing(arQuery()).collect { states.add(it) } }
            advanceTimeBy(1_000)

            // The newer request answers first, the older one only afterwards
            answers[1].complete(viewingResponse(hex = "bbbbbb"))
            advanceTimeBy(1_000)
            answers[0].complete(viewingResponse(hex = "aaaaaa"))
            advanceTimeBy(1_000)
            first.cancel()
            second.cancel()

            val snapshots = states.filterIsInstance<AircraftRepo.ViewingState.Snapshot>()
            snapshots.flatMap { it.value.aircraft }.map { it.hex }.toSet() shouldBe setOf("BBBBBB")
            written.map { it.hex }.toSet() shouldBe setOf("BBBBBB")
        }
    }

    private val mapRequests = mutableListOf<MapRequest>()
    private val mergedSelections = mutableListOf<Aircraft>()

    private fun answerMapWith(
        selected: AircraftObservation? = null,
        cutoffAltitudeFeet: Double? = null,
        trailLegStart: Long? = null,
        selectedLastSeen: SelectedLastSeen? = null,
    ) {
        coEvery { database.updateKeepingReference(any()) } coAnswers {
            mergedSelections.addAll(firstArg<Collection<Aircraft>>())
        }
        coEvery { endpoint.map(any(), any()) } coAnswers {
            requestCount++
            mapRequests.add(secondArg())
            mapResponse(selected, cutoffAltitudeFeet, trailLegStart, selectedLastSeen)
        }
    }

    private fun mapResponse(
        selected: AircraftObservation?,
        cutoffAltitudeFeet: Double? = null,
        trailLegStart: Long? = null,
        selectedLastSeen: SelectedLastSeen? = null,
    ) = MapResponse(
        serverTime = SERVER_TIME,
        metadata = QueryMetadata(SERVER_TIME, SERVER_TIME, SERVER_TIME + 120_000, complete = true, stale = false),
        aircraft = listOf(MapAircraft(id = "3c65a3", position = AircraftPosition(50.03, 8.57, SERVER_TIME - 500))),
        selected = selected,
        selectedTrail = selected?.let { listOf(TrailPoint(50.0, 8.5, 35_000.0, SERVER_TIME - 5_000)) },
        trailReset = selected != null,
        trailLegStart = trailLegStart,
        capped = cutoffAltitudeFeet != null,
        cutoffAltitudeFeet = cutoffAltitudeFeet,
        usage = UsageUpdate("principal", "VIEWING", RESETS_AT, Allowance(25000, 1, 0, 24999)),
        selectedLastSeen = selectedLastSeen,
    )

    private fun mapQuery(selected: String? = null, generation: Long = 0, west: Double = 7.0) =
        AircraftRepo.ViewingQuery.Map(49.0, 51.0, west, 9.0, selected = selected, selectionGeneration = generation)

    @Test
    fun `map entries never reach the cache, the selected record is merged`() {
        runTest {
            val repo = createRepo()
            answerMapWith(selected = AircraftObservation(id = "3c65a3", messageObservedAt = SERVER_TIME - 500, registration = "D-AIZZ"))

            val states = mutableListOf<AircraftRepo.MapViewingState>()
            val job = launch {
                repo.mapViewing(flowOf(mapQuery(selected = "3c65a3")), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { states.add(it) }
            }
            advanceTimeBy(1_000)
            job.cancel()

            written shouldBe emptyList()
            mergedSelections.single().registration shouldBe "D-AIZZ"
            val snapshot = states.filterIsInstance<AircraftRepo.MapViewingState.Snapshot>().single().value
            snapshot.aircraft.single().id shouldBe "3c65a3"
            snapshot.selected?.hex shouldBe "3C65A3"
            snapshot.trailReset shouldBe true
        }
    }

    @Test
    fun `the selection's last seen position travels with the snapshot and never reaches the cache`() {
        runTest {
            val repo = createRepo()
            answerMapWith(selectedLastSeen = SelectedLastSeen(52.5, 13.4, SERVER_TIME - 600_000, trackDegrees = 95.0))

            val states = mutableListOf<AircraftRepo.MapViewingState>()
            val job = launch {
                repo.mapViewing(flowOf(mapQuery(selected = "4b1805")), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { states.add(it) }
            }
            advanceTimeBy(1_000)
            job.cancel()

            val snapshot = states.filterIsInstance<AircraftRepo.MapViewingState.Snapshot>().single().value
            snapshot.selected shouldBe null
            snapshot.selectedLastSeen shouldBe SelectedLastSeen(52.5, 13.4, SERVER_TIME - 600_000, trackDegrees = 95.0)
            written shouldBe emptyList()
            mergedSelections shouldBe emptyList()
        }
    }

    @Test
    fun `the cutoff altitude of a capped map answer travels with the snapshot`() {
        runTest {
            val repo = createRepo()
            answerMapWith(cutoffAltitudeFeet = 24_125.0)

            val states = mutableListOf<AircraftRepo.MapViewingState>()
            val job = launch {
                repo.mapViewing(flowOf(mapQuery()), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { states.add(it) }
            }
            advanceTimeBy(1_000)
            job.cancel()

            val snapshot = states.filterIsInstance<AircraftRepo.MapViewingState.Snapshot>().single().value
            snapshot.capped shouldBe true
            snapshot.cutoffAltitudeFeet shouldBe 24_125.0
        }
    }

    @Test
    fun `the trail cursor is read when the request goes out and travels with the snapshot`() {
        runTest {
            val repo = createRepo()
            answerMapWith()
            var cursor = AircraftRepo.TrailCursor(0L)

            val states = mutableListOf<AircraftRepo.MapViewingState>()
            val job = launch {
                repo.mapViewing(flowOf(mapQuery(selected = "3c65a3", generation = 7)), trailCursor = { cursor }, pace = { Duration.ZERO }).collect { states.add(it) }
            }
            advanceTimeBy(1_000)
            cursor = AircraftRepo.TrailCursor(SERVER_TIME - 5_000, legStart = SERVER_TIME - 60_000)
            advanceTimeBy(5_000)
            job.cancel()

            mapRequests.map { it.trailSince } shouldBe listOf(0L, SERVER_TIME - 5_000)
            mapRequests.map { it.trailLegStart } shouldBe listOf(null, SERVER_TIME - 60_000)
            val snapshots = states.filterIsInstance<AircraftRepo.MapViewingState.Snapshot>().map { it.value }
            snapshots.map { it.trailSince } shouldBe listOf(0L, SERVER_TIME - 5_000)
            snapshots.first().query.selectionGeneration shouldBe 7
        }
    }

    @Test
    fun `the answer's leg start travels with the snapshot`() {
        runTest {
            val repo = createRepo()
            answerMapWith(
                selected = AircraftObservation(id = "3c65a3", messageObservedAt = SERVER_TIME - 500),
                trailLegStart = SERVER_TIME - 60_000,
            )

            val states = mutableListOf<AircraftRepo.MapViewingState>()
            val job = launch {
                repo.mapViewing(flowOf(mapQuery(selected = "3c65a3")), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { states.add(it) }
            }
            advanceTimeBy(1_000)
            job.cancel()

            val snapshot = states.filterIsInstance<AircraftRepo.MapViewingState.Snapshot>().single().value
            snapshot.trailLegStart shouldBe SERVER_TIME - 60_000
            mapRequests.single().trailLegStart shouldBe null
        }
    }

    @Test
    fun `no selection asks for no trail`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val job = launch { repo.mapViewing(flowOf(mapQuery()), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(1_000)
            job.cancel()

            mapRequests.single().trailSince shouldBe null
        }
    }

    @Test
    fun `the military filter travels with the map request`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val query = mapQuery().copy(militaryOnly = true)
            val job = launch { repo.mapViewing(flowOf(query), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(1_000)
            job.cancel()

            mapRequests.single().militaryOnly shouldBe true
        }
    }

    @Test
    fun `the kind filter travels with the map request`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val query = mapQuery().copy(kinds = listOf("helicopter", "glider"))
            val job = launch { repo.mapViewing(flowOf(query), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(1_000)
            job.cancel()

            mapRequests.single().kinds shouldBe listOf("helicopter", "glider")
        }
    }

    @Test
    fun `the label data asked for travels with the map request`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val query = mapQuery().copy(labelFields = listOf("registration", "airline"))
            val job = launch { repo.mapViewing(flowOf(query), trailCursor = { AircraftRepo.TrailCursor(0L) }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(1_000)
            job.cancel()

            mapRequests.single().labelFields shouldBe listOf("registration", "airline")
        }
    }

    @Test
    fun `a changed map query ends the interval wait`() {
        runTest {
            val repo = createRepo()
            answerMapWith()
            val queries = MutableStateFlow(mapQuery())

            val job = launch { repo.mapViewing(queries, trailCursor = { null }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(1_000)
            queries.value = mapQuery(west = 6.0)
            advanceTimeBy(1_000)
            job.cancel()

            mapRequests.map { it.west } shouldBe listOf(7.0, 6.0)
        }
    }

    @Test
    fun `an unchanged map query waits for the interval`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val job = launch { repo.mapViewing(flowOf(mapQuery()), trailCursor = { null }, pace = { Duration.ZERO }).collect { } }
            advanceTimeBy(4_000)
            requestCount shouldBe 1
            advanceTimeBy(2_000)
            job.cancel()

            requestCount shouldBe 2
        }
    }

    @Test
    fun `the map pace stretches the wait beyond the policy interval`() {
        runTest {
            val repo = createRepo()
            answerMapWith()

            val job = launch {
                repo.mapViewing(flowOf(mapQuery()), trailCursor = { null }, pace = { 12.seconds }).collect { }
            }
            advanceTimeBy(10_000)
            requestCount shouldBe 1
            advanceTimeBy(3_000)
            job.cancel()

            requestCount shouldBe 2
        }
    }

    @Test
    fun `a retry ends the backoff after a connection failure`() {
        runTest {
            val repo = createRepo()
            answerWithFailure { IOException("offline") }

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            requestCount shouldBe 1

            repo.retryViewing()
            runCurrent()
            job.cancel()

            requestCount shouldBe 2
        }
    }

    @Test
    fun `a retry ends the backoff after a server error`() {
        runTest {
            val repo = createRepo()
            answerWithFailure { ServerApiException(code = "unavailable", status = 503) }

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            requestCount shouldBe 1

            repo.retryViewing()
            runCurrent()
            job.cancel()

            requestCount shouldBe 2
        }
    }

    @Test
    fun `a retry asked while a request is out is dropped`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            repo.retryViewing()
            answers[0].completeExceptionally(IOException("offline"))
            advanceTimeBy(2_900)
            requestCount shouldBe 1

            advanceTimeBy(200)
            job.cancel()

            requestCount shouldBe 2
        }
    }

    @Test
    fun `the backoff keeps growing after a retry that failed`() {
        runTest {
            val repo = createRepo()
            answerWithFailure { IOException("offline") }

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            repo.retryViewing()
            runCurrent()
            requestCount shouldBe 2

            // The second failure waits the doubled 6s, not the initial 3s
            advanceTimeBy(5_900)
            requestCount shouldBe 2
            advanceTimeBy(200)
            job.cancel()

            requestCount shouldBe 3
        }
    }

    @Test
    fun `the attempt flag covers the request until it is answered`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            repo.viewingAttempt.value shouldBe true

            answers[0].complete(viewingResponse())
            runCurrent()
            repo.viewingAttempt.value shouldBe false
            job.cancel()
        }
    }

    @Test
    fun `the attempt flag is clear while a failed request backs off`() {
        runTest {
            val repo = createRepo()
            answerWithFailure { IOException("offline") }

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            requestCount shouldBe 1
            repo.viewingAttempt.value shouldBe false
            job.cancel()
        }
    }

    @Test
    fun `cancelling the loop clears the attempt flag`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val job = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            repo.viewingAttempt.value shouldBe true

            job.cancel()
            runCurrent()
            repo.viewingAttempt.value shouldBe false
        }
    }

    @Test
    fun `a takeover keeps the attempt flag of the new request`() {
        runTest {
            val repo = createRepo()
            answerWithDeferred()

            val first = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            val second = launch { repo.viewing(arQuery()).collect { } }
            advanceTimeBy(1_000)
            requestCount shouldBe 2

            repo.viewingAttempt.value shouldBe true
            first.cancel()
            second.cancel()
        }
    }

    companion object {
        private const val SERVER_TIME = 1_710_000_000_000L
        private const val RESETS_AT = 1_710_028_800_000L
    }
}

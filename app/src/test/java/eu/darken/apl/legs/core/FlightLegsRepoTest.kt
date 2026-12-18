package eu.darken.apl.legs.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.legs.ui.RecentFlightsLoader
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.AirportSummaryDto
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.HistoryLegAirportDto
import eu.darken.apl.server.api.HistoryLegCountRequest
import eu.darken.apl.server.api.HistoryLegCountResponse
import eu.darken.apl.server.api.HistoryLegDto
import eu.darken.apl.server.api.HistoryLegEndDto
import eu.darken.apl.server.api.HistoryLegsRequest
import eu.darken.apl.server.api.HistoryLegsResponse
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.UsageUpdate
import eu.darken.apl.server.session.SessionManager
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.IOException
import java.time.Instant

class FlightLegsRepoTest : BaseTest() {

    private val endpoint = mockk<ServerEndpoint>()
    private val sessionManager = mockk<SessionManager>()
    private val accessRepo = mockk<AccessRepo>(relaxed = true)
    private val accessState = MutableStateFlow<AccessState?>(policy())

    private var virtualTime: () -> Long = { 0L }
    private val clock = object : MonotonicClock {
        override fun elapsed(): Long = virtualTime()
    }

    private val listRequests = mutableListOf<HistoryLegsRequest>()
    private val listAnswers = ArrayDeque<suspend (HistoryLegsRequest) -> HistoryLegsResponse>()
    private val countRequests = mutableListOf<HistoryLegCountRequest>()
    private val countAnswers = ArrayDeque<suspend (HistoryLegCountRequest) -> HistoryLegCountResponse>()

    @BeforeEach
    fun setup() {
        every { accessRepo.state } returns accessState
        coEvery { sessionManager.authed<Any?>(any()) } coAnswers {
            firstArg<suspend (String) -> Any?>().invoke("token")
        }
        coEvery { endpoint.historyLegs(any(), any()) } coAnswers {
            val request = secondArg<HistoryLegsRequest>()
            listRequests += request
            val answer = listAnswers.removeFirstOrNull()
            if (answer != null) answer(request) else ready(request.aircraftId)
        }
        coEvery { endpoint.historyLegCount(any(), any()) } coAnswers {
            val request = secondArg<HistoryLegCountRequest>()
            countRequests += request
            val answer = countAnswers.removeFirstOrNull()
            if (answer != null) answer(request) else countReady(request.aircraftId)
        }
    }

    private lateinit var coordinator: RequestCoordinator

    private fun TestScope.createRepo(): FlightLegsRepo {
        virtualTime = { testScheduler.currentTime }
        coordinator = RequestCoordinator(accessRepo, clock)
        return FlightLegsRepo(
            endpoint = endpoint,
            sessionManager = sessionManager,
            requestCoordinator = coordinator,
            accessRepo = accessRepo,
            serverClock = ServerClock(clock),
            clock = clock,
            appScope = backgroundScope,
        )
    }

    private fun answerList(block: suspend (HistoryLegsRequest) -> HistoryLegsResponse) {
        listAnswers.addLast(block)
    }

    private fun failList(error: Exception) = answerList { throw error }

    private fun answerCount(block: suspend (HistoryLegCountRequest) -> HistoryLegCountResponse) {
        countAnswers.addLast(block)
    }

    private fun failCount(error: Exception) = answerCount { throw error }

    private fun problem(status: Int, code: String, retryAfterSeconds: Long? = null) =
        ServerApiException(code = code, status = status, retryAfterSeconds = retryAfterSeconds)

    /** What live map polling does, sharing the coordinator with the repo. */
    private suspend fun viewingCall(): Long {
        var ranAt = -1L
        coordinator.execute(Bucket.VIEWING) { ranAt = virtualTime() }
        return ranAt
    }

    @Test
    fun `nothing is asked while the operations are not listed`() = runTest {
        accessState.value = policy(operations = emptyList())
        val repo = createRepo()

        repo.legs(HEX) shouldBe LegsResult.NotOffered
        repo.count(HEX) shouldBe LegCountResult.NotOffered

        listRequests shouldHaveSize 0
        countRequests shouldHaveSize 0
    }

    @Test
    fun `a tier without history replay gets no list but still a count`() = runTest {
        accessState.value = policy(historyReplay = false)
        val repo = createRepo()

        repo.legs(HEX) shouldBe LegsResult.NotEntitled
        repo.count(HEX) shouldBe LegCountResult.Ready(endedFlights = 3, ongoing = true, cutoff = CUTOFF)

        listRequests shouldHaveSize 0
        countRequests shouldHaveSize 1
    }

    @Test
    fun `a ready list is mapped and its usage applied`() = runTest {
        val repo = createRepo()

        val result = repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()

        listRequests.single() shouldBe HistoryLegsRequest(aircraftId = "3c6444")
        result.serverTime shouldBe SERVER_TIME
        result.cutoff shouldBe CUTOFF
        result.revision shouldBe "rev-1"
        result.receivedAtElapsed shouldBe 0L
        result.legs.single().departure.airport.shouldNotBeNull().icao shouldBe "EDDF"
        verify(exactly = 1) { accessRepo.applyUsage(USAGE) }
        repo.cachedLegs(HEX).first() shouldBe result
    }

    @Test
    fun `a non-ICAO address is sent with its tilde for the list and the count`() = runTest {
        val repo = createRepo()

        val result = repo.legs(NON_ICAO_HEX).shouldBeInstanceOf<LegsResult.Ready>()
        repo.count(NON_ICAO_HEX) shouldBe LegCountResult.Ready(endedFlights = 3, ongoing = true, cutoff = CUTOFF)

        listRequests.single() shouldBe HistoryLegsRequest(aircraftId = "~3c6444")
        countRequests.single() shouldBe HistoryLegCountRequest(aircraftId = "~3c6444")
        result.legs.single().departure.airport.shouldNotBeNull().icao shouldBe "EDDF"
        repo.cachedLegs(NON_ICAO_HEX).first() shouldBe result
        // Not the same aircraft as the ICAO address with those digits
        repo.cachedLegs(HEX).first().shouldBeNull()
    }

    @Test
    fun `an id that is neither a hex nor a tilde hex is not asked`() = runTest {
        val repo = createRepo()

        listOf("3C64", "~3c64441", "3c64441", "~~3c6444", "~3g6444").forEach { id ->
            repo.legs(id) shouldBe LegsResult.NotOffered
            repo.count(id) shouldBe LegCountResult.NotOffered
            repo.refreshAfterMismatch(id, "rev-1") shouldBe LegsResult.NotOffered
            repo.cachedLegs(id).first().shouldBeNull()
        }

        coVerify(exactly = 0) { endpoint.historyLegs(any(), any()) }
        coVerify(exactly = 0) { endpoint.historyLegCount(any(), any()) }
    }

    @Test
    fun `concurrent callers share one request`() = runTest {
        val repo = createRepo()
        val gate = CompletableDeferred<Unit>()
        answerList {
            gate.await()
            ready(it.aircraftId)
        }

        val first = async { repo.legs(HEX) }
        val second = async { repo.legs(HEX.lowercase()) }
        runCurrent()
        gate.complete(Unit)

        first.await().shouldBeInstanceOf<LegsResult.Ready>()
        second.await() shouldBeSameInstanceAs first.await()
        listRequests shouldHaveSize 1
    }

    @Test
    fun `a ready list is reused for two minutes, then asked again`() = runTest {
        val repo = createRepo()
        val first = repo.legs(HEX)

        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS - 1)
        repo.legs(HEX) shouldBeSameInstanceAs first
        listRequests shouldHaveSize 1

        advanceTimeBy(1)
        val second = repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2
        second.receivedAtElapsed shouldBe FlightLegsRepo.LIST_REUSE_MS
    }

    @Test
    fun `the least recently used aircraft is evicted beyond 32`() = runTest {
        val repo = createRepo()
        repo.legs(HEX)
        (1..FlightLegsRepo.MAX_CACHED).forEach { repo.legs("%06x".format(it)) }
        listRequests shouldHaveSize FlightLegsRepo.MAX_CACHED + 1

        repo.cachedLegs(HEX).first().shouldBeNull()

        // A reused answer counts as used
        repo.legs("%06x".format(1)).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize FlightLegsRepo.MAX_CACHED + 1

        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize FlightLegsRepo.MAX_CACHED + 2
        repo.cachedLegs("%06x".format(1)).first().shouldNotBeNull()
        repo.cachedLegs("%06x".format(2)).first().shouldBeNull()
    }

    @Test
    fun `not ready is never cached and holds the aircraft for 30 seconds`() = runTest {
        val repo = createRepo()
        answerList { notReady(it.aircraftId) }

        repo.legs(HEX) shouldBe LegsResult.NotReady
        repo.cachedLegs(HEX).first().shouldBeNull()
        verify(exactly = 0) { accessRepo.applyUsage(any()) }

        advanceTimeBy(FlightLegsRepo.NOT_READY_WAIT_MS - 1)
        repo.legs(HEX) shouldBe LegsResult.NotReady
        listRequests shouldHaveSize 1

        // Another aircraft is not held by it
        repo.legs(OTHER_HEX).shouldBeInstanceOf<LegsResult.Ready>()

        advanceTimeBy(1)
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 3
    }

    @Test
    fun `an existing viewing allowance hold ends the list without a request`() = runTest {
        val repo = createRepo()
        shouldThrow<ServerApiException> {
            coordinator.execute(Bucket.VIEWING) { throw problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 600) }
        }

        repo.legs(HEX) shouldBe LegsResult.AllowanceExhausted

        listRequests shouldHaveSize 0
        testScheduler.currentTime shouldBe 0L
    }

    @Test
    fun `a viewing allowance hold arriving while the list is queued ends it without a request`() = runTest {
        accessState.value = policy(concurrency = 1)
        val repo = createRepo()
        val release = CompletableDeferred<Unit>()
        val mapPoll = launch {
            shouldThrow<ServerApiException> {
                coordinator.execute(Bucket.VIEWING) {
                    release.await()
                    throw problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 600)
                }
            }
        }
        runCurrent()

        val result = async { repo.legs(HEX) }
        advanceTimeBy(500)
        release.complete(Unit)
        mapPoll.join()

        result.await() shouldBe LegsResult.AllowanceExhausted
        listRequests shouldHaveSize 0
        (testScheduler.currentTime < 600_000L) shouldBe true
    }

    @Test
    fun `a rate rejected list does not delay live viewing`() = runTest {
        val repo = createRepo()
        failList(problem(429, ServerCodes.INSTALLATION_RATE_EXCEEDED, 30))

        repo.legs(HEX) shouldBe LegsResult.Failed(30_000L)

        viewingCall() shouldBe 0L
    }

    @Test
    fun `an exhausted list holds the list until the entitlement changes, live viewing is not delayed`() = runTest {
        val repo = createRepo()
        failList(problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 600))

        repo.legs(HEX) shouldBe LegsResult.AllowanceExhausted
        coordinator.holdsAllowance(Bucket.VIEWING) shouldBe false
        viewingCall() shouldBe 0L

        repo.legs(OTHER_HEX) shouldBe LegsResult.AllowanceExhausted
        listRequests shouldHaveSize 1

        // Linking a feeder replaces the allowance that ran out
        accessState.value = policy(tier = AccessState.Tier.FEEDER)
        repo.legs(OTHER_HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2
    }

    @Test
    fun `an exhausted list is released when the hold passes`() = runTest {
        val repo = createRepo()
        failList(problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 60))

        repo.legs(HEX) shouldBe LegsResult.AllowanceExhausted
        advanceTimeBy(59_999)
        repo.legs(HEX) shouldBe LegsResult.AllowanceExhausted
        advanceTimeBy(1)
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2
    }

    @Test
    fun `a rate rejection holds the list for every aircraft for its Retry-After`() = runTest {
        val repo = createRepo()
        failList(problem(429, ServerCodes.INSTALLATION_RATE_EXCEEDED, 5))

        repo.legs(HEX) shouldBe LegsResult.Failed(5_000L)
        repo.legs(OTHER_HEX) shouldBe LegsResult.Failed(5_000L)
        listRequests shouldHaveSize 1

        advanceTimeBy(5_000)
        repo.legs(OTHER_HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2
    }

    @Test
    fun `server and network errors retry after 30 seconds, an invalid request not at all`() = runTest {
        val repo = createRepo()
        failList(problem(503, ServerCodes.DATABASE_UNAVAILABLE))
        failList(IOException("offline"))
        failList(problem(400, ServerCodes.INVALID_REQUEST))

        repo.legs(HEX) shouldBe LegsResult.Failed(30_000L)
        repo.legs(HEX) shouldBe LegsResult.Failed(30_000L)
        repo.legs(HEX) shouldBe LegsResult.Failed(null)
        repo.legs(HEX) shouldBe LegsResult.Failed(null)
        listRequests shouldHaveSize 3
    }

    @Test
    fun `F6 a server error with a Retry-After holds the list until then`() = runTest {
        val repo = createRepo()
        // As ServerEndpoint parses a 503 with Retry-After: 120 (header or body retryAfterSeconds)
        failList(problem(503, ServerCodes.DATABASE_UNAVAILABLE, 120))

        repo.legs(HEX) shouldBe LegsResult.Failed(120_000L)
        val second = repo.legs(HEX)

        withClue("list requests sent, second answer $second") { listRequests shouldHaveSize 1 }
        second.shouldBeInstanceOf<LegsResult.Failed>().retryAtElapsed.shouldNotBeNull() shouldBeGreaterThanOrEqual 119_000L
    }

    @Test
    fun `a server error's Retry-After holds only that aircraft's list, and only until then`() = runTest {
        val repo = createRepo()
        failList(problem(503, ServerCodes.DATABASE_UNAVAILABLE, 120))
        repo.legs(HEX) shouldBe LegsResult.Failed(120_000L)

        repo.legs(OTHER_HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2

        advanceTimeBy(120_000)
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 3
    }

    @Test
    fun `a tier restriction is not entitled and refreshes the access policy`() = runTest {
        val repo = createRepo()
        failList(problem(403, ServerCodes.TIER_RESTRICTED))

        repo.legs(HEX) shouldBe LegsResult.NotEntitled
        runCurrent()

        coVerify(exactly = 1) { accessRepo.refreshThrottled("history-legs-restricted") }
        viewingCall() shouldBe 0L
    }

    @Test
    fun `a tier refusal of a mismatch refresh is reported until the next ready list`() = runTest {
        val repo = createRepo()
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        repo.listRefused(HEX).first() shouldBe false
        failList(problem(403, ServerCodes.TIER_RESTRICTED))

        repo.refreshAfterMismatch(HEX, "rev-1") shouldBe LegsResult.NotEntitled
        repo.listRefused(HEX).first() shouldBe true

        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        repo.listRefused(HEX).first() shouldBe false
    }

    @Test
    fun `a tier refusal of a mismatch refresh hides the rows a section shows`() = runTest {
        val repo = createRepo()
        val loader = RecentFlightsLoader(
            scope = backgroundScope,
            hex = MutableStateFlow(HEX),
            visible = MutableStateFlow(true),
            repo = repo,
            access = accessState,
            clock = clock,
        )
        backgroundScope.launch { loader.state.collect {} }
        runCurrent()
        val shown = loader.state.value.shouldBeInstanceOf<RecentFlightsUiState.Flights>()
        failList(problem(403, ServerCodes.TIER_RESTRICTED))

        repo.refreshAfterMismatch(HEX, shown.revision) shouldBe LegsResult.NotEntitled
        runCurrent()

        withClue("access unchanged, the refusal came from the mismatch refresh") {
            accessState.value?.offersHistoryLegs shouldBe true
        }
        loader.state.value shouldBe RecentFlightsUiState.Hidden
    }

    @Test
    fun `cached rows are not returned after a downgrade`() = runTest {
        val repo = createRepo()
        val ready = repo.legs(HEX)

        accessState.value = policy(historyReplay = false)
        repo.legs(HEX) shouldBe LegsResult.NotEntitled
        repo.refreshAfterMismatch(HEX, "rev-1") shouldBe LegsResult.NotEntitled
        repo.cachedLegs(HEX).first().shouldBeNull()
        listRequests shouldHaveSize 1

        accessState.value = policy()
        repo.cachedLegs(HEX).first() shouldBe ready
    }

    @Test
    fun `an answer arriving after a downgrade is dropped`() = runTest {
        val repo = createRepo()
        val gate = CompletableDeferred<Unit>()
        answerList {
            gate.await()
            ready(it.aircraftId)
        }

        val result = async { repo.legs(HEX) }
        runCurrent()
        accessState.value = policy(historyReplay = false)
        gate.complete(Unit)

        result.await() shouldBe LegsResult.NotEntitled
        accessState.value = policy()
        repo.cachedLegs(HEX).first().shouldBeNull()
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 2
    }

    @Test
    fun `a downgrade while the list waits for its session sends nothing`() = runTest {
        val repo = createRepo()
        coEvery { sessionManager.authed<Any?>(any()) } coAnswers {
            accessState.value = policy(historyReplay = false)
            firstArg<suspend (String) -> Any?>().invoke("token")
        }

        repo.legs(HEX) shouldBe LegsResult.NotEntitled
        listRequests shouldHaveSize 0
    }

    @Test
    fun `a ready count is reused for two minutes`() = runTest {
        val repo = createRepo()

        repo.count(HEX) shouldBe LegCountResult.Ready(endedFlights = 3, ongoing = true, cutoff = CUTOFF)
        countRequests.single() shouldBe HistoryLegCountRequest(aircraftId = "3c6444")

        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS - 1)
        repo.count(HEX)
        countRequests shouldHaveSize 1

        advanceTimeBy(1)
        repo.count(HEX)
        countRequests shouldHaveSize 2
    }

    @Test
    fun `the count ignores viewing holds`() = runTest {
        val repo = createRepo()
        shouldThrow<ServerApiException> {
            coordinator.execute(Bucket.VIEWING) { throw problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 600) }
        }
        withClue("precondition: the viewing allowance is held") {
            coordinator.holdsAllowance(Bucket.VIEWING) shouldBe true
        }

        repo.count(HEX).shouldBeInstanceOf<LegCountResult.Ready>()

        countRequests shouldHaveSize 1
        withClue("virtual time spent waiting") { testScheduler.currentTime shouldBe 0L }
        coordinator.holdsAllowance(Bucket.VIEWING) shouldBe true
    }

    @Test
    fun `a throttled count holds every aircraft for its Retry-After`() = runTest {
        val repo = createRepo()
        failCount(problem(429, ServerCodes.INSTALLATION_RATE_EXCEEDED, 7))

        repo.count(HEX) shouldBe LegCountResult.Failed(7_000L)
        repo.count(OTHER_HEX) shouldBe LegCountResult.Failed(7_000L)
        countRequests shouldHaveSize 1
        // The list has its own limits
        repo.legs(HEX).shouldBeInstanceOf<LegsResult.Ready>()

        advanceTimeBy(6_999)
        repo.count(OTHER_HEX) shouldBe LegCountResult.Failed(7_000L)
        advanceTimeBy(1)
        repo.count(OTHER_HEX).shouldBeInstanceOf<LegCountResult.Ready>()
        countRequests shouldHaveSize 2
    }

    @Test
    fun `a not ready count is unknown and holds the aircraft for 30 seconds`() = runTest {
        val repo = createRepo()
        answerCount { HistoryLegCountResponse(serverTime = SERVER_TIME, aircraftId = it.aircraftId, status = "not_ready") }

        repo.count(HEX) shouldBe LegCountResult.NotReady
        advanceTimeBy(FlightLegsRepo.NOT_READY_WAIT_MS - 1)
        repo.count(HEX) shouldBe LegCountResult.NotReady
        countRequests shouldHaveSize 1

        advanceTimeBy(1)
        repo.count(HEX).shouldBeInstanceOf<LegCountResult.Ready>()
        countRequests shouldHaveSize 2
    }

    @Test
    fun `a mismatch against an older revision gets the newer cached one without a request`() = runTest {
        val repo = createRepo()
        answerList { ready(it.aircraftId, revision = "rev-2") }
        val cached = repo.legs(HEX)

        repo.refreshAfterMismatch(HEX, "rev-1") shouldBeSameInstanceAs cached
        listRequests shouldHaveSize 1
    }

    @Test
    fun `concurrent mismatches share one refresh`() = runTest {
        val repo = createRepo()
        repo.legs(HEX)
        val gate = CompletableDeferred<Unit>()
        answerList {
            gate.await()
            ready(it.aircraftId, revision = "rev-2")
        }

        val first = async { repo.refreshAfterMismatch(HEX, "rev-1") }
        val second = async { repo.refreshAfterMismatch(HEX, "rev-1") }
        runCurrent()
        gate.complete(Unit)

        first.await().shouldBeInstanceOf<LegsResult.Ready>().revision shouldBe "rev-2"
        second.await() shouldBeSameInstanceAs first.await()
        listRequests shouldHaveSize 2
    }

    @Test
    fun `a revision is refreshed once after a mismatch`() = runTest {
        val repo = createRepo()
        repo.legs(HEX)

        // Asked again although the answer is still fresh
        val refreshed = repo.refreshAfterMismatch(HEX, "rev-1").shouldBeInstanceOf<LegsResult.Ready>()
        refreshed.revision shouldBe "rev-1"
        listRequests shouldHaveSize 2

        repo.refreshAfterMismatch(HEX, "rev-1") shouldBeSameInstanceAs refreshed
        listRequests shouldHaveSize 2
    }

    @Test
    fun `a failed refresh is surfaced and may be tried again`() = runTest {
        val repo = createRepo()
        val cached = repo.legs(HEX)
        failList(IOException("offline"))

        repo.refreshAfterMismatch(HEX, "rev-1") shouldBe LegsResult.Failed(30_000L)
        repo.cachedLegs(HEX).first() shouldBe cached

        repo.refreshAfterMismatch(HEX, "rev-1").shouldBeInstanceOf<LegsResult.Ready>()
        listRequests shouldHaveSize 3
    }

    companion object {
        private const val HEX = "3C6444"
        private const val OTHER_HEX = "4B1805"
        private const val NON_ICAO_HEX = "~3C6444"
        private const val SERVER_TIME = 1_794_787_200_000L
        private const val CUTOFF = SERVER_TIME - 7 * 24 * 3_600_000L

        private val RATE = RequestRate(perSecond = 1000.0, burst = 1000)

        private fun policy(
            historyReplay: Boolean = true,
            operations: List<String> = listOf(
                AccessState.OPERATION_HISTORY_LEGS,
                AccessState.OPERATION_HISTORY_LEG_COUNT,
            ),
            tier: AccessState.Tier = AccessState.Tier.SUBSCRIBER,
            concurrency: Int = 3,
        ) = AccessState(
            installationId = "installation-1",
            fetchedAt = Instant.EPOCH,
            tier = tier,
            restricted = false,
            allowanceScope = "principal",
            limits = TierPolicy(
                viewingIntervalSeconds = 1,
                maxRadiusNm = 250,
                watchTypes = emptyList(),
                historyReplay = historyReplay,
            ),
            usage = Usage(
                resetsAt = SERVER_TIME + 3_600_000L,
                viewing = Allowance(used = 0, remaining = 100),
                search = Allowance(used = 0, remaining = 100),
                watch = Allowance(used = 0, remaining = 100),
            ),
            installationRequests = RequestLimits(viewing = RATE, search = RATE, watch = RATE, concurrency = concurrency),
            aircraftOperations = operations,
        )

        private val USAGE = UsageUpdate(
            scope = "principal",
            bucket = "viewing",
            resetsAt = SERVER_TIME + 3_600_000L,
            allowance = Allowance(used = 1, remaining = 99),
        )

        private val EDDF = AirportSummaryDto(
            id = "EDDF",
            name = "Frankfurt am Main Airport",
            type = AirportSummaryDto.TYPE_LARGE,
            ident = "EDDF",
            latitude = 50.0333,
            longitude = 8.5706,
            icao = "EDDF",
            iata = "FRA",
            timeZone = "Europe/Berlin",
        )

        private val LEG = HistoryLegDto(
            key = "0",
            firstAt = SERVER_TIME - 7_200_000L,
            lastAt = SERVER_TIME - 3_600_000L,
            pointCount = 500,
            lifecycle = HistoryLegDto.LIFECYCLE_ENDED,
            startKind = HistoryLegDto.START_GROUND_STOP,
            endKind = HistoryLegDto.END_GROUND_STOP,
            departure = HistoryLegEndDto(
                evidence = HistoryLegEndDto.EVIDENCE_GROUND_STOP,
                at = SERVER_TIME - 7_200_000L,
                latitude = 50.0333,
                longitude = 8.5706,
                airport = HistoryLegAirportDto(
                    match = HistoryLegAirportDto.MATCH_MATCHED,
                    source = HistoryLegAirportDto.SOURCE_SCHEDULED,
                    airport = EDDF,
                ),
            ),
            arrival = HistoryLegEndDto(
                evidence = HistoryLegEndDto.EVIDENCE_AIRBORNE_END,
                at = SERVER_TIME - 3_600_000L,
                latitude = 51.47,
                longitude = -0.45,
                airport = HistoryLegAirportDto(match = HistoryLegAirportDto.MATCH_NO_CANDIDATE, source = "scheduled"),
            ),
            censoredStart = false,
            unresolvedGaps = 0,
            longestUnresolvedGapMs = 0L,
            touchAndGoes = 0,
            callsign = "DLH400",
            callsignPoints = 500,
            callsignEligiblePoints = 500,
            provisional = false,
        )

        private fun ready(aircraftId: String, revision: String = "rev-1") = HistoryLegsResponse(
            serverTime = SERVER_TIME,
            aircraftId = aircraftId,
            status = HistoryLegsResponse.STATUS_READY,
            cutoff = CUTOFF,
            revision = revision,
            legs = listOf(LEG),
            usage = USAGE,
        )

        private fun notReady(aircraftId: String) = HistoryLegsResponse(
            serverTime = SERVER_TIME,
            aircraftId = aircraftId,
            status = HistoryLegsResponse.STATUS_NOT_READY,
            usage = USAGE,
        )

        private fun countReady(aircraftId: String) = HistoryLegCountResponse(
            serverTime = SERVER_TIME,
            aircraftId = aircraftId,
            status = HistoryLegCountResponse.STATUS_READY,
            cutoff = CUTOFF,
            endedFlights = 3,
            ongoing = true,
        )
    }
}

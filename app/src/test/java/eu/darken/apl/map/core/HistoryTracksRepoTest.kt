package eu.darken.apl.map.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.HistoryAreaTracksRequest
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.api.HistoryTracksResponse
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.RequestRate
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import eu.darken.apl.server.api.UsageUpdate
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.IOException
import java.time.Instant

class HistoryTracksRepoTest : BaseTest() {

    private val endpoint = mockk<ServerEndpoint>()
    private val sessionManager = mockk<SessionManager>()
    private val accessRepo = mockk<AccessRepo>(relaxed = true)

    private var virtualTime: () -> Long = { 0L }
    private val clock = object : MonotonicClock {
        override fun elapsed(): Long = virtualTime()
    }

    private var sessionInstallation = INSTALLATION

    /** Virtual send time and request of every call that reached the endpoint. */
    private val sent = mutableListOf<Pair<Long, Any>>()
    private val answers = ArrayDeque<() -> HistoryTracksResponse>()

    @BeforeEach
    fun setup() {
        every { accessRepo.state } returns MutableStateFlow<AccessState?>(OFFERED)
        coEvery { sessionManager.authed<Any?>(any()) } coAnswers {
            firstArg<suspend (String) -> Any?>().invoke("token")
        }
        coEvery { sessionManager.authedAs<Any?>(any()) } coAnswers {
            firstArg<suspend (String, String) -> Any?>().invoke(sessionInstallation, "token")
        }
        coEvery { endpoint.historyTracks(any(), any()) } coAnswers {
            sent += virtualTime() to secondArg<HistoryTracksRequest>()
            answers.removeFirst().invoke()
        }
        coEvery { endpoint.historyAreaTracks(any(), any()) } coAnswers {
            sent += virtualTime() to secondArg<HistoryAreaTracksRequest>()
            answers.removeFirst().invoke()
        }
    }

    private fun TestScope.createRepo(coordinator: RequestCoordinator = RequestCoordinator(accessRepo, clock)): HistoryTracksRepo {
        virtualTime = { testScheduler.currentTime }
        return HistoryTracksRepo(
            endpoint = endpoint,
            sessionManager = sessionManager,
            requestCoordinator = coordinator,
            accessRepo = accessRepo,
            serverClock = ServerClock(clock),
            clock = clock,
        )
    }

    private fun answer(page: HistoryTracksResponse) {
        answers.addLast { page }
    }

    private fun fail(error: Exception) {
        answers.addLast { throw error }
    }

    private fun problem(status: Int, code: String, retryAfterSeconds: Long? = null) =
        ServerApiException(code = code, status = status, retryAfterSeconds = retryAfterSeconds)

    private fun page(next: HistoryTracksCursor? = null) = HistoryTracksResponse(
        operationId = "op",
        serverTime = HOUR_12,
        from = HOUR_10,
        until = HOUR_12,
        maxGapMs = 300_000L,
        hours = emptyList(),
        next = next,
        usage = USAGE,
    )

    private fun requests() = sent.map { it.second as HistoryTracksRequest }

    @Test
    fun `a page is sent with lowercase deduplicated ids and its usage applied`() = runTest {
        val repo = createRepo()
        val response = page()
        answer(response)
        val operation = repo.newPage(listOf("4B1805", "3C6444", "3c6444"), HOUR_10, HOUR_12)

        repo.send(operation) shouldBeSameInstanceAs response

        requests().single() shouldBe HistoryTracksRequest(
            operationId = operation.operationId,
            aircraftIds = listOf("3c6444", "4b1805"),
            from = HOUR_10,
            until = HOUR_12,
        )
        verify(exactly = 1) { accessRepo.applyUsage(USAGE) }
    }

    @Test
    fun `a lost answer is resent as the same operation with the identical body`() = runTest {
        val repo = createRepo()
        fail(IOException("connection reset"))
        answer(page())
        val operation = repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)

        repo.send(operation)

        val (first, second) = requests()
        first.operationId shouldBe operation.operationId
        second shouldBe first
    }

    @Test
    fun `a busy server is resent no earlier than its Retry-After`() = runTest {
        val repo = createRepo()
        fail(problem(503, ServerCodes.DATABASE_UNAVAILABLE, retryAfterSeconds = 3))
        answer(page())
        val operation = repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)

        repo.send(operation)

        sent shouldHaveSize 2
        sent[1].first - sent[0].first shouldBeGreaterThanOrEqual 3_000L
        sent[1].second shouldBe sent[0].second
    }

    @Test
    fun `resends are bounded`() = runTest {
        val repo = createRepo()
        repeat(3) { fail(IOException("offline")) }

        shouldThrow<IOException> { repo.send(repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)) }

        sent shouldHaveSize 3
        requests().map { it.operationId }.distinct() shouldHaveSize 1
    }

    @Test
    fun `an expired operation is sent once more as a new operation for the same page`() = runTest {
        val repo = createRepo()
        fail(problem(409, ServerCodes.OPERATION_EXPIRED))
        answer(page())
        val operation = repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12, HistoryTracksCursor(HOUR_11, "3c6444"))

        repo.send(operation)

        val (first, second) = requests()
        first.operationId shouldBe operation.operationId
        second.operationId shouldNotBe first.operationId
        second shouldBe first.copy(operationId = second.operationId)
    }

    @Test
    fun `a changed allowance owner gets one new operation and is thrown when it happens again`() = runTest {
        val repo = createRepo()
        fail(problem(409, ServerCodes.ACCESS_CHANGED))
        fail(problem(409, ServerCodes.ACCESS_CHANGED))

        val error = shouldThrow<ServerApiException> { repo.send(repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)) }

        error.code shouldBe ServerCodes.ACCESS_CHANGED
        requests().map { it.operationId }.distinct() shouldHaveSize 2
    }

    @Test
    fun `an unavailable result is sent once more as a new operation`() = runTest {
        val repo = createRepo()
        fail(problem(409, ServerCodes.OPERATION_RESULT_UNAVAILABLE))
        answer(page())

        repo.send(repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12))

        requests().map { it.operationId }.distinct() shouldHaveSize 2
    }

    @Test
    fun `an exhausted allowance is thrown without a resend`() = runTest {
        val repo = createRepo()
        fail(problem(429, ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, retryAfterSeconds = 60))

        val error = shouldThrow<ServerApiException> { repo.send(repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)) }

        error.code shouldBe ServerCodes.DAILY_ALLOWANCE_EXHAUSTED
        sent shouldHaveSize 1
    }

    @Test
    fun `a short page with next is returned as it is, and following it is a new operation`() = runTest {
        val repo = createRepo()
        val next = HistoryTracksCursor(HOUR_10, "3c6444")
        val response = page(next = next)
        answer(response)
        val operation = repo.newPage(listOf("3c6444", "4b1805"), HOUR_10, HOUR_12)

        repo.send(operation) shouldBeSameInstanceAs response
        sent shouldHaveSize 1

        val following = operation.following(next)
        following.operationId shouldNotBe operation.operationId
        (following.page as HistoryTracksOperation.Page.ByAircraft).request shouldBe HistoryTracksRequest(
            operationId = following.operationId,
            aircraftIds = listOf("3c6444", "4b1805"),
            from = HOUR_10,
            until = HOUR_12,
            cursor = next,
        )
    }

    @Test
    fun `an area page goes out for the installation that holds the watch`() = runTest {
        val repo = createRepo()
        answer(page())
        val operation = repo.newAreaPage(IDENTITY, HOUR_10)

        repo.send(operation)

        sent.single().second shouldBe HistoryAreaTracksRequest(
            operationId = operation.operationId,
            localId = IDENTITY.localId,
            watchId = IDENTITY.serverWatchId,
            revision = 4,
            hour = HOUR_10,
        )
        val following = operation.following(HistoryTracksCursor(HOUR_10, "3c6444"))
        (following.page as HistoryTracksOperation.Page.Area).request.after shouldBe "3c6444"
    }

    @Test
    fun `an area page refuses a session of another installation`() = runTest {
        val repo = createRepo()
        sessionInstallation = "installation-2"

        shouldThrow<HistoryTracksInstallationChangedException> { repo.send(repo.newAreaPage(IDENTITY, HOUR_10)) }

        sent.shouldBeEmpty()
    }

    @Test
    fun `a lost area answer is resent with the identical body`() = runTest {
        val repo = createRepo()
        fail(IOException("connection reset"))
        answer(page())

        repo.send(repo.newAreaPage(IDENTITY, HOUR_10, after = "3c6444"))

        sent shouldHaveSize 2
        sent[1].second shouldBe sent[0].second
    }

    @Test
    fun `a page resent after its renewal failed goes out under the renewed id`() = runTest {
        val repo = createRepo()
        fail(problem(409, ServerCodes.OPERATION_EXPIRED))
        repeat(3) { fail(IOException("connection reset")) }
        val operation = repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)

        shouldThrow<IOException> { repo.send(operation) }
        val renewedId = requests()[1].operationId
        renewedId shouldNotBe operation.operationId

        // The source keeps its operation and sends it again on retry()
        answer(page())
        repo.send(operation)

        requests().last().operationId shouldBe renewedId
    }

    @Test
    fun `a resend is not transmitted once access stops offering history tracks`() = runTest {
        val limits = eu.darken.apl.server.api.RequestLimits(
            viewing = eu.darken.apl.server.api.RequestRate(perSecond = 10.0, burst = 10),
            search = eu.darken.apl.server.api.RequestRate(perSecond = 10.0, burst = 10),
            watch = eu.darken.apl.server.api.RequestRate(perSecond = 10.0, burst = 10),
            concurrency = 3,
        )
        fun access(offers: Boolean) = mockk<AccessState>(relaxed = true) {
            every { offersHistoryTracks } returns offers
            every { installationRequests } returns limits
        }
        val offered = access(true)
        val notOffered = access(false)
        val access = MutableStateFlow<AccessState?>(offered)
        every { accessRepo.state } returns access
        val repo = createRepo()
        // The answer is lost, and while the resend waits /access stops offering the operation
        answers.addLast {
            access.value = notOffered
            throw IOException("connection reset")
        }
        answer(page())

        val result = runCatching { repo.send(repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)) }

        sent shouldHaveSize 1
        result.isFailure shouldBe true
    }

    @Test
    fun `a page notes the access in force when it went out, not when it was handed to send`() = runTest {
        val access = MutableStateFlow<AccessState?>(OFFERED)
        every { accessRepo.state } returns access
        virtualTime = { testScheduler.currentTime }
        val coordinator = RequestCoordinator(accessRepo, clock)
        // Viewing requests wait for admission until the server's retry hint passes
        shouldThrow<ServerApiException> {
            coordinator.execute(Bucket.VIEWING) { throw problem(503, ServerCodes.DATABASE_UNAVAILABLE, retryAfterSeconds = 5) }
        }
        val repo = createRepo(coordinator)
        answer(page())
        val operation = repo.newPage(listOf("3c6444"), HOUR_10, HOUR_12)

        val sending = async { repo.send(operation) }
        runCurrent()
        sent.shouldBeEmpty()
        // The next allowance period comes into force while the page waits
        val renewed = OFFERED.copy(usage = OFFERED.usage.copy(resetsAt = OFFERED.usage.resetsAt + 86_400_000L))
        access.value = renewed
        advanceUntilIdle()
        sending.await()

        sent shouldHaveSize 1
        operation.sentUnder shouldBeSameInstanceAs renewed
    }

    companion object {
        private const val INSTALLATION = "installation-1"

        /** 2026-11-15T10:00Z. */
        private const val HOUR_10 = 1_794_736_800_000L
        private const val HOUR_11 = HOUR_10 + 3_600_000L
        private const val HOUR_12 = HOUR_11 + 3_600_000L

        private val IDENTITY = WatchServerIdentity(
            localId = "local-1",
            serverWatchId = "w-9",
            revision = 4,
            installationId = INSTALLATION,
        )

        private val RATE = RequestRate(perSecond = 10.0, burst = 10)

        /** Offers both track operations. */
        private val OFFERED = AccessState(
            installationId = INSTALLATION,
            fetchedAt = Instant.EPOCH,
            tier = AccessState.Tier.SUBSCRIBER,
            restricted = false,
            allowanceScope = "principal",
            limits = TierPolicy(viewingIntervalSeconds = 1, maxRadiusNm = 250, watchTypes = emptyList(), historyReplay = true),
            usage = Usage(
                resetsAt = 1_794_787_200_000L,
                viewing = Allowance(used = 0, remaining = 100),
                search = Allowance(used = 0, remaining = 100),
                watch = Allowance(used = 0, remaining = 100),
            ),
            installationRequests = RequestLimits(viewing = RATE, search = RATE, watch = RATE, concurrency = 3),
            aircraftOperations = listOf(
                AccessState.OPERATION_HISTORY_TRACKS,
                AccessState.OPERATION_HISTORY_AREA_TRACKS,
            ),
        )

        private val USAGE = UsageUpdate(
            scope = "principal",
            bucket = "VIEWING",
            resetsAt = 1_794_787_200_000L,
            allowance = Allowance(used = 1, remaining = 99),
        )
    }
}

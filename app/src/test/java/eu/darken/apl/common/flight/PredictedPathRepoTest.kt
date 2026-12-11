package eu.darken.apl.common.flight

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.PredictedPathDto
import eu.darken.apl.server.api.PredictedPathResponse
import eu.darken.apl.server.api.RouteLookupRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.session.SessionManager
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.math.roundToInt

class PredictedPathRepoTest : BaseTest() {

    private lateinit var endpoint: ServerEndpoint
    private lateinit var sessionManager: SessionManager
    private lateinit var accessRepo: AccessRepo
    private lateinit var accessState: MutableStateFlow<AccessState?>

    private val offering = mockk<AccessState> { every { offersPredictedPath } returns true }

    @BeforeEach
    fun setup() {
        endpoint = mockk()
        sessionManager = mockk()
        accessRepo = mockk()
        accessState = MutableStateFlow(offering)

        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            firstArg<suspend (String) -> Any>().invoke("token")
        }
        every { accessRepo.state } returns accessState
        coEvery { accessRepo.awaitLoaded() } just Runs
        coEvery { accessRepo.refreshThrottled(any()) } just Runs
    }

    private fun TestScope.createRepo(): PredictedPathRepo {
        val clock = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }
        return PredictedPathRepo(
            endpoint = endpoint,
            sessionManager = sessionManager,
            accessRepo = accessRepo,
            clock = clock,
            appScope = backgroundScope,
        )
    }

    private fun request(callsign: String = "BAW256", hex: String = "a1b2c3") = RouteLookupRequest(hex, callsign)

    private val frankfurtDeparture = listOf(
        listOf(50.026706, 8.55835),
        listOf(50.3, 7.9),
    )

    private val heathrowApproach = listOf(
        listOf(51.2, 0.9),
        listOf(51.470748, -0.459909),
    )

    private fun found(
        segments: List<List<List<Double>>> = listOf(frankfurtDeparture, heathrowApproach),
        callsign: String = "BAW256",
        destination: String = "EGLL",
    ) = PredictedPathResponse(
        serverTime = 0L,
        callsign = callsign,
        status = PredictedPathResponse.STATUS_FOUND,
        path = PredictedPathDto(segments = segments, flownAt = 1_793_790_000_000L, destination = destination),
    )

    private fun List<List<Double>>.toPathPoints() = map { PathPoint(it[0], it[1]) }

    private fun PredictedPathResult.Found.pointCount() = path.segments.sumOf { it.size }

    private fun none(callsign: String = "BAW256") = PredictedPathResponse(
        serverTime = 0L,
        callsign = callsign,
        status = PredictedPathResponse.STATUS_NONE,
    )

    private fun noRequests() = coVerify(exactly = 0) { endpoint.predictedPath(any(), any()) }

    @Test
    fun `found path reaches the caller with normalized key and destination`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns found(destination = " egll ")
        advanceTimeBy(1_234L)

        val result = createRepo().fetch("A1B2C3", " baw256 ")

        result shouldBe PredictedPathResult.Found(
            path = PredictedPath(
                segments = listOf(
                    listOf(PathPoint(50.026706, 8.55835), PathPoint(50.3, 7.9)),
                    listOf(PathPoint(51.2, 0.9), PathPoint(51.470748, -0.459909)),
                ),
                flownAt = Instant.ofEpochMilli(1_793_790_000_000L),
                destinationIcao = "EGLL",
            ),
            fetchedAtElapsed = 1_234L,
        )
    }

    @Test
    fun `none answer is a fresh none`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns none()
        advanceTimeBy(500L)

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(500L)
    }

    @Test
    fun `found status without a path is a none`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns found().copy(path = null)

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
    }

    @Test
    fun `an unknown status is a none`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns found().copy(status = "pending")

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
    }

    @Test
    fun `invalid and consecutive duplicate points are dropped within each segment`() = runTest {
        val first = listOf(
            listOf(1.0, 2.0),
            listOf(1.0, 2.0),
            listOf(91.0, 0.0),
            listOf(1.0, 2.0),
            listOf(3.0),
            listOf(3.0, 4.0, 5.0),
            listOf(0.0, 181.0),
            listOf(3.0, 4.0),
            listOf(Double.NaN, 4.0),
            listOf(3.0, 4.0),
            listOf(1.0, 2.0),
        )
        // Starts where the first one ends, which is no duplicate: they are separate lines
        val second = listOf(listOf(1.0, 2.0), listOf(7.0, 7.0), listOf(7.0, 7.0))
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(first, second))

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldBe listOf(
            listOf(PathPoint(1.0, 2.0), PathPoint(3.0, 4.0), PathPoint(1.0, 2.0)),
            listOf(PathPoint(1.0, 2.0), PathPoint(7.0, 7.0)),
        )
    }

    @Test
    fun `a segment after the first left with fewer than 2 points is dropped and the others stay`() = runTest {
        val reducedToOne = listOf(listOf(5.0, 5.0), listOf(5.0, 5.0), listOf(100.0, 0.0))
        val empty = emptyList<List<Double>>()
        coEvery { endpoint.predictedPath("token", request()) } returns found(
            listOf(frankfurtDeparture, reducedToOne, empty, heathrowApproach)
        )

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldBe listOf(frankfurtDeparture.toPathPoints(), heathrowApproach.toPathPoints())
    }

    @Test
    fun `a first segment of a single cut point is kept`() = runTest {
        val cut = listOf(listOf(0.0, 4.3))
        val after = listOf(listOf(0.0, 6.0), listOf(0.0, 7.0), listOf(0.0, 8.0), listOf(0.0, 9.0), listOf(0.0, 10.0))
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(cut, after))

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldBe listOf(
            listOf(PathPoint(0.0, 4.3)),
            listOf(PathPoint(0.0, 6.0), PathPoint(0.0, 7.0), PathPoint(0.0, 8.0), PathPoint(0.0, 9.0), PathPoint(0.0, 10.0)),
        )
    }

    @Test
    fun `a single point segment after the first is still dropped`() = runTest {
        val cut = listOf(listOf(0.0, 4.3))
        val lone = listOf(listOf(0.0, 5.0))
        val after = listOf(listOf(0.0, 6.0), listOf(0.0, 7.0))
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(cut, lone, after))

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldBe listOf(
            listOf(PathPoint(0.0, 4.3)),
            listOf(PathPoint(0.0, 6.0), PathPoint(0.0, 7.0)),
        )
    }

    @Test
    fun `a long single segment is thinned to 256 points keeping the first and the last`() = runTest {
        val points = List(1000) { i -> listOf(0.0, i * 0.1) }
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(points))

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldHaveSize 1
        val kept = result.path.segments.single()
        kept shouldHaveSize PredictedPathRepo.MAX_POINTS
        kept.first() shouldBe PathPoint(0.0, 0.0)
        kept.last() shouldBe PathPoint(0.0, 999 * 0.1)
        val indices = kept.map { (it.longitude * 10).roundToInt() }
        indices.zipWithNext().forEach { (a, b) ->
            (b - a > 0) shouldBe true
            (b - a) shouldBeLessThanOrEqual 4
        }
    }

    @Test
    fun `segments are thinned to 256 points in total, each keeping its first and last point`() = runTest {
        val sizes = listOf(600, 300, 100)
        val segments = sizes.mapIndexed { s, size -> List(size) { i -> listOf(s.toDouble(), i * 0.01) } }
        coEvery { endpoint.predictedPath("token", request()) } returns found(segments)

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.pointCount() shouldBe PredictedPathRepo.MAX_POINTS
        // Shared out in proportion to each segment's length
        result.path.segments.map { it.size } shouldBe listOf(152, 77, 27)
        result.path.segments.forEachIndexed { s, kept ->
            kept.first() shouldBe segments[s].first().let { PathPoint(it[0], it[1]) }
            kept.last() shouldBe segments[s].last().let { PathPoint(it[0], it[1]) }
            kept.forEach { it.latitude shouldBe s.toDouble() }
            val indices = kept.map { (it.longitude * 100).roundToInt() }
            indices.zipWithNext().forEach { (a, b) -> (b - a > 0) shouldBe true }
        }
    }

    @Test
    fun `thinning keeps a single cut point first segment and the ends of the later one`() = runTest {
        val cut = listOf(listOf(0.0, 4.3))
        val long = List(400) { i -> listOf(1.0, i * 0.01) }
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(cut, long))

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.pointCount() shouldBeLessThanOrEqual PredictedPathRepo.MAX_POINTS
        result.path.segments shouldHaveSize 2
        result.path.segments[0] shouldBe listOf(PathPoint(0.0, 4.3))
        result.path.segments[1].first() shouldBe PathPoint(1.0, 0.0)
        result.path.segments[1].last() shouldBe PathPoint(1.0, 399 * 0.01)
    }

    @Test
    fun `beyond 128 segments a single cut point first segment is never dropped`() = runTest {
        val cut = listOf(listOf(-1.0, 0.0))
        val shorts = List(128) { s -> listOf(listOf(s * 0.1, 0.0), listOf(s * 0.1, 0.05)) }
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(cut) + shorts)

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldHaveSize PredictedPathRepo.MAX_SEGMENTS
        result.path.segments shouldBe listOf(cut.toPathPoints()) + shorts.take(127).map { it.toPathPoints() }
    }

    @Test
    fun `segments of exactly 256 points in total are kept whole`() = runTest {
        val segments = listOf(
            List(200) { i -> listOf(0.0, i * 0.1) },
            List(56) { i -> listOf(1.0, i * 0.1) },
        )
        coEvery { endpoint.predictedPath("token", request()) } returns found(segments)

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldBe segments.map { it.toPathPoints() }
    }

    @Test
    fun `beyond 128 segments the shortest are dropped to stay within 256 points`() = runTest {
        val long = List(10) { i -> listOf(-1.0, i * 0.1) }
        val shorts = List(129) { s -> listOf(listOf(s * 0.1, 0.0), listOf(s * 0.1, 0.05)) }
        coEvery { endpoint.predictedPath("token", request()) } returns found(listOf(long) + shorts)

        val result = createRepo().fetch("A1B2C3", "BAW256")

        result.shouldBeInstanceOf<PredictedPathResult.Found>()
        result.path.segments shouldHaveSize PredictedPathRepo.MAX_SEGMENTS
        result.pointCount() shouldBe PredictedPathRepo.MAX_POINTS
        // Equally short ones are dropped from the end, the long one keeps only its two ends
        result.path.segments shouldBe listOf(listOf(long.first(), long.last()).toPathPoints()) +
            shorts.take(127).map { it.toPathPoints() }
    }

    @Test
    fun `no segment with 2 valid points is a none`() = runTest {
        val segments = listOf(
            listOf(listOf(1.0, 2.0), listOf(1.0, 2.0)),
            listOf(listOf(100.0, 0.0), listOf(3.0, 4.0)),
            emptyList(),
        )
        coEvery { endpoint.predictedPath("token", request()) } returns found(segments)
        advanceTimeBy(42L)

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(42L)
    }

    @Test
    fun `no segments at all is a none`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns found(emptyList())

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
    }

    @Test
    fun `an answer is reused for 5 minutes, then asked again`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns found()
        val repo = createRepo()

        val first = repo.fetch("A1B2C3", "BAW256")
        first.shouldBeInstanceOf<PredictedPathResult.Found>()

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS - 1)
        repo.fetch("a1b2c3", "baw256") shouldBe first
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }

        advanceTimeBy(1L)
        val second = repo.fetch("A1B2C3", "BAW256")
        second.shouldBeInstanceOf<PredictedPathResult.Found>()
        second.fetchedAtElapsed shouldBe PredictedPathRepo.ANSWER_TTL_MS
        coVerify(exactly = 2) { endpoint.predictedPath(any(), any()) }
    }

    @Test
    fun `a none answer is reused for 5 minutes too`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } returns none()
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS - 1)
        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }

        advanceTimeBy(1L)
        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(PredictedPathRepo.ANSWER_TTL_MS)
        coVerify(exactly = 2) { endpoint.predictedPath(any(), any()) }
    }

    @Test
    fun `answers beyond 32 keys evict the oldest`() = runTest {
        coEvery { endpoint.predictedPath("token", any()) } returns none()
        val repo = createRepo()

        repeat(PredictedPathRepo.MAX_ANSWERS + 1) { i -> repo.fetch("A1B2C3", "BAW$i") }
        coVerify(exactly = PredictedPathRepo.MAX_ANSWERS + 1) { endpoint.predictedPath(any(), any()) }

        repo.fetch("A1B2C3", "BAW${PredictedPathRepo.MAX_ANSWERS}")
        coVerify(exactly = 1) { endpoint.predictedPath("token", request("BAW${PredictedPathRepo.MAX_ANSWERS}")) }

        repo.fetch("A1B2C3", "BAW0")
        coVerify(exactly = 2) { endpoint.predictedPath("token", request("BAW0")) }
    }

    @Test
    fun `errors are not stored`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } throws IOException("offline")
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(60_000L)

        coEvery { endpoint.predictedPath("token", request()) } returns found()
        repo.fetch("A1B2C3", "BAW256").shouldBeInstanceOf<PredictedPathResult.Found>()
        coVerify(exactly = 2) { endpoint.predictedPath("token", request()) }
    }

    @Test
    fun `an unexpected client error is unavailable for 60 seconds`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } throws ServerApiException(
            ServerCodes.INSTALLATION_RESTRICTED, 403,
        )

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(60_000L)
    }

    @Test
    fun `installation rate limit holds every key until retry-after`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            ServerCodes.INSTALLATION_RATE_EXCEEDED, 429, retryAfterSeconds = 120,
        )
        coEvery { endpoint.predictedPath("token", request("BAW257")) } returns found(callsign = "BAW257")
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(120_000L)
        repo.fetch("D4E5F6", "BAW257") shouldBe PredictedPathResult.Unavailable(120_000L)
        coVerify(exactly = 0) { endpoint.predictedPath(any(), request("BAW257", hex = "d4e5f6")) }

        advanceTimeBy(119_999L)
        repo.fetch("A1B2C3", "BAW257") shouldBe PredictedPathResult.Unavailable(120_000L)
        coVerify(exactly = 0) { endpoint.predictedPath(any(), request("BAW257")) }

        advanceTimeBy(1L)
        repo.fetch("A1B2C3", "BAW257").shouldBeInstanceOf<PredictedPathResult.Found>()
    }

    @Test
    fun `any 429 holds every key`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            "something_new", 429, retryAfterSeconds = 10,
        )
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(10_000L)
        repo.fetch("A1B2C3", "BAW257") shouldBe PredictedPathResult.Unavailable(10_000L)
        coVerify(exactly = 0) { endpoint.predictedPath(any(), request("BAW257")) }
    }

    @Test
    fun `app-wide codes hold every key whatever the status`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            ServerCodes.UPSTREAM_UNAVAILABLE, 503, retryAfterSeconds = 30,
        )
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(30_000L)
        repo.fetch("A1B2C3", "BAW257") shouldBe PredictedPathResult.Unavailable(30_000L)
        coVerify(exactly = 0) { endpoint.predictedPath(any(), request("BAW257")) }
    }

    @Test
    fun `a 503 holds only that key`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            "http_503", 503, retryAfterSeconds = 30,
        )
        coEvery { endpoint.predictedPath("token", request("BAW257")) } returns found(callsign = "BAW257")
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(30_000L)
        repo.fetch("A1B2C3", "BAW257").shouldBeInstanceOf<PredictedPathResult.Found>()

        advanceTimeBy(29_999L)
        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(30_000L)
        coVerify(exactly = 1) { endpoint.predictedPath("token", request("BAW256")) }

        advanceTimeBy(1L)
        coEvery { endpoint.predictedPath("token", request("BAW256")) } returns found()
        repo.fetch("A1B2C3", "BAW256").shouldBeInstanceOf<PredictedPathResult.Found>()
        coVerify(exactly = 2) { endpoint.predictedPath("token", request("BAW256")) }
    }

    @Test
    fun `a missing retry-after holds for 60 seconds`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            ServerCodes.INSTALLATION_RATE_EXCEEDED, 429,
        )
        coEvery { endpoint.predictedPath("token", request("BAW257")) } throws ServerApiException("http_503", 503)
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(60_000L)
        advanceTimeBy(60_000L)
        repo.fetch("A1B2C3", "BAW257") shouldBe PredictedPathResult.Unavailable(120_000L)
    }

    @Test
    fun `a zero retry-after holds for 60 seconds`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            "http_503", 503, retryAfterSeconds = 0,
        )
        coEvery { endpoint.predictedPath("token", request("BAW257")) } throws ServerApiException(
            ServerCodes.QUOTA_EXCEEDED, 429, retryAfterSeconds = 0,
        )
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(60_000L)
        repo.fetch("A1B2C3", "BAW257") shouldBe PredictedPathResult.Unavailable(60_000L)
    }

    @Test
    fun `tier_restricted refreshes access, is no answer and is asked again`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } throws ServerApiException(
            ServerCodes.TIER_RESTRICTED, 403,
        )
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
        runCurrent()
        coVerify(exactly = 1) { accessRepo.refreshThrottled("predicted-path-restricted") }

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(0L)
        coVerify(exactly = 2) { endpoint.predictedPath("token", request()) }
    }

    @Test
    fun `tier_restricted is a none from the time of the answer and is not remembered`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } throws ServerApiException(
            ServerCodes.TIER_RESTRICTED, 403,
        )
        advanceTimeBy(700L)
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(700L)

        repo.fetch("A1B2C3", "BAW256")
        coVerify(exactly = 2) { endpoint.predictedPath("token", request()) }
    }

    @Test
    fun `invalid_request is never asked again for that key`() = runTest {
        coEvery { endpoint.predictedPath("token", request("BAW256")) } throws ServerApiException(
            ServerCodes.INVALID_REQUEST, 400,
        )
        coEvery { endpoint.predictedPath("token", request("BAW257")) } returns found(callsign = "BAW257")
        val repo = createRepo()

        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(null)
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 10)
        repo.fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(null)
        coVerify(exactly = 1) { endpoint.predictedPath("token", request("BAW256")) }

        repo.fetch("A1B2C3", "BAW257").shouldBeInstanceOf<PredictedPathResult.Found>()
    }

    @Test
    fun `no request without a loaded access policy`() = runTest {
        accessState.value = null

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(null)

        coVerify { accessRepo.awaitLoaded() }
        noRequests()
    }

    @Test
    fun `no request when the access policy doesn't list predicted paths`() = runTest {
        accessState.value = mockk<AccessState> { every { offersPredictedPath } returns false }

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.None(null)

        coVerify { accessRepo.awaitLoaded() }
        noRequests()
    }

    @Test
    fun `invalid hex or callsign is never sent`() = runTest {
        val repo = createRepo()

        repo.fetch("XYZ123", "BAW256") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C", "BAW256") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "BAW-256") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "BAW256789") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "   ") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", null) shouldBe PredictedPathResult.None(null)

        noRequests()
    }

    @Test
    fun `a callsign that is not in airline format is never sent`() = runTest {
        val repo = createRepo()

        repo.fetch("A1B2C3", "N123AB") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "GLIDER1") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "BA256") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "DLHA") shouldBe PredictedPathResult.None(null)
        repo.fetch("A1B2C3", "123ABC") shouldBe PredictedPathResult.None(null)

        noRequests()
    }

    @Test
    fun `airline callsigns of 4 to 8 characters are sent`() = runTest {
        coEvery { endpoint.predictedPath("token", any()) } returns none()
        val repo = createRepo()

        repo.fetch("A1B2C3", "dlh9") shouldBe PredictedPathResult.None(0L)
        repo.fetch("A1B2C3", "DLH9A2BC") shouldBe PredictedPathResult.None(0L)

        coVerify(exactly = 1) { endpoint.predictedPath("token", request("DLH9")) }
        coVerify(exactly = 1) { endpoint.predictedPath("token", request("DLH9A2BC")) }
    }

    @Test
    fun `non-icao hex marker is accepted`() = runTest {
        coEvery { endpoint.predictedPath("token", request(hex = "~a1b2c3")) } returns found()

        createRepo().fetch("~A1B2C3", "BAW256").shouldBeInstanceOf<PredictedPathResult.Found>()
    }

    @Test
    fun `concurrent fetches for one key share one request`() = runTest {
        val answer = CompletableDeferred<PredictedPathResponse>()
        coEvery { endpoint.predictedPath("token", request()) } coAnswers { answer.await() }
        val repo = createRepo()

        val first = async { repo.fetch("A1B2C3", "BAW256") }
        val second = async { repo.fetch("a1b2c3", "baw256 ") }
        runCurrent()
        answer.complete(found())

        val firstResult = first.await()
        firstResult.shouldBeInstanceOf<PredictedPathResult.Found>()
        second.await() shouldBe firstResult
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }
    }

    @Test
    fun `a request whose every caller left while waiting for the session is not sent`() = runTest {
        val session = CompletableDeferred<Unit>()
        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            session.await()
            firstArg<suspend (String) -> Any>().invoke("token")
        }
        coEvery { endpoint.predictedPath("token", request()) } returns found()
        val repo = createRepo()

        val caller = launch { repo.fetch("A1B2C3", "BAW256") }
        runCurrent()
        caller.cancel()
        runCurrent()

        session.complete(Unit)
        runCurrent()

        noRequests()
    }

    @Test
    fun `a request is not sent when the offer was withdrawn while waiting for the session`() = runTest {
        val session = CompletableDeferred<Unit>()
        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            session.await()
            firstArg<suspend (String) -> Any>().invoke("token")
        }
        coEvery { endpoint.predictedPath("token", request()) } returns found()
        val repo = createRepo()

        val caller = async { repo.fetch("A1B2C3", "BAW256") }
        runCurrent()
        accessState.value = mockk<AccessState> { every { offersPredictedPath } returns false }
        session.complete(Unit)
        runCurrent()

        noRequests()
        caller.await().shouldBeInstanceOf<PredictedPathResult.None>()
    }

    @Test
    fun `one caller leaving while waiting for the session still sends the request for the other`() = runTest {
        val session = CompletableDeferred<Unit>()
        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            session.await()
            firstArg<suspend (String) -> Any>().invoke("token")
        }
        coEvery { endpoint.predictedPath("token", request()) } returns found()
        val repo = createRepo()

        val leaving = async { repo.fetch("A1B2C3", "BAW256") }
        val staying = async { repo.fetch("A1B2C3", "BAW256") }
        runCurrent()
        leaving.cancel()
        runCurrent()

        session.complete(Unit)
        runCurrent()

        staying.await().shouldBeInstanceOf<PredictedPathResult.Found>()
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }
    }

    @Test
    fun `session errors are left to the session manager`() = runTest {
        var escaped: ServerApiException? = null
        coEvery { sessionManager.authed<Any>(any()) } coAnswers {
            try {
                firstArg<suspend (String) -> Any>().invoke("token")
            } catch (e: ServerApiException) {
                escaped = e
                throw e
            }
        }
        coEvery { endpoint.predictedPath("token", request()) } throws ServerApiException(ServerCodes.EXPIRED, 401)

        createRepo().fetch("A1B2C3", "BAW256") shouldBe PredictedPathResult.Unavailable(60_000L)

        escaped?.code shouldBe ServerCodes.EXPIRED
    }

    @Test
    fun `cancellation of the request propagates`() = runTest {
        coEvery { endpoint.predictedPath("token", request()) } throws CancellationException("gone")

        shouldThrow<CancellationException> { createRepo().fetch("A1B2C3", "BAW256") }
    }
}

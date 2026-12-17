package eu.darken.apl.legs.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegCountResult
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.access.AccessState
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class RecentFlightsLoaderTest : BaseTest() {

    private val hex = MutableStateFlow<AircraftHex?>(HEX)
    private val visible = MutableStateFlow(false)
    private val access = MutableStateFlow<AccessState?>(null)

    private val legCalls = mutableListOf<String>()
    private val countCalls = mutableListOf<String>()
    private var onLegs: suspend (String) -> LegsResult = { ready(listOf(leg(1))) }
    private var onCount: suspend (String) -> LegCountResult = { LegCountResult.Ready(endedFlights = 4, ongoing = true, cutoff = 0L) }

    /** Like the repo, a ready list is kept and offered to [FlightLegsRepo.cachedLegs]. */
    private val cache = mutableMapOf<String, MutableStateFlow<LegsResult.Ready?>>()
    private fun cacheOf(hex: String) = cache.getOrPut(hex) { MutableStateFlow(null) }

    private val repo = mockk<FlightLegsRepo> {
        every { cachedLegs(any()) } answers { cacheOf(firstArg()) }
        every { listRefused(any()) } returns flowOf(false)
        coEvery { legs(any()) } coAnswers {
            val hex = firstArg<String>()
            legCalls += hex
            onLegs(hex).also { if (it is LegsResult.Ready) cacheOf(hex).value = it }
        }
        coEvery { count(any()) } coAnswers {
            countCalls += firstArg<String>()
            onCount(firstArg())
        }
    }

    private val pro = accessOf(listed = true, entitled = true)
    private val free = accessOf(listed = true, entitled = false)

    private fun accessOf(listed: Boolean, entitled: Boolean, count: Boolean = true) = mockk<AccessState>(relaxed = true) {
        every { hasHistoryLegs } returns listed
        every { offersHistoryLegs } returns (listed && entitled)
        every { offersHistoryLegCount } returns count
    }

    private fun leg(firstAt: Long, ongoing: Boolean = false) = FlightLeg(
        firstAt = firstAt,
        lastAt = firstAt + 1_000,
        pointCount = 10,
        ongoing = ongoing,
        departure = LegEnd(LegEvidence.OBSERVED, firstAt, null),
        arrival = if (ongoing) null else LegEnd(LegEvidence.OBSERVED, firstAt + 1_000, null),
        censoredStart = false,
        provisional = false,
        callsign = "DLH$firstAt",
    )

    private fun ready(legs: List<FlightLeg>, revision: String = "r1") = LegsResult.Ready(
        serverTime = 0L,
        cutoff = 0L,
        revision = revision,
        legs = legs,
        receivedAtElapsed = 0L,
    )

    private fun TestScope.loader(limit: Int? = RecentFlightsLoader.SHOWN_FLIGHTS): RecentFlightsLoader {
        val clock = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }
        return RecentFlightsLoader(backgroundScope, hex, visible, repo, access, clock, limit).also { loader ->
            backgroundScope.launch { loader.state.collect {} }
            runCurrent()
        }
    }

    private fun TestScope.statesOf(loader: RecentFlightsLoader): List<RecentFlightsUiState> {
        val states = mutableListOf<RecentFlightsUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { loader.state.collect { states += it } }
        return states
    }

    private fun TestScope.show(shown: Boolean = true) {
        visible.value = shown
        runCurrent()
    }

    @Test
    fun `without either operation the section is hidden and nothing is asked`() = runTest {
        val loader = loader()
        show()
        loader.state.value shouldBe RecentFlightsUiState.Hidden

        access.value = accessOf(listed = false, entitled = false, count = false)
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Hidden

        // Entitled without the list being listed, or the count alone without the list
        access.value = accessOf(listed = false, entitled = true, count = true)
        runCurrent()
        advanceTimeBy(10 * MINUTE)
        loader.state.value shouldBe RecentFlightsUiState.Hidden
        legCalls.shouldBeEmpty()
        countCalls.shouldBeEmpty()
    }

    @Test
    fun `free with ended flights shows the locked count and never asks for the list`() = runTest {
        access.value = free
        val loader = loader()
        show()

        loader.state.value shouldBe RecentFlightsUiState.Locked(4)
        countCalls shouldBe listOf(HEX)
        legCalls.shouldBeEmpty()
    }

    @Test
    fun `free without a count to show hides the section`() = runTest {
        access.value = free
        val loader = loader()
        show()
        val results = listOf(
            LegCountResult.Ready(endedFlights = 0, ongoing = true, cutoff = 0L),
            LegCountResult.NotReady,
            LegCountResult.Failed(retryAtElapsed = 30_000),
            LegCountResult.Failed(retryAtElapsed = null),
            LegCountResult.NotOffered,
        )
        results.forEachIndexed { i, result ->
            onCount = { result }
            hex.value = "AAAA0$i"
            runCurrent()
            withClue(result) { loader.state.value shouldBe RecentFlightsUiState.Hidden }
        }
    }

    @Test
    fun `pro shows the newest three flights, the ongoing one first`() = runTest {
        access.value = pro
        val legs = listOf(leg(1), leg(2), leg(3), leg(4), leg(5, ongoing = true))
        onLegs = { ready(legs, revision = "r7") }
        val loader = loader()
        show()

        loader.state.value shouldBe RecentFlightsUiState.Flights(
            hex = HEX,
            legs = listOf(legs[4], legs[3], legs[2]),
            revision = "r7",
            hasMore = true,
        )
        legCalls shouldBe listOf(HEX)
        countCalls.shouldBeEmpty()

        onLegs = { ready(legs.take(3)) }
        hex.value = OTHER
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Flights(OTHER, listOf(legs[2], legs[1], legs[0]), "r1", hasMore = false)
    }

    @Test
    fun `without a limit every flight is shown, the ongoing one first`() = runTest {
        access.value = pro
        val legs = listOf(leg(1), leg(2), leg(3), leg(4), leg(5, ongoing = true))
        onLegs = { ready(legs, revision = "r7") }
        val loader = loader(limit = null)
        show()

        loader.state.value shouldBe RecentFlightsUiState.Flights(
            hex = HEX,
            legs = listOf(legs[4], legs[3], legs[2], legs[1], legs[0]),
            revision = "r7",
            hasMore = false,
        )
        legCalls shouldBe listOf(HEX)
    }

    @Test
    fun `without a limit a cached list shows every flight too`() = runTest {
        access.value = pro
        val legs = listOf(leg(1), leg(2), leg(3), leg(4))
        cacheOf(HEX).value = ready(legs, revision = "cached")
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        val loader = loader(limit = null)
        show()

        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, legs.reversed(), "cached", hasMore = false)
    }

    @Test
    fun `pro without flights says so`() = runTest {
        access.value = pro
        onLegs = { ready(emptyList()) }
        val loader = loader()
        show()

        loader.state.value shouldBe RecentFlightsUiState.Empty
    }

    @Test
    fun `a used up allowance says so`() = runTest {
        access.value = pro
        onLegs = { LegsResult.AllowanceExhausted }
        val loader = loader()
        show()

        loader.state.value shouldBe RecentFlightsUiState.AllowanceExhausted
    }

    @Test
    fun `nothing is asked while the section isn't visible`() = runTest {
        access.value = pro
        val loader = loader()

        loader.state.value shouldBe RecentFlightsUiState.Loading
        advanceTimeBy(10 * MINUTE)
        access.value = free
        runCurrent()
        advanceTimeBy(10 * MINUTE)

        legCalls.shouldBeEmpty()
        countCalls.shouldBeEmpty()
    }

    @Test
    fun `not ready is asked again every 30 seconds while visible`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show()
        loader.state.value shouldBe RecentFlightsUiState.NotReady
        legCalls.size shouldBe 1

        advanceTimeBy(29_999)
        runCurrent()
        legCalls.size shouldBe 1
        advanceTimeBy(1)
        runCurrent()
        legCalls.size shouldBe 2

        show(false)
        advanceTimeBy(5 * MINUTE)
        legCalls.size shouldBe 2

        // Becoming visible again asks at once
        show()
        legCalls.size shouldBe 3
        loader.state.value shouldBe RecentFlightsUiState.NotReady

        onLegs = { ready(listOf(leg(1))) }
        advanceTimeBy(30_000)
        runCurrent()
        legCalls.size shouldBe 4
        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(leg(1)), "r1", hasMore = false)

        // A ready list is not polled
        advanceTimeBy(10 * MINUTE)
        legCalls.size shouldBe 4
    }

    @Test
    fun `not ready is given up 10 minutes after the first not ready answer`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show()

        advanceTimeBy(10 * MINUTE)
        runCurrent()
        // At 0, 30 s, ... and 10 min
        legCalls.size shouldBe 21

        advanceTimeBy(10 * MINUTE)
        legCalls.size shouldBe 21
        loader.state.value shouldBe RecentFlightsUiState.NotReady

        // Asked once more on becoming visible, without starting over
        show(false)
        show()
        advanceTimeBy(5 * MINUTE)
        legCalls.size shouldBe 22
    }

    @Test
    fun `a failure with a retry time can be retried`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = 30_000) }
        val loader = loader()
        show()
        loader.state.value shouldBe RecentFlightsUiState.Failed(retryable = true)

        // No polling of failures either
        advanceTimeBy(10 * MINUTE)
        legCalls.size shouldBe 1

        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        loader.retry()
        runCurrent()
        legCalls.size shouldBe 2
        loader.state.value shouldBe RecentFlightsUiState.Loading

        answer.complete(ready(listOf(leg(1))))
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(leg(1)), "r1", hasMore = false)
    }

    @Test
    fun `a failure without a retry time can't be retried`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = null) }
        val loader = loader()
        show()

        loader.state.value shouldBe RecentFlightsUiState.Failed(retryable = false)
    }

    @Test
    fun `access changing while visible switches between list and count`() = runTest {
        access.value = pro
        val loader = loader()
        show()
        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(leg(1)), "r1", hasMore = false)

        access.value = free
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Locked(4)
        countCalls shouldBe listOf(HEX)

        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        access.value = pro
        runCurrent()
        legCalls.size shouldBe 2
        answer.complete(ready(listOf(leg(1), leg(2)), revision = "r2"))
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(leg(2), leg(1)), "r2", hasMore = false)

        access.value = accessOf(listed = false, entitled = false, count = false)
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Hidden
    }

    @Test
    fun `a hex change drops the previous aircraft's flights and its late answer`() = runTest {
        access.value = pro
        val first = CompletableDeferred<LegsResult>()
        val second = CompletableDeferred<LegsResult>()
        onLegs = { if (it == HEX) first.await() else second.await() }
        val loader = loader()
        val states = statesOf(loader)
        show()
        legCalls shouldBe listOf(HEX)

        hex.value = OTHER
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Loading
        legCalls shouldBe listOf(HEX, OTHER)

        first.complete(ready(listOf(leg(1)), revision = "old"))
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Loading

        second.complete(ready(listOf(leg(7)), revision = "new"))
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Flights(OTHER, listOf(leg(7)), "new", hasMore = false)
        states.filterIsInstance<RecentFlightsUiState.Flights>().map { it.revision } shouldNotContain "old"

        // No hex, no section
        hex.value = null
        runCurrent()
        loader.state.value shouldBe RecentFlightsUiState.Hidden
    }

    @Test
    fun `a cached list shows at once on expanding again while it is asked for again`() = runTest {
        access.value = pro
        val loader = loader()
        show()
        val flights = RecentFlightsUiState.Flights(HEX, listOf(leg(1)), "r1", hasMore = false)
        loader.state.value shouldBe flights
        show(false)

        val states = statesOf(loader)
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        show()

        legCalls.size shouldBe 2
        states.distinct() shouldBe listOf(flights)

        // A later failure leaves the list
        answer.complete(LegsResult.Failed(retryAtElapsed = 30_000))
        runCurrent()
        loader.state.value shouldBe flights
    }

    @Test
    fun `a shown list keeps retrying a not ready answer while visible`() = runTest {
        access.value = pro
        val cachedFlights = RecentFlightsUiState.Flights(HEX, listOf(leg(1)), "r1", hasMore = false)
        cacheOf(HEX).value = ready(listOf(leg(1)), revision = "r1")
        var call = 0
        onLegs = {
            call++
            if (call == 1) LegsResult.NotReady else ready(listOf(leg(1), leg(2)), revision = "r2")
        }
        val loader = loader()
        show()
        loader.state.value shouldBe cachedFlights
        legCalls.size shouldBe 1

        advanceTimeBy(31_000)
        runCurrent()

        withClue("legs() calls after 31 s visible") { legCalls.size shouldBe 2 }
        loader.state.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(leg(2), leg(1)), "r2", hasMore = false)
    }

    @Test
    fun `a not entitled answer hides cached rows`() = runTest {
        access.value = pro
        cacheOf(HEX).value = ready(listOf(leg(1)), revision = "r1")
        onLegs = { LegsResult.NotEntitled }
        val loader = loader()
        show()
        legCalls.size shouldBe 1

        loader.state.value shouldBe RecentFlightsUiState.Hidden
    }

    @Test
    fun `a list cached before the section first shows is used for a new aircraft too`() = runTest {
        access.value = pro
        cacheOf(OTHER).value = ready(listOf(leg(3)), revision = "cached")
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        val loader = loader()
        show()
        hex.value = OTHER
        runCurrent()

        loader.state.value shouldBe RecentFlightsUiState.Flights(OTHER, listOf(leg(3)), "cached", hasMore = false)
    }

    companion object {
        private const val HEX = "3C6444"
        private const val OTHER = "4CA2B1"
        private const val MINUTE = 60_000L
    }
}

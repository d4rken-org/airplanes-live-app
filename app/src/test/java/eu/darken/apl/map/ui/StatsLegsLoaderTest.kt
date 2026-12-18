package eu.darken.apl.map.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.access.AccessState
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class StatsLegsLoaderTest : BaseTest() {

    private val sessionOne = Any()
    private val sessionTwo = Any()

    private val key = MutableStateFlow<StatsLegsKey?>(null)
    private val replay = MutableStateFlow<Any?>(null)
    private val access = MutableStateFlow<AccessState?>(null)
    private val visible = MutableStateFlow(true)

    private val legCalls = mutableListOf<String>()
    private var onLegs: suspend (String) -> LegsResult = { ready(it) }
    private var refreshes = 0
    private var onRefresh: () -> Unit = {}

    /** Like the repo, a ready list is kept and offered to [FlightLegsRepo.cachedLegs]. */
    private val cache = mutableMapOf<String, MutableStateFlow<LegsResult.Ready?>>()
    private fun cacheOf(hex: String) = cache.getOrPut(hex) { MutableStateFlow(null) }

    private val refusals = mutableMapOf<String, MutableStateFlow<Boolean>>()
    private fun refusedOf(hex: String) = refusals.getOrPut(hex) { MutableStateFlow(false) }

    private val repo = mockk<FlightLegsRepo> {
        every { cachedLegs(any()) } answers { cacheOf(firstArg()) }
        every { listRefused(any()) } answers { refusedOf(firstArg()) }
        coEvery { legs(any()) } coAnswers {
            val hex = firstArg<String>()
            legCalls += hex
            onLegs(hex).also { if (it is LegsResult.Ready) cacheOf(hex).value = it }
        }
    }

    private fun accessOf(listed: Boolean, entitled: Boolean) = mockk<AccessState>(relaxed = true) {
        every { hasHistoryLegs } returns listed
        every { offersHistoryLegs } returns (listed && entitled)
    }

    private val pro = accessOf(listed = true, entitled = true)

    private fun leg(firstAt: Long) = FlightLeg(
        firstAt = firstAt,
        lastAt = firstAt + 1_000,
        pointCount = 10,
        ongoing = false,
        departure = LegEnd(LegEvidence.OBSERVED, firstAt, null),
        arrival = LegEnd(LegEvidence.OBSERVED, firstAt + 1_000, null),
        censoredStart = false,
        provisional = false,
        callsign = "DLH$firstAt",
    )

    private fun legsOf(hex: String) = listOf(leg(if (hex == HEX) 1L else 2L))

    private fun ready(hex: String, revision: String = "r1") = LegsResult.Ready(
        serverTime = 0L,
        cutoff = 0L,
        revision = revision,
        legs = legsOf(hex),
        receivedAtElapsed = 0L,
    )

    private fun shown(hex: String, revision: String = "r1") = StatsLegs.Ready(hex, revision, 0L, legsOf(hex))

    private fun TestScope.loader(): StatsLegsLoader {
        val clock = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }
        val refresh: suspend () -> Unit = {
            refreshes++
            onRefresh()
        }
        return StatsLegsLoader(backgroundScope, key, repo, access, clock, refresh, shown = replay, visible = visible).also { loader ->
            backgroundScope.launch { loader.state.collect {} }
            runCurrent()
        }
    }

    /** Like [loader], without a collector of its own. */
    private fun TestScope.bareLoader(): StatsLegsLoader {
        val clock = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }
        return StatsLegsLoader(backgroundScope, key, repo, access, clock, { refreshes++ })
    }

    private fun TestScope.show(session: Any?, hex: String = HEX) {
        key.value = session?.let { StatsLegsKey(it, hex) }
        runCurrent()
    }

    @Test
    fun `nothing highlighted is off and asks nothing`() = runTest {
        access.value = pro
        val loader = loader()

        loader.state.value shouldBe StatsLegs.Off
        advanceTimeBy(10 * MINUTE)
        legCalls.shouldBeEmpty()
    }

    @Test
    fun `one fetch per session and aircraft, also when switching back`() = runTest {
        access.value = pro
        val loader = loader()

        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX)
        show(sessionOne, OTHER)
        loader.state.value shouldBe shown(OTHER)
        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX)

        legCalls shouldBe listOf(HEX, OTHER)
    }

    @Test
    fun `stats off and on again show the remembered list without asking`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)
        legCalls shouldBe listOf(HEX)

        show(null)
        loader.state.value shouldBe StatsLegs.Off
        show(sessionOne)

        loader.state.value shouldBe shown(HEX)
        legCalls shouldBe listOf(HEX)
    }

    @Test
    fun `a new replay session asks again`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)
        show(sessionTwo)

        legCalls shouldBe listOf(HEX, HEX)
        loader.state.value shouldBe shown(HEX)

        // The first session's memory went with it
        show(sessionOne)
        legCalls shouldBe listOf(HEX, HEX, HEX)
    }

    @Test
    fun `a ready list is never asked again on a timer`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        advanceTimeBy(60 * MINUTE)
        legCalls shouldBe listOf(HEX)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `not ready becomes ready after the wait`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.NotReady
        legCalls.size shouldBe 1

        onLegs = { ready(it) }
        advanceTimeBy(FlightLegsRepo.NOT_READY_WAIT_MS - 1)
        runCurrent()
        legCalls.size shouldBe 1
        advanceTimeBy(1)
        runCurrent()

        legCalls.size shouldBe 2
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `not ready is asked again every 30 seconds without giving up, Retry asks at once`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show(sessionOne)

        advanceTimeBy(20 * MINUTE)
        runCurrent()
        // At 0, 30 s, ... and 20 min
        legCalls.size shouldBe 41
        loader.state.value shouldBe StatsLegs.NotReady

        onLegs = { ready(it) }
        loader.retry()
        runCurrent()
        legCalls.size shouldBe 42
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `not ready is no longer asked once stats are off`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        loader()
        show(sessionOne)
        legCalls.size shouldBe 1

        show(null)
        advanceTimeBy(10 * MINUTE)

        legCalls.size shouldBe 1
    }

    @Test
    fun `F22 not ready is not asked again while the screen is gone, and is once it is back`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show(sessionOne)
        legCalls.size shouldBe 1

        visible.value = false
        advanceTimeBy(10 * MINUTE)
        runCurrent()
        legCalls.size shouldBe 1

        onLegs = { ready(it) }
        visible.value = true
        runCurrent()

        legCalls.size shouldBe 2
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `F22 a failure with a retry time while the screen is gone waits for it to be back`() = runTest {
        access.value = pro
        visible.value = false
        onLegs = { LegsResult.Failed(retryAtElapsed = 45_000) }
        val loader = loader()
        show(sessionOne)
        legCalls.size shouldBe 1
        loader.state.value shouldBe StatsLegs.Failed(retryable = true)

        onLegs = { ready(it) }
        advanceTimeBy(10 * MINUTE)
        runCurrent()
        legCalls.size shouldBe 1

        visible.value = true
        runCurrent()

        legCalls.size shouldBe 2
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `F7 a list not ready for 15 minutes becomes ready without Retry`() = runTest {
        access.value = pro
        onLegs = { if (testScheduler.currentTime < 15 * MINUTE) LegsResult.NotReady else ready(it) }
        val loader = loader()
        show(sessionOne)

        advanceTimeBy(30 * MINUTE)
        runCurrent()

        withClue("legs() calls: ${legCalls.size}") { loader.state.value shouldBe shown(HEX) }
    }

    @Test
    fun `a failure with a retry time is asked again at that time`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = 45_000) }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.Failed(retryable = true)

        onLegs = { ready(it) }
        advanceTimeBy(44_999)
        runCurrent()
        legCalls.size shouldBe 1
        advanceTimeBy(1)
        runCurrent()

        legCalls.size shouldBe 2
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `a failure without a retry time waits for Retry`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = null) }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.Failed(retryable = false)

        advanceTimeBy(10 * MINUTE)
        legCalls.size shouldBe 1

        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        loader.retry()
        runCurrent()
        legCalls.size shouldBe 2
        loader.state.value shouldBe StatsLegs.Loading

        answer.complete(ready(HEX))
        runCurrent()
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `a used up allowance waits for Retry or an access change`() = runTest {
        access.value = pro
        onLegs = { LegsResult.AllowanceExhausted }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.AllowanceExhausted

        advanceTimeBy(60 * MINUTE)
        legCalls.size shouldBe 1

        loader.retry()
        runCurrent()
        legCalls.size shouldBe 2
        loader.state.value shouldBe StatsLegs.AllowanceExhausted

        onLegs = { ready(it) }
        access.value = accessOf(listed = true, entitled = true)
        runCurrent()
        legCalls.size shouldBe 3
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `a not entitled answer waits for Retry`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotEntitled }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.NotEntitled

        advanceTimeBy(60 * MINUTE)
        legCalls.size shouldBe 1

        onLegs = { ready(it) }
        loader.retry()
        runCurrent()
        legCalls.size shouldBe 2
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `F5 Retry without the entitlement refreshes access rather than asking for the list`() = runTest {
        access.value = accessOf(listed = true, entitled = false)
        // What the repo answers for a tier without the list
        onLegs = { LegsResult.NotEntitled }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.NotEntitled

        loader.retry()
        runCurrent()

        withClue("(access refreshes, legs() calls)") { (refreshes to legCalls.toList()) shouldBe (1 to emptyList<String>()) }
    }

    @Test
    fun `Retry after the server refused the list asks again without showing the refused list meanwhile`() = runTest {
        access.value = pro
        cacheOf(HEX).value = ready(HEX, revision = "r0")
        onLegs = { LegsResult.NotEntitled }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.NotEntitled

        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        loader.retry()
        runCurrent()

        legCalls.size shouldBe 2
        refreshes shouldBe 0
        loader.state.value shouldBe StatsLegs.Loading

        answer.complete(ready(HEX))
        runCurrent()
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `without the list listed nothing is asked and Retry refreshes access`() = runTest {
        access.value = accessOf(listed = false, entitled = false)
        onRefresh = { access.value = pro }
        val loader = loader()
        show(sessionOne)
        loader.state.value shouldBe StatsLegs.NotListed

        advanceTimeBy(10 * MINUTE)
        legCalls.shouldBeEmpty()

        loader.retry()
        runCurrent()

        refreshes shouldBe 1
        legCalls shouldBe listOf(HEX)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `a newer revision from the cache replaces the shown and the remembered list`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        cacheOf(HEX).value = ready(HEX, revision = "r2")
        runCurrent()
        loader.state.value shouldBe shown(HEX, revision = "r2")

        show(sessionOne, OTHER)
        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX, revision = "r2")
        legCalls shouldBe listOf(HEX, OTHER)
    }

    @Test
    fun `an eviction from the cache changes nothing`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        cacheOf(HEX).value = null
        runCurrent()
        loader.state.value shouldBe shown(HEX)

        show(sessionOne, OTHER)
        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX)
        legCalls shouldBe listOf(HEX, OTHER)
    }

    @Test
    fun `a later error keeps a ready list`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        val answers = listOf(LegsResult.NotReady, LegsResult.Failed(retryAtElapsed = 30_000), LegsResult.AllowanceExhausted)
        answers.forEach { answer ->
            onLegs = { answer }
            loader.retry()
            runCurrent()
            loader.state.value shouldBe shown(HEX)
        }

        // Nor is it asked again on a timer afterwards
        advanceTimeBy(60 * MINUTE)
        legCalls.size shouldBe 4
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `a refusal replaces a ready list and forgets it`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        cacheOf(HEX).value = null
        refusedOf(HEX).value = true
        runCurrent()
        loader.state.value shouldBe StatsLegs.NotEntitled
        advanceTimeBy(60 * MINUTE)
        legCalls shouldBe listOf(HEX)

        show(sessionOne, OTHER)
        show(sessionOne, HEX)
        legCalls shouldBe listOf(HEX, OTHER, HEX)
    }

    @Test
    fun `a downgrade replaces a ready list and access gaining it again asks again`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        access.value = accessOf(listed = true, entitled = false)
        runCurrent()
        loader.state.value shouldBe StatsLegs.NotEntitled

        access.value = pro
        runCurrent()
        legCalls shouldBe listOf(HEX, HEX)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `the list no longer listed shows not listed and forgets it, also while stats are off`() = runTest {
        access.value = pro
        val loader = loader()
        show(sessionOne)

        access.value = accessOf(listed = false, entitled = false)
        runCurrent()
        loader.state.value shouldBe StatsLegs.NotListed

        show(null)
        access.value = pro
        runCurrent()
        show(sessionOne, OTHER)
        access.value = accessOf(listed = false, entitled = false)
        runCurrent()
        access.value = pro
        runCurrent()
        legCalls shouldBe listOf(HEX, OTHER, OTHER)

        show(null)
        access.value = accessOf(listed = true, entitled = false)
        runCurrent()
        access.value = pro
        runCurrent()
        show(sessionOne, OTHER)
        legCalls shouldBe listOf(HEX, OTHER, OTHER, OTHER)
        loader.state.value shouldBe shown(OTHER)
    }

    @Test
    fun `F3 the last collector leaving while the list is asked does not ask again when one comes back`() = runTest {
        access.value = pro
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        val loader = bareLoader()
        key.value = StatsLegsKey(sessionOne, HEX)

        val first = backgroundScope.launch { loader.state.collect {} }
        runCurrent()
        legCalls shouldBe listOf(HEX)
        first.cancel()
        runCurrent()
        backgroundScope.launch { loader.state.collect {} }
        runCurrent()
        answer.complete(ready(HEX))
        runCurrent()

        withClue("legs() calls") { legCalls shouldBe listOf(HEX) }
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `F3 switching to another aircraft and back while the list is asked does not ask again`() = runTest {
        access.value = pro
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { if (it == HEX) answer.await() else ready(it) }
        val loader = loader()

        show(sessionOne, HEX)
        show(sessionOne, OTHER)
        show(sessionOne, HEX)
        answer.complete(ready(HEX))
        runCurrent()

        withClue("legs() calls") { legCalls.filter { it == HEX } shouldBe listOf(HEX) }
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `stats off and on again while the list is asked does not ask again`() = runTest {
        access.value = pro
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        val loader = loader()

        show(sessionOne)
        show(null)
        show(sessionOne)
        answer.complete(ready(HEX))
        runCurrent()

        legCalls shouldBe listOf(HEX)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `F21 a newer revision answering the request joined after switching back replaces the cached list shown`() = runTest {
        access.value = pro
        replay.value = sessionOne
        // The repo's cached list, older than what the request will answer
        cacheOf(HEX).value = ready(HEX, revision = "r1")
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { if (it == HEX) answer.await() else ready(it) }
        val loader = loader()

        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX, revision = "r1")
        show(sessionOne, OTHER)
        show(sessionOne, HEX)
        loader.state.value shouldBe shown(HEX, revision = "r1")

        // The fake repo publishes r2 to cachedLegs inside legs(); the shared request remembers r2 right after,
        // before the cache collector is dispatched
        answer.complete(ready(HEX, revision = "r2"))
        runCurrent()

        withClue("legs() calls") { legCalls.filter { it == HEX } shouldBe listOf(HEX) }
        loader.state.value shouldBe shown(HEX, revision = "r2")
    }

    @Test
    fun `F21 a newer revision answering the request joined after Stats off and on replaces the cached list shown`() = runTest {
        access.value = pro
        replay.value = sessionOne
        cacheOf(HEX).value = ready(HEX, revision = "r1")
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { answer.await() }
        val loader = loader()

        show(sessionOne)
        loader.state.value shouldBe shown(HEX, revision = "r1")
        show(null)
        show(sessionOne)
        loader.state.value shouldBe shown(HEX, revision = "r1")

        answer.complete(ready(HEX, revision = "r2"))
        runCurrent()

        withClue("legs() calls") { legCalls shouldBe listOf(HEX) }
        loader.state.value shouldBe shown(HEX, revision = "r2")
    }

    @Test
    fun `an answer arriving while another aircraft is shown is remembered for its session`() = runTest {
        access.value = pro
        val answer = CompletableDeferred<LegsResult>()
        onLegs = { if (it == HEX) answer.await() else ready(it) }
        val loader = loader()

        show(sessionOne, HEX)
        show(sessionOne, OTHER)
        answer.complete(ready(HEX))
        runCurrent()
        // Long past the repo's reuse of a ready answer
        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS + 1)
        show(sessionOne, HEX)

        legCalls shouldBe listOf(HEX, OTHER)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `stats off and on within the shown replay keep its lists, closing the replay releases them`() = runTest {
        access.value = pro
        replay.value = sessionOne
        val loader = loader()
        show(sessionOne)
        show(null)
        show(sessionOne)
        legCalls shouldBe listOf(HEX)

        show(null)
        replay.value = null
        runCurrent()
        show(sessionOne)

        legCalls shouldBe listOf(HEX, HEX)
        loader.state.value shouldBe shown(HEX)
    }

    @Test
    fun `closing the replay cancels its list request in flight`() = runTest {
        access.value = pro
        replay.value = sessionOne
        var cancelled = false
        onLegs = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        loader()
        show(sessionOne)
        show(null)
        legCalls shouldBe listOf(HEX)
        cancelled shouldBe false

        replay.value = null
        runCurrent()

        cancelled shouldBe true
    }

    @Test
    fun `F23 a ready list published while a failure waits for the screen is not asked again once it is back`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = testScheduler.currentTime + 30_000) }
        val loader = loader()
        show(sessionOne)
        legCalls.size shouldBe 1
        loader.state.value shouldBe StatsLegs.Failed(retryable = true)

        visible.value = false
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        // Another screen's list for the same aircraft, before the retry time
        cacheOf(HEX).value = ready(HEX, revision = "r2")
        runCurrent()
        loader.state.value shouldBe shown(HEX, revision = "r2")

        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS + 1)
        runCurrent()
        visible.value = true
        runCurrent()

        withClue("(state, legs() calls)") {
            (loader.state.value to legCalls.toList()) shouldBe (shown(HEX, revision = "r2") to listOf(HEX))
        }
    }

    @Test
    fun `F23 a ready list published while not ready waits for the screen is not asked again once it is back`() = runTest {
        access.value = pro
        onLegs = { LegsResult.NotReady }
        val loader = loader()
        show(sessionOne)
        legCalls.size shouldBe 1
        loader.state.value shouldBe StatsLegs.NotReady

        visible.value = false
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        // Another screen's list for the same aircraft, before the not-ready wait ends
        cacheOf(HEX).value = ready(HEX, revision = "r2")
        runCurrent()
        loader.state.value shouldBe shown(HEX, revision = "r2")

        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS + 1)
        runCurrent()
        visible.value = true
        runCurrent()

        withClue("(state, legs() calls)") {
            (loader.state.value to legCalls.toList()) shouldBe (shown(HEX, revision = "r2") to listOf(HEX))
        }
    }

    companion object {
        private const val HEX = "3C6444"
        private const val OTHER = "4CA2B1"
        private const val MINUTE = 60_000L
    }
}

package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftSourceTest.Companion.DAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.HistoryTrackAssembly
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.ReplayWindow
import eu.darken.apl.map.core.StaticReplaySource
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds

class AircraftHistorySessionsTest : BaseTest() {

    @Test
    fun `the aircraft history window starts at the UTC hour 7 days back and ends now`() {
        val now = Instant.parse("2026-11-15T14:37:12.345Z")

        aircraftHistoryWindow(now) shouldBe ReplayWindow(
            Instant.parse("2026-11-08T14:00:00.000Z").toEpochMilli(),
            now.toEpochMilli(),
        )
    }

    // A held opening with the flight list's point check

    private val utc = ZoneOffset.UTC
    private val server = FakeTracksServer()

    private var virtualTime: () -> Long = { 0L }
    private val clock = mockk<ServerClock>().also {
        every { it.elapsed() } answers { virtualTime() }
        every { it.now() } answers { Instant.ofEpochMilli(NOW + virtualTime()) }
    }
    private val store = HistoryStore(clock)
    private val access = MutableStateFlow<AccessState?>(
        mockk<AccessState>().also {
            every { it.offersHistoryTracks } returns true
            every { it.resetsAt } returns Instant.ofEpochMilli(1_794_787_200_000L)
            every { it.tier } returns AccessState.Tier.FREE
            every { it.allowanceScope } returns "principal"
        }
    )
    private val accessRepo = mockk<AccessRepo>().also { every { it.state } returns access }
    private var liveActive = 0

    private val live = MapAircraftProvider.Frame(
        traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
        selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
        tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
    )

    /** Collected as the screen does, every session it publishes recorded with its cursor then. */
    private fun TestScope.collectedFrames(published: MutableList<Pair<MapFrames.Replay, Long>>): MapFrames {
        virtualTime = { testScheduler.currentTime }
        val provider = mockk<MapAircraftProvider>(relaxed = true) {
            every { frames } returns flow {
                liveActive++
                try {
                    emit(live)
                    awaitCancellation()
                } finally {
                    liveActive--
                }
            }
        }
        val frames = MapFrames(provider, clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { frames.frames.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            frames.replay.filterNotNull().collect { published += it to it.state.value.cursor }
        }
        runCurrent()
        return frames
    }

    private fun source() = AircraftSource(
        hexes = listOf("AAAAAA"),
        highlight = "AAAAAA",
        window = WINDOW,
        zone = utc,
        clip = HistoryTrackAssembly.Clip.AIRCRAFT,
        repo = server.repo,
        store = store,
        accessRepo = accessRepo,
        serverClock = clock,
    )

    // Positions at 00:10, 00:11 and 00:12, the flight departs at 23:40 the day before
    private val leg = TODAY + 10 * MINUTE..TODAY + 12 * MINUTE
    private val departure = TODAY - 20 * MINUTE

    private suspend fun openChecked(
        frames: MapFrames,
        source: AircraftSource = source(),
        at: Long = departure,
        check: suspend (List<TrailPoint>) -> Boolean,
    ) = openAircraftSessionChecked(frames, source, "AAAAAA", 30.seconds, at, leg, check)

    @Test
    fun `a passing check publishes once, paused at the departure on its own day`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        var checked: List<Long>? = null

        val opening = openChecked(frames) { points ->
            checked = points.map { it.observedAt }
            points.size == 3
        }

        checked shouldBe leg.step(MINUTE).toList()
        val replay = opening.shouldBeInstanceOf<CheckedSessionOpening.Opened>().replay
        published.map { it.second } shouldBe listOf(departure)
        published.single().first shouldBe replay
        replay.state.value.cursor shouldBe departure
        replay.state.value.day shouldBe LocalDate.of(2026, 11, 14)
        frames.replay.value shouldBe replay
        server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY, TODAY + HOUR),
            Triple(listOf("aaaaaa"), TODAY - DAY, TODAY),
        )
    }

    @Test
    fun `a passing check commits once, while the hold still keeps the map, then publishes`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        // What the map showed and whether it was held at each commit
        val commits = mutableListOf<Pair<MapFrames.Replay?, Boolean>>()

        val opening = openAircraftSessionChecked(
            frames = frames,
            source = source(),
            highlight = "AAAAAA",
            timeout = 30.seconds,
            at = departure,
            range = leg,
            check = { true },
            onPassed = { commits += frames.replay.value to frames.opening.value },
        )

        val replay = opening.shouldBeInstanceOf<CheckedSessionOpening.Opened>().replay
        commits shouldBe listOf(null to true)
        published.map { it.first } shouldBe listOf(replay)
    }

    @Test
    fun `Back while a passed opening loads its time drops it without committing`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        server.gated = true
        var commits = 0

        val opening = backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
            openAircraftSessionChecked(
                frames = frames,
                source = source(),
                highlight = "AAAAAA",
                timeout = 30.seconds,
                at = departure,
                range = leg,
                check = { true },
                onPassed = { commits++ },
            )
        }
        runCurrent()
        // The checked hour
        server.permit()
        runCurrent()
        // The departure's day, loaded only once the check passed, waits at the gate
        server.requests.map { it.from } shouldBe listOf(TODAY, TODAY - DAY)
        frames.opening.value shouldBe true

        val back = frames.backFromOpening()
        server.open()
        runCurrent()

        back shouldBe MapFrames.OpeningBack.RELEASED
        opening.isCompleted shouldBe true
        opening.await() shouldBe CheckedSessionOpening.Dropped
        commits shouldBe 0
        published shouldBe emptyList()
        frames.replay.value shouldBe null
        frames.opening.value shouldBe false
    }

    @Test
    fun `a failing check publishes nothing and the live map shows again`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        liveActive shouldBe 1

        openChecked(frames) { it.size == 4 } shouldBe CheckedSessionOpening.Mismatch
        runCurrent()

        published shouldBe emptyList()
        frames.replay.value shouldBe null
        frames.opening.value shouldBe false
        liveActive shouldBe 1
        // Nothing loaded for the departure
        server.requests.size shouldBe 1
    }

    @Test
    fun `a failing check leaves the history behind the hold shown`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        val earlier = frames.publish(utc, WINDOW.from, WINDOW.until, cursor = TODAY + 5 * HOUR, source = StaticReplaySource())
        runCurrent()
        liveActive shouldBe 0

        openChecked(frames) { false } shouldBe CheckedSessionOpening.Mismatch
        runCurrent()

        published.map { it.first } shouldBe listOf(earlier)
        frames.replay.value shouldBe earlier
        frames.opening.value shouldBe false
        earlier.state.value.cursor shouldBe TODAY + 5 * HOUR
        liveActive shouldBe 0
    }

    @Test
    fun `positions that don't load are not checked and nothing is published`() = runTest {
        server.script = { throw IOException("offline") }
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        var checks = 0

        openChecked(frames) {
            checks++
            true
        } shouldBe CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        runCurrent()

        checks shouldBe 0
        published shouldBe emptyList()
        frames.replay.value shouldBe null
        liveActive shouldBe 1
    }

    private suspend fun TestScope.refusedOpening(code: String, status: Int): CheckedSessionOpening.NotEstablished {
        server.script = { throw ServerApiException(code = code, status = status) }
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        val result = openChecked(frames) { true }
        runCurrent()

        published shouldBe emptyList()
        frames.replay.value shouldBe null
        return result.shouldBeInstanceOf<CheckedSessionOpening.NotEstablished>()
    }

    @Test
    fun `positions the server refuses for the daily limit say the limit is reached`() = runTest {
        refusedOpening(ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 429).reason shouldBe
            NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED
    }

    @Test
    fun `positions the server refuses for the tier say there is no access`() = runTest {
        refusedOpening(ServerCodes.TIER_RESTRICTED, 403).reason shouldBe NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS
    }

    @Test
    fun `positions the server refuses for an outdated app ask for the update`() = runTest {
        refusedOpening(ServerCodes.APP_UPDATE_REQUIRED, 426).reason shouldBe
            NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED
    }

    @Test
    fun `positions whose loading stands still fail without a problem`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        server.gated = true
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        val source = source()

        openChecked(frames, source) { true } shouldBe
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        runCurrent()

        source.problem.value shouldBe ReplaySource.Problem.NONE
        published shouldBe emptyList()
        frames.replay.value shouldBe null
        liveActive shouldBe 1
    }

    @Test
    fun `a second checked opening while the first is held drops the first, only the second publishes`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        server.gated = true
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        var firstChecked = false
        val first = backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
            openChecked(frames) {
                firstChecked = true
                true
            }
        }
        runCurrent()
        server.requests.size shouldBe 1

        val later = departure - 10 * MINUTE
        val second = backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) { openChecked(frames, at = later) { it.size == 3 } }
        runCurrent()
        server.open()
        repeat(10) { server.permit() }
        runCurrent()

        first.await() shouldBe CheckedSessionOpening.Dropped
        firstChecked shouldBe false
        val replay = second.await().shouldBeInstanceOf<CheckedSessionOpening.Opened>().replay
        published shouldBe listOf(replay to later)
        frames.replay.value shouldBe replay
    }
}

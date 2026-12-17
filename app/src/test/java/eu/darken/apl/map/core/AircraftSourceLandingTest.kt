package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftSourceTest.Companion.DAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.time.ZoneOffset

/** Where [MapFrames.showDay] puts the cursor of a session whose [AircraftSource] loads the day only once it is shown. */
class AircraftSourceLandingTest : BaseTest() {

    private val zone = ZoneOffset.UTC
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
            every { it.offersHistoryAreaTracks } returns true
            every { it.resetsAt } returns Instant.ofEpochMilli(1_794_787_200_000L)
            every { it.tier } returns AccessState.Tier.FREE
            every { it.allowanceScope } returns "principal"
        }
    )
    private val accessRepo = mockk<AccessRepo>().also { every { it.state } returns access }

    private val yesterdayStart = TODAY - DAY
    private val twoDaysBackStart = TODAY - 2 * DAY

    private fun TestScope.source(hexes: List<String>, highlight: String?): AircraftSource {
        virtualTime = { testScheduler.currentTime }
        return AircraftSource(
            hexes = hexes,
            highlight = highlight,
            window = WINDOW,
            zone = zone,
            clip = HistoryTrackAssembly.Clip.AIRCRAFT,
            repo = server.repo,
            store = store,
            accessRepo = accessRepo,
            serverClock = clock,
        )
    }

    /** Published with [source] paused at [cursor], the source running as it does while the frames are collected. */
    private fun TestScope.session(source: AircraftSource, cursor: Long): Pair<MapFrames, MapFrames.Replay> {
        val frames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        val replay = frames.publish(zone, WINDOW.from, WINDOW.until, cursor, source.snapshot(source.highlight), source = source)
        backgroundScope.launch { source.run(frames, replay) }
        runCurrent()
        return frames to replay
    }

    private val MapFrames.Replay.today get() = days.last()
    private val MapFrames.Replay.yesterday get() = days[days.size - 2]
    private val MapFrames.Replay.twoDaysBack get() = days[days.size - 3]

    @Test
    fun `the previous day shows at once at its start, then at the aircraft's first position once its hours loaded`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 15 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true

        frames.showDay(replay, replay.yesterday)

        replay.state.value.let {
            it.day shouldBe replay.yesterday
            it.cursor shouldBe yesterdayStart
            it.playing shouldBe false
            it.landing shouldBe "AAAAAA"
        }
        runCurrent()
        replay.state.value.cursor shouldBe yesterdayStart
        val revision = replay.state.value.revision

        server.open()
        runCurrent()

        replay.state.value.let {
            it.day shouldBe replay.yesterday
            it.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
            it.playing shouldBe false
            it.landing.shouldBeNull()
            it.revision shouldBe revision + 1
        }
    }

    @Test
    fun `an afternoon hour loaded earlier is not taken for the first position, the morning one is once it loaded`() = runTest {
        val afternoon = yesterdayStart + 15 * HOUR
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", afternoon + 10 * MINUTE)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val (frames, replay) = session(source, cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        // As Stats asks for the hours a flight runs into
        source.requestExtraHours(Any(), "AAAAAA", setOf(afternoon))
        runCurrent()
        replay.snapshot.value.tracks.getValue("AAAAAA").day(replay.yesterday).firstStart shouldBe afternoon + 10 * MINUTE
        server.gated = true

        frames.showDay(replay, replay.yesterday)
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart
        replay.state.value.landing shouldBe "AAAAAA"

        server.open()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
        replay.state.value.landing.shouldBeNull()
    }

    @Test
    fun `a pin's failed page does not hold the landing on the highlighted aircraft`() = runTest {
        listOf("AAAAAA", "BBBBBB").forEach { server.fly(it, TODAY + 5 * HOUR + 10 * MINUTE) }
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        server.fly("BBBBBB", yesterdayStart + 7 * HOUR + 10 * MINUTE)
        server.script = { request ->
            if ("bbbbbb" in request.aircraftIds && request.from < TODAY) throw IOException("offline") else null
        }
        val (frames, replay) = session(source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)

        frames.showDay(replay, replay.yesterday)
        runCurrent()

        replay.snapshot.value.load.state(yesterdayStart + 8 * HOUR) shouldBe HourState.FAILED
        replay.state.value.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
        replay.state.value.landing.shouldBeNull()
    }

    @Test
    fun `another highlight while the day loads lands nowhere`() = runTest {
        listOf("AAAAAA", "BBBBBB").forEach { server.fly(it, TODAY + 5 * HOUR + 10 * MINUTE) }
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        server.fly("BBBBBB", yesterdayStart + 9 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true
        frames.showDay(replay, replay.yesterday)
        runCurrent()
        val revision = replay.state.value.revision

        frames.highlight(replay, "bbbbbb")
        replay.state.value.landing.shouldBeNull()
        server.open()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart
        replay.state.value.revision shouldBe revision
    }

    @Test
    fun `a landing whose aircraft is no longer highlighted when its hours load is dropped`() = runTest {
        listOf("AAAAAA", "BBBBBB").forEach { server.fly(it, TODAY + 5 * HOUR + 10 * MINUTE) }
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true
        frames.showDay(replay, replay.yesterday)
        runCurrent()
        val revision = replay.state.value.revision

        // The snapshot's highlight changed without the state hearing of it
        frames.update(replay) { it.copy(highlight = "BBBBBB") }
        server.open()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart
        replay.state.value.landing.shouldBeNull()
        replay.state.value.revision shouldBe revision
    }

    @Test
    fun `previous, previous and next only land on the last day shown`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", twoDaysBackStart + 6 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true

        frames.showDay(replay, replay.yesterday)
        runCurrent()
        frames.showDay(replay, replay.twoDaysBack)
        runCurrent()
        frames.showDay(replay, replay.yesterday)
        runCurrent()
        replay.state.value.cursor shouldBe yesterdayStart
        server.open()
        runCurrent()

        replay.state.value.day shouldBe replay.yesterday
        replay.state.value.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
        replay.state.value.landing.shouldBeNull()
    }

    @Test
    fun `a seek while the day loads ends the landing`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true
        frames.showDay(replay, replay.yesterday)
        runCurrent()

        frames.seek(replay, yesterdayStart + 3 * HOUR)
        replay.state.value.landing.shouldBeNull()
        server.open()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart + 3 * HOUR
    }

    @Test
    fun `a failed hour before the first position holds the landing until a retry loads it`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        var failing = true
        server.script = { request ->
            if (failing && request.from < TODAY) throw IOException("offline") else null
        }
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val (frames, replay) = session(source, cursor = TODAY + 5 * HOUR + 10 * MINUTE)

        frames.showDay(replay, replay.yesterday)
        runCurrent()

        replay.snapshot.value.load.state(yesterdayStart) shouldBe HourState.FAILED
        replay.state.value.cursor shouldBe yesterdayStart
        replay.state.value.landing shouldBe "AAAAAA"

        failing = false
        source.retry()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
        replay.state.value.landing.shouldBeNull()
    }

    @Test
    fun `a day loaded already lands at once`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", yesterdayStart + 8 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        frames.showDay(replay, replay.yesterday)
        runCurrent()
        val revision = replay.state.value.revision

        frames.showDay(replay, replay.today)

        replay.state.value.let {
            it.day shouldBe replay.today
            it.cursor shouldBe TODAY + 5 * HOUR + 10 * MINUTE
            it.landing.shouldBeNull()
            it.revision shouldBe revision + 1
        }

        frames.showDay(replay, replay.yesterday)

        replay.state.value.cursor shouldBe yesterdayStart + 8 * HOUR + 10 * MINUTE
        replay.state.value.landing.shouldBeNull()
    }

    @Test
    fun `a day without positions of the highlighted aircraft stays at its start once loaded`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR + 10 * MINUTE)
        val (frames, replay) = session(source(listOf("AAAAAA"), highlight = "AAAAAA"), cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        server.gated = true
        frames.showDay(replay, replay.yesterday)
        runCurrent()
        replay.state.value.landing shouldBe "AAAAAA"
        val revision = replay.state.value.revision

        server.open()
        runCurrent()

        replay.state.value.cursor shouldBe yesterdayStart
        replay.state.value.landing.shouldBeNull()
        replay.state.value.revision shouldBe revision
    }
}

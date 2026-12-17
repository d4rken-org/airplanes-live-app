package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.Instant
import java.time.ZoneOffset

/** A session's source runs inside its frames collection. */
class MapFramesSourceTest : BaseTest() {

    private val zone = ZoneOffset.UTC
    private val server = FakeTracksServer()
    private val h5 = TODAY + 5 * HOUR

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

    private fun TestScope.mapFrames(): MapFrames {
        virtualTime = { testScheduler.currentTime }
        return MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
    }

    private fun source(vararg hexes: String) = AircraftSource(
        hexes = hexes.toList(),
        highlight = null,
        window = WINDOW,
        zone = zone,
        clip = HistoryTrackAssembly.Clip.AIRCRAFT,
        repo = server.repo,
        store = store,
        accessRepo = accessRepo,
        serverClock = clock,
    )

    private fun MapFrames.session(
        source: AircraftSource,
        cursor: Long = h5 + 10 * MINUTE,
        returnTo: MapFrames.ReturnTarget = MapFrames.ReturnTarget.Live,
    ) = publish(zone, WINDOW.from, WINDOW.until, cursor, source.snapshot(null), returnTo, source)

    private fun areaSource(identity: WatchServerIdentity, current: Flow<WatchServerIdentity?>): WatchAreaSource {
        val areaAccess = mockk<AccessRepo>().also {
            every { it.state } returns MutableStateFlow(mockk<AccessState>().also { s -> every { s.offersHistoryAreaTracks } returns true })
        }
        val sessionManager = mockk<SessionManager>().also {
            every { it.state } returns MutableStateFlow<SessionState>(SessionState.Active("installation-1"))
        }
        return WatchAreaSource(
            identity = identity,
            zone = zone,
            window = WINDOW,
            repo = server.repo,
            store = store,
            accessRepo = areaAccess,
            sessionManager = sessionManager,
            serverClock = clock,
            watchChanged = {},
            currentIdentity = current,
        )
    }

    @Test
    fun `a source loads only while the frames are collected and keeps what it loaded`() = runTest {
        val mapFrames = mapFrames()
        val replay = mapFrames.session(source("AAAAAA"))
        runCurrent()
        server.requests.shouldBeEmpty()

        server.gated = true
        var watching = backgroundScope.launch { mapFrames.frames.collect { } }
        runCurrent()
        server.requests.size shouldBe 1

        watching.cancel()
        runCurrent()
        server.gated = false
        advanceTimeBy(60_000)
        server.requests.size shouldBe 1
        replay.snapshot.value.load.state(h5) shouldNotBe HourState.LOADED

        watching = backgroundScope.launch { mapFrames.frames.collect { } }
        runCurrent()
        // The page that was cut off goes out again as the same operation
        server.requests[1] shouldBe server.requests[0]
        replay.snapshot.value.load.state(h5) shouldBe HourState.LOADED
        val loaded = server.requests.size

        watching.cancel()
        runCurrent()
        backgroundScope.launch { mapFrames.frames.collect { } }
        runCurrent()
        server.requests.size shouldBe loaded
    }

    @Test
    fun `a page arriving while paused is drawn in place without a command`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.gated = true
        val mapFrames = mapFrames()
        val replay = mapFrames.session(source("AAAAAA"))
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        runCurrent()
        val revision = replay.state.value.revision
        sent.last().replay!!.planes.shouldBeEmpty()

        server.permit()
        runCurrent()

        sent.last().replay!!.planes.map { it.hex } shouldBe listOf("AAAAAA")
        sent.last().replay!!.cursor shouldBe h5 + 10 * MINUTE
        replay.state.value.revision shouldBe revision
        replay.state.value.playing shouldBe false
    }

    @Test
    fun `playback waits at an hour the source has not loaded and goes on once it has, without catching up`() = runTest {
        val h6 = h5 + HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6)
        server.gated = true
        server.script = { request ->
            if (request.from == h5 && request.cursor == null) {
                server.response(listOf(server.hour(h5, request.aircraftIds)), next = HistoryTracksCursor(h6, null))
            } else {
                null
            }
        }
        val mapFrames = mapFrames()
        val replay = mapFrames.session(source("AAAAAA"))
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        runCurrent()
        server.permit()
        runCurrent()
        replay.snapshot.value.load.state(h5) shouldBe HourState.LOADED
        replay.snapshot.value.load.state(h6) shouldBe HourState.LOADING

        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        advanceTimeBy(5_000)
        runCurrent()
        replay.state.value.cursor shouldBe h6
        replay.state.value.buffering shouldBe true
        replay.state.value.playing shouldBe true

        server.open()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()

        // About a second at 60 times, not the seconds waited
        (replay.state.value.cursor in h6 + 55_000..h6 + 61_000) shouldBe true
        replay.state.value.buffering shouldBe false
        val played = sent.dropWhile { it.second.playback == null }
        played.zipWithNext().forEach { (before, after) ->
            before.second.cursorAt(after.first) shouldBe after.second.cursor
        }
    }

    @Test
    fun `a session over one aircraft draws its whole day without a highlight or Whole day`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val mapFrames = mapFrames()
        val replay = mapFrames.session(source("AAAAAA"))
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        runCurrent()

        replay.hex shouldBe null
        replay.wholeDay.value shouldBe false
        sent.shouldNotBeEmpty()
        sent.forEach { it.replay!!.wholeDay shouldBe true }
    }

    @Test
    fun `a session over several aircraft draws their tail without Whole day`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 10 * MINUTE)
        val mapFrames = mapFrames()
        mapFrames.session(source("AAAAAA", "BBBBBB"))
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        runCurrent()

        sent.shouldNotBeEmpty()
        sent.forEach { it.replay!!.wholeDay shouldBe false }
    }

    @Test
    fun `a session over one aircraft waiting for an hour to load sends no frame while nothing changes`() = runTest {
        val h6 = h5 + HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6)
        server.gated = true
        server.script = { request ->
            if (request.from == h5 && request.cursor == null) {
                server.response(listOf(server.hour(h5, request.aircraftIds)), next = HistoryTracksCursor(h6, null))
            } else {
                null
            }
        }
        val mapFrames = mapFrames()
        val replay = mapFrames.session(source("AAAAAA"))
        val sent = mutableListOf<MapAircraftProvider.Replay>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it.replay!!) } }
        runCurrent()
        server.permit()
        runCurrent()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        advanceTimeBy(5_000)
        runCurrent()
        replay.state.value.buffering shouldBe true
        sent.last().buffering shouldBe true
        sent.last().wholeDay shouldBe true
        val count = sent.size

        advanceTimeBy(2_000)
        runCurrent()

        withClue("frames sent while waiting where the last one shows") { sent.size shouldBe count }
        replay.state.value.buffering shouldBe true
    }

    @Test
    fun `leaving back to an earlier session runs its source again without reloading`() = runTest {
        val mapFrames = mapFrames()
        val earlier = mapFrames.session(source("AAAAAA"))
        backgroundScope.launch { mapFrames.frames.collect { } }
        runCurrent()
        earlier.snapshot.value.load.state(h5) shouldBe HourState.LOADED
        val ofEarlier = server.requests.size

        val later = mapFrames.session(source("BBBBBB"), returnTo = MapFrames.ReturnTarget.Session(earlier))
        runCurrent()
        server.requests.drop(ofEarlier).shouldNotBeEmpty()
        server.requests.drop(ofEarlier).all { it.aircraftIds == listOf("bbbbbb") } shouldBe true
        val total = server.requests.size

        mapFrames.leave(later)
        runCurrent()
        server.requests.size shouldBe total

        // Running again: another day loads
        mapFrames.showDay(earlier, earlier.days[earlier.days.size - 2])
        runCurrent()
        server.requests.drop(total).shouldNotBeEmpty()
        server.requests.drop(total).all { it.aircraftIds == listOf("aaaaaa") } shouldBe true
    }

    @Test
    fun `an area session collected again draws nothing of its watch until the watch is confirmed again`() = runTest {
        val identity = WatchServerIdentity("local-1", "w-9", revision = 4, installationId = "installation-1")
        var lookupPending = false
        // The watch as the database holds it, its lookup still running while pending
        val current = flow<WatchServerIdentity?> { if (lookupPending) awaitCancellation() else emit(identity) }
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val mapFrames = mapFrames()
        val source = areaSource(identity, current)
        val replay = mapFrames.publish(zone, WINDOW.from, WINDOW.until, h5 + 10 * MINUTE, source.snapshot(null), source = source)
        val watching = backgroundScope.launch { mapFrames.frames.collect { } }
        runCurrent()
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        watching.cancel()
        runCurrent()

        // Collected again while the watch's lookup has not answered yet, e.g. after it changed while nothing collected
        lookupPending = true
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        runCurrent()

        sent.shouldNotBeEmpty()
        sent.forEach { frame ->
            frame.replay!!.tracks.keys.shouldBeEmpty()
            frame.replay!!.planes.shouldBeEmpty()
        }
    }

    @Test
    fun `an opening over an area session collected again draws nothing of the watch until the watch is confirmed again`() = runTest {
        val identity = WatchServerIdentity("local-1", "w-9", revision = 4, installationId = "installation-1")
        var lookupPending = false
        val current = flow<WatchServerIdentity?> { if (lookupPending) awaitCancellation() else emit(identity) }
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val mapFrames = mapFrames()
        val source = areaSource(identity, current)
        mapFrames.publish(zone, WINDOW.from, WINDOW.until, h5 + 10 * MINUTE, source.snapshot(null), source = source)
        val drawn = mutableListOf<MapAircraftProvider.Frame>()
        val watching = backgroundScope.launch { mapFrames.frames.collect { drawn.add(it) } }
        runCurrent()
        drawn.last().replay!!.tracks.keys shouldBe setOf("AAAAAA")
        // E.g. Full flight of one of its aircraft opening over it
        val hold = mapFrames.hold { awaitCancellation() }
        runCurrent()
        watching.cancel()
        runCurrent()

        lookupPending = true
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        runCurrent()
        withClue("frames while the opening holds the map") { sent.shouldBeEmpty() }

        mapFrames.release(hold)
        runCurrent()
        sent.forEach { frame ->
            frame.replay!!.tracks.keys.shouldBeEmpty()
            frame.replay!!.planes.shouldBeEmpty()
        }
    }
}

package eu.darken.apl.map.core

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.ZoneId

/** Live frames, playback and the clock all run on the test scheduler's virtual time. */
class MapFramesTest : BaseTest() {

    private val provider = mockk<MapAircraftProvider>()
    private var liveCollections = 0
    private var liveActive = 0
    private val zone = ZoneId.of("UTC")

    // Two stretches an hour apart, starting at 10:00 UTC of some day
    private val base = 1_791_972_000_000L
    private val track = AircraftHistoryTracks.Track(
        points = listOf(0L, 60_000, 120_000, 3_600_000, 3_660_000).map { TrailPoint(50.0, 8.0, 35_000.0, base + it) },
        maxGapMs = 300_000,
        from = base - 3_600_000,
        until = base + 7_200_000,
    )

    private fun live() = MapAircraftProvider.Frame(
        traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
        selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
        tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
    )

    private fun plane(hex: String) = MapPlane(
        hex = hex, latitude = 50.0, longitude = 8.0, trackDegrees = 90f, altitudeFt = 35_000, groundSpeedKnots = 450,
        onGround = false, callsign = null, squawk = null, aircraftType = null, category = null, military = false,
        opacity = 1f,
    )

    private fun TestScope.frames(next: () -> MapAircraftProvider.Frame = { live() }): MapFrames {
        every { provider.frames } returns flow {
            liveCollections++
            liveActive++
            try {
                while (true) {
                    emit(next())
                    delay(100)
                }
            } finally {
                liveActive--
            }
        }
        every { provider.prepareResume() } just runs
        val clock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        })
        return MapFrames(provider, clock, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
    }

    private fun TestScope.settle(millis: Long = 50) {
        advanceTimeBy(millis)
        runCurrent()
    }

    /** [track]'s replay with a second aircraft on the same times, so it draws a tail unless Whole day is on. */
    private fun MapFrames.openWithAnother(): MapFrames.Replay = open("3C65A3", track, zone)!!.also { replay ->
        update(replay) { it.copy(tracks = it.tracks + ("BBBBBB" to HistoryTimeline(track, zone))) }
    }

    @Test
    fun `everyone shares one live collection, the history replaces it and closing brings one back`() = runTest {
        val mapFrames = frames()
        val shared = mapFrames.frames.shareIn(backgroundScope, SharingStarted.WhileSubscribed(), replay = 1)
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { shared.collect { latest = it } }
        backgroundScope.launch { shared.collect { } }
        settle()
        liveCollections shouldBe 1
        val liveProducer = latest!!.producer

        val replay = mapFrames.open("3c65a3", track, zone)!!
        settle()
        liveActive shouldBe 0
        latest!!.replay!!.cursor shouldBe base + 3_600_000
        latest!!.selectedHex shouldBe "3C65A3"
        (latest!!.producer != liveProducer) shouldBe true

        // Controls move the same history on, they do not start it over
        val replayProducer = latest!!.producer
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.seek(replay, base + 60_000)
        settle()
        mapFrames.replay.value shouldBe replay
        latest!!.replay!!.cursor shouldBe base + 60_000
        latest!!.producer shouldBe replayProducer
        liveCollections shouldBe 1

        mapFrames.close()
        settle()
        liveCollections shouldBe 2
        liveActive shouldBe 1
        latest!!.replay shouldBe null
        verify(exactly = 1) { provider.prepareResume() }
    }

    @Test
    fun `a paused history draws at once when watched again, and leaving pauses playback without catching up`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        mapFrames.seek(replay, base)
        var latest: MapAircraftProvider.Frame? = null
        val watching = backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(1_000)
        // About a second at 60 times
        (replay.state.value.cursor in base + 55_000..base + 61_000) shouldBe true

        watching.cancel()
        settle(10_000)
        replay.state.value.playing shouldBe false
        val stopped = replay.state.value.cursor

        latest = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        runCurrent()
        latest!!.replay!!.cursor shouldBe stopped
        settle(10_000)
        replay.state.value.cursor shouldBe stopped
    }

    @Test
    fun `a seek or a day change during playback wins over the playback's next step`() = runTest {
        val twoDays = AircraftHistoryTracks.Track(
            points = track.points + listOf(0L, 60_000).map { TrailPoint(50.0, 8.0, 35_000.0, base + 86_400_000 + it) },
            maxGapMs = track.maxGapMs,
            from = track.from,
            until = base + 90_000_000,
        )
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", twoDays, zone)!!
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        mapFrames.showDay(replay, replay.days.first())
        settle()
        replay.state.value.cursor shouldBe base

        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(500)
        mapFrames.seek(replay, base + 90_000)
        settle(500)
        replay.state.value.cursor shouldBe base + 90_000
        replay.state.value.playing shouldBe false

        mapFrames.setPlaying(replay, true)
        settle(500)
        mapFrames.showDay(replay, replay.days.last())
        settle(500)
        // The day and its time change together, playback does not carry the old day's time over
        replay.state.value.day shouldBe replay.days.last()
        replay.state.value.cursor shouldBe base + 86_400_000
        latest!!.replay!!.day.date shouldBe replay.days.last()
        latest!!.replay!!.cursor shouldBe base + 86_400_000
    }

    @Test
    fun `a new speed counts from when it was set, without a jump`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        backgroundScope.launch { mapFrames.frames.collect { } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(1_000)
        val before = replay.state.value.cursor

        mapFrames.setSpeed(replay, 1)
        settle(1_000)
        // About a second at once, not the second before at the new speed
        (replay.state.value.cursor - before in 0..2_000) shouldBe true
        replay.state.value.playing shouldBe true
    }

    @Test
    fun `the display's cursor between steps lands where the next step does, also across a sighting`() = runTest {
        // A stretch, a sighting alone in the gap, another stretch
        val withSighting = AircraftHistoryTracks.Track(
            points = listOf(0L, 60_000, 1_000_000, 2_000_000, 2_060_000).map { TrailPoint(50.0, 8.0, 35_000.0, base + it) },
            maxGapMs = track.maxGapMs,
            from = track.from,
            until = track.until,
        )
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", withSighting, zone)!!
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.setPlaying(replay, true)
        settle(10_000)

        replay.state.value.playing shouldBe false
        val played = sent.dropWhile { it.second.playback == null }
        (played.size > 3) shouldBe true
        played.map { it.second.cursor } shouldContain base + 1_000_000
        played.zipWithNext().forEach { (before, after) ->
            before.second.cursorAt(after.first) shouldBe after.second.cursor
        }
        // From where playback ended on, there is nothing more to play
        val ended = played.dropWhile { it.second.playback != null }
        ended.first().second.cursor shouldBe base + 2_060_000
        ended.all { it.second.playback == null } shouldBe true
    }

    @Test
    fun `pausing or a new speed between steps starts from where the display has got to`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        var latest: MapAircraftProvider.Replay? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it.replay } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        // Between two steps, the display is ahead of the last one
        settle(1_000)
        val step = latest!!
        val shown = step.cursorAt(testScheduler.currentTime)
        (shown > step.cursor) shouldBe true

        mapFrames.setSpeed(replay, 1)
        runCurrent()
        replay.state.value.cursor shouldBe shown
        latest!!.cursor shouldBe shown

        settle(1_000)
        val beforePause = latest!!.cursorAt(testScheduler.currentTime)
        (beforePause > latest!!.cursor) shouldBe true
        mapFrames.setPlaying(replay, false)
        settle()
        replay.state.value.cursor shouldBe beforePause
        latest!!.playback shouldBe null
    }

    @Test
    fun `Whole day turned on between steps keeps the drawn cursor and playback going`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.openWithAnother()
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        // Between two steps, the display is ahead of the last one
        settle(1_000)
        val (stepAt, step) = sent.last()
        (step.cursorAt(testScheduler.currentTime) > step.cursor) shouldBe true
        step.wholeDay shouldBe false
        val revision = replay.state.value.revision
        val count = sent.size

        mapFrames.setWholeDay(replay, true)
        runCurrent()

        // Not a command: nothing starts over, the next frame is playback's next step
        sent.size shouldBe count
        replay.state.value.revision shouldBe revision
        replay.state.value.playing shouldBe true
        replay.state.value.cursor shouldBe step.cursor

        settle(100)
        val played = sent.filter { it.first > stepAt }
        (played.isNotEmpty()) shouldBe true
        played.first().second.cursor shouldBe step.cursorAt(played.first().first)
        played.all { it.second.wholeDay && it.second.playback != null } shouldBe true
        replay.state.value.revision shouldBe revision
        replay.wholeDay.value shouldBe true
    }

    @Test
    fun `Whole day turned on when the display already shows the day's end lets playback stop there`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.openWithAnother()
        val sent = mutableListOf<MapAircraftProvider.Replay>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it.replay!!) } }
        val end = base + 3_660_000
        // Half a second of track before the day's last position, 8 ms at 60 times
        mapFrames.seek(replay, base + 3_659_500)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        runCurrent()
        // The display has reached the end, playback's next step has not come yet
        advanceTimeBy(10)
        val shown = sent.last()
        shown.playback.shouldNotBeNull()
        shown.cursorAt(testScheduler.currentTime) shouldBe end
        (shown.cursor < end) shouldBe true
        shown.wholeDay shouldBe false
        val count = sent.size
        val revision = replay.state.value.revision

        mapFrames.setWholeDay(replay, true)
        runCurrent()
        replay.state.value.playing shouldBe true
        replay.state.value.revision shouldBe revision
        sent.size shouldBe count
        sent.last().cursorAt(testScheduler.currentTime) shouldBe end

        settle()
        replay.state.value.cursor shouldBe end
        replay.state.value.playing shouldBe false
        val stopped = sent.last()
        stopped.playback shouldBe null
        stopped.cursor shouldBe end
        stopped.wholeDay shouldBe true
    }

    @Test
    fun `a playing frame kept from before the frames stopped does not move on`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        var latest: MapAircraftProvider.Replay? = null
        val watching = backgroundScope.launch { mapFrames.frames.collect { latest = it.replay } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(500)
        val kept = latest!!
        val at = kept.playback!!.at
        (kept.cursorAt(at + 20) > kept.cursor) shouldBe true

        watching.cancel()
        settle()
        kept.cursorAt(at + 20) shouldBe kept.cursor
    }

    @Test
    fun `pausing or a new speed when the display already shows the day's end stops there`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        backgroundScope.launch { mapFrames.frames.collect { } }
        suspend fun playIntoTheEnd() {
            // Half a second of track before the day's last position, 8 ms at 60 times
            mapFrames.seek(replay, base + 3_659_500)
            settle()
            mapFrames.setSpeed(replay, 60)
            mapFrames.setPlaying(replay, true)
            runCurrent()
            // The display has reached the end, playback's next step has not come yet
            advanceTimeBy(10)
        }

        playIntoTheEnd()
        mapFrames.setSpeed(replay, 1)
        runCurrent()
        replay.state.value.cursor shouldBe base + 3_660_000
        replay.state.value.playing shouldBe false

        playIntoTheEnd()
        mapFrames.setPlaying(replay, false)
        runCurrent()
        replay.state.value.cursor shouldBe base + 3_660_000
        replay.state.value.playing shouldBe false
    }

    @Test
    fun `playback ends where the day's positions end`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        backgroundScope.launch { mapFrames.frames.collect { } }
        settle()
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.setPlaying(replay, true)
        settle(60_000)

        replay.state.value.cursor shouldBe base + 3_660_000
        replay.state.value.playing shouldBe false
    }

    @Test
    fun `an answer or failure for an opening that was closed meanwhile is dropped`() = runTest {
        val mapFrames = frames()
        val answer = CompletableDeferred<AircraftHistoryTracks.Track>()
        coEvery { provider.loadHistory("3C65A3") } coAnswers { answer.await() }

        val opening = async { mapFrames.open("3C65A3", zone) }
        runCurrent()
        mapFrames.close()
        answer.complete(track)
        opening.await() shouldBe MapFrames.Opening.Superseded
        mapFrames.replay.value shouldBe null

        val failing = CompletableDeferred<AircraftHistoryTracks.Track>()
        coEvery { provider.loadHistory("3C65A3") } coAnswers { failing.await() }
        val second = async { mapFrames.open("3C65A3", zone) }
        runCurrent()
        mapFrames.close()
        failing.completeExceptionally(IOException("offline"))
        second.await() shouldBe MapFrames.Opening.Superseded

        // Without anything in between the failure is the caller's to tell
        coEvery { provider.loadHistory("3C65A3") } throws IOException("offline")
        shouldThrow<IOException> { mapFrames.open("3C65A3", zone) }
        coEvery { provider.loadHistory("3C65A3") } returns track
        mapFrames.open("3C65A3", zone).shouldBeInstanceOf<MapFrames.Opening.Opened>()
        coEvery { provider.loadHistory("3C65A3") } returns
                AircraftHistoryTracks.Track(points = emptyList(), maxGapMs = track.maxGapMs, from = track.from, until = track.until)
        mapFrames.open("3C65A3", zone) shouldBe MapFrames.Opening.Empty
        coEvery { provider.loadHistory("3C65A3") } returns null
        mapFrames.open("3C65A3", zone) shouldBe MapFrames.Opening.Busy
    }

    @Test
    fun `a seek beyond a partly covered day stays within the session`() = runTest {
        val mapFrames = frames()
        // 09:00 to 12:00 of one day
        val from = base - 3_600_000
        val until = base + 7_200_000
        val replay = mapFrames.publish(zone = zone, from = from, until = until, cursor = base)

        mapFrames.seek(replay, from - 5 * 3_600_000)
        replay.state.value.cursor shouldBe from
        mapFrames.seek(replay, until + 5 * 3_600_000)
        replay.state.value.cursor shouldBe until - 1
        mapFrames.seek(replay, base + 60_000)
        replay.state.value.cursor shouldBe base + 60_000
    }

    @Test
    fun `a seek on a day the session covers none of changes nothing`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.publish(zone = zone, from = base - 3_600_000, until = base + 7_200_000, cursor = base)
        val outside = ReplayDay.of(MapFrames.localDate(base, zone).plusDays(3), zone)
        mapFrames.restore(replay, outside.date, outside.start)
        val before = replay.state.value

        mapFrames.seek(replay, outside.start + 3_600_000)

        replay.state.value shouldBe before
    }

    // Sessions of several aircraft

    private val window = base - 3_600_000 until base + 7_200_000

    /** One point a minute from [start] to [end] after [base], both included. */
    private fun timeline(start: Long, end: Long, lat: Double = 50.0) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            points = (start..end step 60_000L).map { TrailPoint(lat, 8.0, 35_000.0, base + it) },
            maxGapMs = 300_000,
            from = window.first,
            until = window.last + 1,
        ),
        zone,
    )

    private fun MapFrames.session(
        tracks: Map<String, HistoryTimeline>,
        highlight: String?,
        cursor: Long,
        load: ReplayLoad = ReplayLoad.loaded(window.first, window.last + 1),
    ): MapFrames.Replay = publish(
        zone = zone,
        from = window.first,
        until = window.last + 1,
        cursor = cursor,
        snapshot = ReplaySnapshot(tracks, load, highlight, version = 0),
    )

    @Test
    fun `a session's frames carry every aircraft, the highlighted one as the selection`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "BBBBBB" to timeline(0, 120_000, lat = 51.0)),
            highlight = "AAAAAA",
            cursor = base + 30_000,
        )
        settle()

        latest!!.selectedHex shouldBe "AAAAAA"
        latest!!.selected!!.hex shouldBe "AAAAAA"
        latest!!.replay!!.planes.map { it.hex } shouldBe listOf("BBBBBB")
        latest!!.replay!!.cursor shouldBe base + 30_000
    }

    @Test
    fun `a new highlight or snapshot draws a paused session again in place`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        val replay = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "BBBBBB" to timeline(0, 120_000, lat = 51.0)),
            highlight = "AAAAAA",
            cursor = base + 30_000,
        )
        settle()
        val revision = replay.state.value.revision
        val before = sent.size

        mapFrames.highlight(replay, "bbbbbb")
        settle()
        sent.size shouldBe before + 1
        sent.last().selectedHex shouldBe "BBBBBB"
        sent.last().replay!!.planes.map { it.hex } shouldBe listOf("AAAAAA")
        sent.last().replay!!.cursor shouldBe base + 30_000

        mapFrames.update(replay) { it.copy(tracks = it.tracks + ("CCCCCC" to timeline(0, 60_000, lat = 52.0))) }
        settle()
        sent.size shouldBe before + 2
        sent.last().replay!!.planes.map { it.hex }.toSet() shouldBe setOf("AAAAAA", "CCCCCC")
        sent.last().replay!!.cursor shouldBe base + 30_000
        // Not a seek
        replay.state.value.revision shouldBe revision
        replay.state.value.cursor shouldBe base + 30_000
    }

    @Test
    fun `Whole day turned on or off while paused draws the session again in place`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        val replay = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "BBBBBB" to timeline(0, 120_000, lat = 51.0)),
            highlight = "AAAAAA",
            cursor = base + 30_000,
        )
        settle()
        val revision = replay.state.value.revision
        val before = sent.size
        sent.last().replay!!.wholeDay shouldBe false

        mapFrames.setWholeDay(replay, true)
        settle()
        sent.size shouldBe before + 1
        sent.last().replay!!.wholeDay shouldBe true
        sent.last().replay!!.cursor shouldBe base + 30_000
        sent.last().replay!!.planes.map { it.hex } shouldBe listOf("BBBBBB")

        // Already on, nothing to draw again
        mapFrames.setWholeDay(replay, true)
        settle()
        sent.size shouldBe before + 1

        mapFrames.setWholeDay(replay, false)
        settle()
        sent.size shouldBe before + 2
        sent.last().replay!!.wholeDay shouldBe false
        replay.state.value.revision shouldBe revision
        replay.state.value.cursor shouldBe base + 30_000
    }

    @Test
    fun `Whole day belongs to one session, the one returned to keeps its own`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        val area = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "BBBBBB" to timeline(0, 120_000, lat = 51.0)),
            highlight = null,
            cursor = base + 60_000,
            load = ReplayLoad(window.first, window.last + 1),
        )
        mapFrames.setWholeDay(area, true)
        settle()
        latest!!.replay!!.wholeDay shouldBe true
        coEvery { provider.loadHistory("3C65A3") } returns track

        val single = mapFrames.open("3C65A3", zone, returnTo = MapFrames.ReturnTarget.Session(area))
            .shouldBeInstanceOf<MapFrames.Opening.Opened>().replay
        // A replay of one aircraft draws its whole day anyway
        mapFrames.update(single) { it.copy(tracks = it.tracks + ("BBBBBB" to HistoryTimeline(track, zone))) }
        settle()
        single.wholeDay.value shouldBe false
        latest!!.replay!!.wholeDay shouldBe false

        mapFrames.leave(single)
        settle()
        mapFrames.replay.value shouldBe area
        area.wholeDay.value shouldBe true
        latest!!.replay!!.wholeDay shouldBe true
        latest!!.replay!!.cursor shouldBe base + 60_000
    }

    @Test
    fun `a single replay draws its whole day without Whole day`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        val sent = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(it) } }
        mapFrames.seek(replay, base)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(1_000)

        replay.wholeDay.value shouldBe false
        (sent.any { it.replay!!.playback != null }) shouldBe true
        sent.forEach { it.replay!!.wholeDay shouldBe true }
    }

    @Test
    fun `playback waits for an hour to load and goes on from there without catching up`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        val nextHour = base + 3_600_000
        val replay = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000)),
            highlight = "AAAAAA",
            cursor = base + 60_000,
            load = ReplayLoad.loaded(window.first, window.last + 1).with(nextHour, ReplayLoad.HourState.UNKNOWN),
        )
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(5_000)

        // Past the first aircraft's last position, held where the unknown hour starts
        replay.state.value.cursor shouldBe nextHour
        replay.state.value.playing shouldBe true
        replay.state.value.buffering shouldBe true
        sent.last().second.buffering shouldBe true
        sent.last().second.cursorAt(testScheduler.currentTime) shouldBe nextHour

        mapFrames.update(replay) { snapshot ->
            snapshot.copy(
                tracks = snapshot.tracks + ("BBBBBB" to timeline(3_600_000, 4_200_000, lat = 51.0)),
                load = snapshot.load.with(nextHour, ReplayLoad.HourState.LOADED),
            )
        }
        settle(1_000)

        // About a second at 60 times, not the seconds waited
        (replay.state.value.cursor in nextHour + 55_000..nextHour + 61_000) shouldBe true
        replay.state.value.buffering shouldBe false
        sent.last().second.buffering shouldBe false
        val played = sent.dropWhile { it.second.playback == null }
        played.zipWithNext().forEach { (before, after) ->
            before.second.cursorAt(after.first) shouldBe after.second.cursor
        }
    }

    @Test
    fun `Whole day changes the drawn mode while playback is buffering`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        val nextHour = base + 3_600_000
        val replay = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "BBBBBB" to timeline(0, 120_000, lat = 51.0)),
            highlight = "AAAAAA",
            cursor = base + 60_000,
            load = ReplayLoad.loaded(window.first, window.last + 1).with(nextHour, ReplayLoad.HourState.UNKNOWN),
        )
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        settle(5_000)
        replay.state.value.buffering shouldBe true
        sent.last().second.buffering shouldBe true
        sent.last().second.wholeDay shouldBe false
        val cursor = replay.state.value.cursor
        val revision = replay.state.value.revision
        val count = sent.size

        mapFrames.setWholeDay(replay, true)
        settle(100)

        val frame = withClue("a frame sent after Whole day was turned on while buffering") {
            sent.drop(count).lastOrNull()?.second.shouldNotBeNull()
        }
        frame.wholeDay shouldBe true
        frame.cursor shouldBe cursor
        frame.buffering shouldBe true
        frame.playback.shouldNotBeNull()
        replay.state.value.revision shouldBe revision
        replay.state.value.buffering shouldBe true
    }

    @Test
    fun `a playing frame keeps the snapshot it was sent with`() = runTest {
        val mapFrames = frames()
        val replay = mapFrames.open("3C65A3", track, zone)!!
        var latest: MapAircraftProvider.Replay? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it.replay } }
        mapFrames.seek(replay, base + 60_000)
        settle()
        mapFrames.setSpeed(replay, 60)
        mapFrames.setPlaying(replay, true)
        runCurrent()
        val kept = latest!!
        kept.cursor shouldBe base + 60_000
        val at = kept.playback!!.at

        // Fills the time between the two stretches
        mapFrames.update(replay) { it.copy(tracks = it.tracks + ("BBBBBB" to timeline(0, 1_800_000))) }
        runCurrent()

        kept.playback!!.snapshot.tracks.keys shouldBe setOf("3C65A3")
        // 90 s of history: a minute to the end of the stretch, the gap skipped, half a minute after
        kept.cursorAt(at + 1_500) shouldBe base + 3_630_000
        kept.planesAt(base + 60_000).map { it.hex } shouldBe listOf("3C65A3")
    }

    @Test
    fun `a page arriving between two playback steps never moves the shown cursor back`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        val replay = mapFrames.open("3C65A3", track, zone)!!
        // Ten seconds before the first stretch ends; nothing fills the hour after it, playback skips it
        mapFrames.seek(replay, base + 110_000)
        settle()
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.setPlaying(replay, true)
        runCurrent()
        val playing = sent.last()
        (playing.second.playback != null) shouldBe true

        // Part way to the next step: 20 ms at 1,800 times are 36 s of history, across the skipped gap
        advanceTimeBy(20)
        val shown = playing.second.cursorAt(testScheduler.currentTime)
        shown shouldBe base + 3_626_000

        // A page fills half of the gap: played with it, the step's time would end inside the gap
        mapFrames.update(replay) { it.copy(tracks = it.tracks + ("BBBBBB" to timeline(0, 1_800_000))) }
        advanceTimeBy(20)
        runCurrent()

        val next = sent.last()
        (next.first > playing.first) shouldBe true
        (next.second.cursor >= shown) shouldBe true
    }

    @Test
    fun `publishing a session stops the live frames at once`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        liveActive shouldBe 1

        val replay = mapFrames.publish(zone, window.first, window.last + 1, cursor = base)
        settle()

        liveActive shouldBe 0
        mapFrames.replay.value shouldBe replay
        latest!!.replay!!.cursor shouldBe base
        latest!!.selectedHex shouldBe null
        replay.state.value.playing shouldBe false
    }

    @Test
    fun `leaving a session shows the one it came from, paused, without the live map in between`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        val earlier = mapFrames.open("3C65A3", track, zone)!!
        mapFrames.seek(earlier, base)
        settle()
        mapFrames.setSpeed(earlier, 60)
        mapFrames.setPlaying(earlier, true)
        settle(500)
        val collections = liveCollections

        val session = mapFrames.publish(
            zone, window.first, window.last + 1, cursor = base + 3_600_000,
            returnTo = MapFrames.ReturnTarget.Session(earlier),
        )
        settle()
        earlier.state.value.playing shouldBe false
        val stopped = earlier.state.value.cursor

        mapFrames.leave(session)
        settle()
        mapFrames.replay.value shouldBe earlier
        latest!!.replay!!.cursor shouldBe stopped
        latest!!.replay!!.playback shouldBe null
        earlier.state.value.playing shouldBe false
        liveCollections shouldBe collections
        liveActive shouldBe 0

        // Leaving one no longer shown changes nothing
        mapFrames.leave(session)
        mapFrames.replay.value shouldBe earlier
    }

    @Test
    fun `a single replay opened over a session leaves back to it, without the live map in between`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        val area = mapFrames.publish(zone, window.first, window.last + 1, cursor = base + 60_000)
        settle()
        val collections = liveCollections
        coEvery { provider.loadHistory("3C65A3") } returns track

        val opening = mapFrames.open("3C65A3", zone, returnTo = MapFrames.ReturnTarget.Session(area))

        val single = opening.shouldBeInstanceOf<MapFrames.Opening.Opened>().replay
        single.returnTo shouldBe MapFrames.ReturnTarget.Session(area)
        settle()
        mapFrames.replay.value shouldBe single

        mapFrames.leave(single)
        settle()
        mapFrames.replay.value shouldBe area
        latest!!.replay!!.cursor shouldBe base + 60_000
        liveCollections shouldBe collections
        liveActive shouldBe 0
    }

    @Test
    fun `a hold stops the live frames and keeps the last one, its release resumes without a fresh start`() = runTest {
        val mapFrames = frames()
        val received = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { received += it } }
        settle()
        liveActive shouldBe 1

        val hold = mapFrames.hold()
        settle()
        val count = received.size
        settle(1_000)

        liveActive shouldBe 0
        received.size shouldBe count
        mapFrames.replay.value shouldBe null

        mapFrames.release(hold)
        settle()

        liveActive shouldBe 1
        liveCollections shouldBe 2
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `a session published during a hold shows without live in between, leaving it starts live fresh`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        val hold = mapFrames.hold()
        settle()

        val session = mapFrames.publish(zone, window.first, window.last + 1, cursor = base)
        settle()
        // Ended by the publish, a late release changes nothing
        mapFrames.release(hold)
        settle()

        liveCollections shouldBe 1
        liveActive shouldBe 0
        latest!!.replay!!.cursor shouldBe base

        mapFrames.leave(session)
        settle()
        liveCollections shouldBe 2
        verify(exactly = 1) { provider.prepareResume() }
    }

    @Test
    fun `closing ends a hold, an older hold's release does not end a newer one`() = runTest {
        val mapFrames = frames()
        backgroundScope.launch { mapFrames.frames.collect { } }
        settle()
        mapFrames.hold()
        settle()

        mapFrames.close()
        settle()
        liveActive shouldBe 1
        liveCollections shouldBe 2

        val older = mapFrames.hold()
        val newer = mapFrames.hold()
        settle()
        mapFrames.release(older)
        settle()
        liveActive shouldBe 0

        mapFrames.release(newer)
        settle()
        liveActive shouldBe 1
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `an opening held over a shown session runs its work, releasing it shows the session again without live`() = runTest {
        val mapFrames = frames()
        var latest: MapAircraftProvider.Frame? = null
        backgroundScope.launch { mapFrames.frames.collect { latest = it } }
        settle()
        val area = mapFrames.publish(zone, window.first, window.last + 1, cursor = base + 60_000)
        settle()
        val collections = liveCollections

        val hold = mapFrames.hold { "loaded" }
        val result = async { hold.await() }
        settle()

        result.await() shouldBe "loaded"
        mapFrames.opening.value shouldBe true
        mapFrames.replay.value shouldBe area

        mapFrames.release(hold)
        settle()
        mapFrames.opening.value shouldBe false
        mapFrames.replay.value shouldBe area
        latest!!.replay!!.cursor shouldBe base + 60_000
        liveCollections shouldBe collections
        liveActive shouldBe 0
    }

    @Test
    fun `a hold replaced before its work finished ends the wait for that work`() = runTest {
        val mapFrames = frames()
        backgroundScope.launch { mapFrames.frames.collect { } }
        settle()
        val first = mapFrames.hold { awaitCancellation() }
        val waiting = async { runCatching { first.await() } }
        settle()

        mapFrames.hold()
        settle()

        waiting.await().exceptionOrNull().shouldBeInstanceOf<CancellationException>()
    }

    @Test
    fun `a view made again while an opening holds the live map gets the frame from before, without live frames`() = runTest {
        val traffic = listOf(plane("3C65A3"), plane("4B1805"))
        val mapFrames = frames {
            live().copy(traffic = traffic, trafficVersion = 7, selectedHex = "3C65A3", selected = traffic.first())
        }
        // As the view model shares them
        val shared = mapFrames.frames.shareIn(backgroundScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
        val before = mutableListOf<MapAircraftProvider.Frame>()
        val view = backgroundScope.launch { shared.collect { before += it } }
        settle()
        val shownBefore = before.last()
        var runs = 0
        val loaded = CompletableDeferred<String>()
        val hold = mapFrames.hold {
            runs++
            loaded.await()
        }
        val result = async { hold.await() }
        settle()
        runs shouldBe 1

        // E.g. a rotation: the view stops collecting and its new one starts
        view.cancel()
        settle()
        val collections = liveCollections
        val after = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { shared.collect { after += it } }
        settle(1_000)

        withClue("the first frame of the new view") { after.firstOrNull() shouldBe shownBefore }
        after.first().producer shouldBe shownBefore.producer
        after.size shouldBe 1
        liveCollections shouldBe collections
        liveActive shouldBe 0
        // The opening goes on in the new collection
        runs shouldBe 2
        loaded.complete("opened")
        settle()
        result.await() shouldBe "opened"

        mapFrames.release(hold)
        settle()
        liveActive shouldBe 1
        liveCollections shouldBe collections + 1
        (after.last().producer != shownBefore.producer) shouldBe true
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `a view made again during a hold taken right after a history closed gets nothing of that history`() = runTest {
        val mapFrames = frames()
        mapFrames.open("3C65A3", track, zone)!!
        val view = backgroundScope.launch { mapFrames.frames.collect { } }
        settle()

        // Held before any live frame came
        mapFrames.close()
        val hold = mapFrames.hold { awaitCancellation() }
        settle()
        view.cancel()
        settle()
        val after = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { after += it } }
        settle(1_000)

        after.shouldBeEmpty()
        mapFrames.release(hold)
        settle()
        after.first().replay shouldBe null
    }

    @Test
    fun `a view made again after one hold replaced another gets the frame from before the first`() = runTest {
        val mapFrames = frames()
        val before = mutableListOf<MapAircraftProvider.Frame>()
        val view = backgroundScope.launch { mapFrames.frames.collect { before += it } }
        settle()
        val shownBefore = before.single()
        mapFrames.hold { awaitCancellation() }
        settle()
        mapFrames.hold { awaitCancellation() }
        settle()
        // Replacing the hold sends the view nothing again
        before shouldBe listOf(shownBefore)

        view.cancel()
        settle()
        val after = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { after += it } }
        settle(1_000)

        after shouldBe listOf(shownBefore)
    }

    @Test
    fun `a view made again during a hold taken after the map was left gets no frame from before`() = runTest {
        val mapFrames = frames()
        val before = mutableListOf<MapAircraftProvider.Frame>()
        val view = backgroundScope.launch { mapFrames.frames.collect { before += it } }
        settle()
        before.shouldNotBeEmpty()

        // The map was left, no hold
        view.cancel()
        settle()
        liveActive shouldBe 0

        // An opening started elsewhere, then the map is shown again
        val hold = mapFrames.hold { awaitCancellation() }
        settle()
        val collections = liveCollections
        val after = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch { mapFrames.frames.collect { after += it } }
        settle(1_000)

        withClue("frames the new view got while the hold was in place") { after.shouldBeEmpty() }
        liveCollections shouldBe collections

        mapFrames.release(hold)
        settle()
        liveActive shouldBe 1
        after.shouldNotBeEmpty()
    }

    @Test
    fun `a live frame sent while a hold is being taken is not sent again to the same view`() = runTest {
        var count = 0L
        val mapFrames = frames { live().copy(trafficVersion = ++count) }
        val received = mutableListOf<Pair<Long, Boolean>>()
        backgroundScope.launch { mapFrames.frames.collect { received += it.trafficVersion to mapFrames.opening.value } }
        runCurrent()
        // The next live frame is due, the hold comes before the frames switch to it
        advanceTimeBy(100)
        mapFrames.hold { awaitCancellation() }
        runCurrent()
        settle(1_000)

        withClue("the second frame came after the hold was taken") { received shouldBe listOf(1L to false, 2L to true) }
    }

    @Test
    fun `positions a refresh adds past the drawn end between two steps keep playback going`() = runTest {
        val mapFrames = frames()
        backgroundScope.launch { mapFrames.frames.collect { } }
        // The provisional hour's known positions end two minutes after base, ten seconds after the cursor
        val replay = mapFrames.session(mapOf("AAAAAA" to timeline(0, 120_000)), highlight = "AAAAAA", cursor = base + 110_000)
        settle()
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.setPlaying(replay, true)
        runCurrent()
        replay.state.value.playing shouldBe true

        // The hour's refresh lands before the next step: the aircraft flew on for ten more minutes
        mapFrames.update(replay) { it.copy(tracks = mapOf("AAAAAA" to timeline(0, 720_000))) }
        // One step, about a minute of history at 1,800 times
        settle()

        replay.state.value.playing shouldBe true
        (replay.state.value.cursor > base + 120_000) shouldBe true
    }

    @Test
    fun `a page adding movement earlier in a skipped gap between two steps still rests on the sighting the step reached`() = runTest {
        val mapFrames = frames()
        val sent = mutableListOf<Pair<Long, MapAircraftProvider.Replay>>()
        backgroundScope.launch { mapFrames.frames.collect { sent.add(testScheduler.currentTime to it.replay!!) } }
        val sightingAt = base + 1_000_000
        // A stretch ending ten seconds after the cursor, a single sighting alone in the gap, a later stretch
        val sighting = HistoryTimeline(
            AircraftHistoryTracks.Track(
                points = listOf(TrailPoint(51.0, 8.0, 35_000.0, sightingAt)),
                maxGapMs = 300_000,
                from = window.first,
                until = window.last + 1,
            ),
            zone,
        )
        val replay = mapFrames.session(
            mapOf("AAAAAA" to timeline(0, 120_000), "SSSSSS" to sighting, "CCCCCC" to timeline(2_000_000, 2_060_000)),
            highlight = null,
            cursor = base + 110_000,
        )
        settle()
        mapFrames.setSpeed(replay, 1_800)
        mapFrames.setPlaying(replay, true)
        runCurrent()
        (sent.last().second.playback != null) shouldBe true

        // Before the next step, about a minute of history at 1,800 times: the drawn data skips the gap onto the
        // sighting. A page adds movement earlier in the gap, played with it the step would end before the sighting
        mapFrames.update(replay) { it.copy(tracks = it.tracks + ("BBBBBB" to timeline(300_000, 400_000))) }
        advanceTimeBy(40)
        runCurrent()

        val next = sent.last().second
        next.cursor shouldBe sightingAt
        next.holding shouldBe true
    }
}

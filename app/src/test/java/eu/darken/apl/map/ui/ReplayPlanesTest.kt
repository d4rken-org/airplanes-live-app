package eu.darken.apl.map.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.ReplayClock
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.StaticReplaySource
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

class ReplayPlanesTest : BaseTest() {

    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, ZoneId.of("UTC"))

    private val playback = MapAircraftProvider.Playback(
        snapshot = ReplaySnapshot(emptyMap(), ReplayLoad.COMPLETE, highlight = null, version = 0),
        clock = ReplayClock(emptyList(), ReplayLoad.COMPLETE),
        speed = 300,
        at = 0,
        holdUntil = 0,
        running = AtomicBoolean(true),
    )

    private fun plane(latitude: Double) = MapPlane(
        hex = "AAAAAA",
        latitude = latitude,
        longitude = 8.0,
        trackDegrees = 0f,
        altitudeFt = 35_000,
        groundSpeedKnots = 450,
        onGround = false,
        callsign = null,
        squawk = null,
        aircraftType = null,
        category = null,
        military = false,
        opacity = 1f,
    )

    private fun replay(latitude: Double, playing: Boolean, on: ReplayDay = day) = MapAircraftProvider.Replay(
        day = HistoryTimeline.Day(on.date, on.start, on.end, emptyList(), emptyList(), emptyList(), emptyList()),
        cursor = on.start,
        playback = playback.takeIf { playing },
        sessionDay = on,
        planes = listOf(plane(latitude)),
    )

    @Test
    fun `playing, the planes are written at most every interval`() {
        val pacing = ReplayPlanes(intervalMs = 250)

        pacing.next(replay(50.0, playing = true), now = 1_000) shouldBe listOf(plane(50.0))
        pacing.next(replay(50.1, playing = true), now = 1_100) shouldBe null
        pacing.next(replay(50.2, playing = true), now = 1_250) shouldBe listOf(plane(50.2))
    }

    @Test
    fun `paused, a frame within the interval is written after it and another day or a reset write at once`() {
        val pacing = ReplayPlanes(intervalMs = 250)
        pacing.next(replay(50.0, playing = true), now = 1_000)

        pacing.next(replay(50.1, playing = false), now = 1_010) shouldBe null
        pacing.trailingAt() shouldBe 1_250L
        pacing.flush(now = 1_250) shouldBe listOf(plane(50.1))
        pacing.trailingAt() shouldBe null
        pacing.next(replay(50.1, playing = false), now = 1_260) shouldBe null
        pacing.trailingAt() shouldBe null
        val next = ReplayDay.of(date.plusDays(1), ZoneId.of("UTC"))
        pacing.next(replay(50.2, playing = true, on = next), now = 1_270) shouldBe listOf(plane(50.2))
        pacing.reset()
        pacing.next(replay(50.2, playing = true, on = next), now = 1_280) shouldBe listOf(plane(50.2))
    }

    private fun at(latitude: Double, playing: Boolean, cursor: Long) = replay(latitude, playing).copy(cursor = cursor)

    /** Planes written while playing, then a paused frame held back and flushed at 1,250 but not committed yet. */
    private fun flushedAfterPause(): Pair<ReplayPlanes, List<MapPlane>> {
        val pacing = ReplayPlanes(intervalMs = 250)
        pacing.next(at(50.0, playing = true, cursor = day.start + 1_000), now = 1_000)
        pacing.writtenCursor shouldBe day.start + 1_000
        pacing.writtenDay shouldBe day
        // The very same planes later on are right for that cursor too
        pacing.next(at(50.0, playing = true, cursor = day.start + 1_500), now = 1_050) shouldBe null
        pacing.writtenCursor shouldBe day.start + 1_500
        // Not due, the layer still shows the planes from before
        pacing.next(at(50.1, playing = true, cursor = day.start + 2_000), now = 1_100) shouldBe null
        pacing.writtenCursor shouldBe day.start + 1_500

        pacing.next(at(50.2, playing = false, cursor = day.start + 3_000), now = 1_200) shouldBe null
        pacing.writtenCursor shouldBe day.start + 1_500
        val flushed = pacing.flush(now = 1_250)
        flushed shouldBe listOf(plane(50.2))
        pacing.writtenCursor shouldBe day.start + 3_000
        return pacing to flushed!!
    }

    @Test
    fun `playing on before a held back frame is written writes the planes moved since with their cursor`() {
        val (pacing, flushed) = flushedAfterPause()

        pacing.next(at(50.3, playing = true, cursor = day.start + 3_500), now = 1_260) shouldBe listOf(plane(50.3))
        pacing.isLatest(flushed) shouldBe false
        pacing.writtenCursor shouldBe day.start + 3_500

        pacing.reset()
        pacing.writtenCursor shouldBe null
    }

    @Test
    fun `playing on before a held back frame is written, with nothing moved a dp, keeps the cursor from before it`() {
        val (pacing, flushed) = flushedAfterPause()

        // About 11 m from the planes before the held back frame, under a dp of 100 m
        pacing.next(at(50.0001, playing = true, cursor = day.start + 3_500), now = 1_260, metersPerDp = 100.0) shouldBe null
        pacing.isLatest(flushed) shouldBe false
        pacing.writtenCursor shouldBe day.start + 1_500
    }

    @Test
    fun `a held back frame once written keeps its cursor when playing on writes nothing yet`() {
        val (pacing, flushed) = flushedAfterPause()
        pacing.commit(flushed)

        // Within the interval of the flush
        pacing.next(at(50.3, playing = true, cursor = day.start + 3_500), now = 1_260) shouldBe null
        pacing.writtenCursor shouldBe day.start + 3_000
    }

    @Test
    fun `playing, planes that moved less than a dp are not written again`() {
        val pacing = ReplayPlanes(intervalMs = 250)
        pacing.next(replay(50.0, playing = true), now = 1_000) shouldBe listOf(plane(50.0))

        // About 11 m, under a dp of 100 m
        pacing.next(replay(50.0001, playing = true), now = 1_300, metersPerDp = 100.0) shouldBe null
        // About 1.1 km
        pacing.next(replay(50.01, playing = true), now = 1_400, metersPerDp = 100.0) shouldBe listOf(plane(50.01))
    }

    @Test
    fun `a sighting playback rests on right after a write still reaches the traffic layer`() = runTest {
        val utc = ZoneId.of("UTC")
        // 10:00 UTC
        val base = date.atTime(10, 0).atZone(utc).toInstant().toEpochMilli()
        val from = base - 3_600_000L
        val until = base + 7_200_000L
        fun timeline(vararg offsets: Long, latitude: Double) = HistoryTimeline(
            AircraftHistoryTracks.Track(offsets.map { TrailPoint(latitude, 8.0, 35_000.0, base + it) }, 300_000L, from, until),
            utc,
        )
        val snapshot = ReplaySnapshot(
            tracks = mapOf(
                // Moving until 5 s after the cursor
                "CCCCCC" to timeline(-120_000L, -60_000L, 5_000L, latitude = 50.0),
                // A single sighting five minutes later, nothing else moves then
                "BBBBBB" to timeline(300_000L, latitude = 51.0),
                // The next movement half an hour later
                "DDDDDD" to timeline(1_800_000L, 1_860_000L, 1_920_000L, latitude = 52.0),
            ),
            load = ReplayLoad(from, until, otherwise = ReplayLoad.HourState.LOADED),
            highlight = null,
            version = 0,
        )
        val clock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        })
        val mapFrames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        val replay = mapFrames.publish(utc, from, until, cursor = base, snapshot = snapshot, source = StaticReplaySource())
        mapFrames.setPlaying(replay, true)
        val pacing = ReplayPlanes()
        val sent = mutableListOf<List<MapPlane>>()
        val written = mutableListOf<List<MapPlane>>()
        // What NativeMapView does with each frame
        backgroundScope.launch {
            mapFrames.frames.collect { frame ->
                val planes = frame.replay ?: return@collect
                sent += planes.planes
                pacing.next(planes, testScheduler.currentTime)?.let { written += it }
            }
        }

        advanceTimeBy(3_000)
        runCurrent()

        sent.any { planes -> planes.any { it.hex == "BBBBBB" } } shouldBe true
        written.any { planes -> planes.any { it.hex == "BBBBBB" } } shouldBe true
    }

    @Test
    fun `dragging the scrubber writes the planes at most every interval`() {
        val pacing = ReplayPlanes(intervalMs = 250)

        // Each drag update seeks, every one a paused frame
        pacing.next(replay(50.0, playing = false), now = 1_000) shouldBe listOf(plane(50.0))
        pacing.next(replay(50.1, playing = false), now = 1_016) shouldBe null
    }

    @Test
    fun `pressing Play after two seeks inside the interval never writes the earlier paused position`() {
        val pacing = ReplayPlanes(intervalMs = 250)
        pacing.next(replay(50.0, playing = false), now = 1_000) shouldBe listOf(plane(50.0))

        // Two seeks inside the write interval, both held back
        pacing.next(replay(50.1, playing = false), now = 1_010) shouldBe null
        pacing.next(replay(50.2, playing = false), now = 1_020) shouldBe null
        // Play, its first frame throttled by the same interval
        pacing.next(replay(50.3, playing = true), now = 1_030) shouldBe null

        // The trailing timer fires during playback: the paused position from before Play is stale
        val flushed = if (pacing.trailingAt() != null) pacing.flush(now = 1_250) else null
        flushed shouldNotBe listOf(plane(50.2))
    }

    @Test
    fun `playing, a turn without moving a dp is written once the interval is over`() {
        val pacing = ReplayPlanes(intervalMs = 250)
        pacing.next(replay(50.0, playing = true), now = 1_000, metersPerDp = 100.0) shouldBe listOf(plane(50.0))

        // Same position, turned by 90 degrees: the icon points elsewhere now
        val turned = replay(50.0, playing = true).let { frame ->
            frame.copy(planes = frame.planes.map { it.copy(trackDegrees = 90f, bearingDegrees = 90f) })
        }
        pacing.next(turned, now = 1_300, metersPerDp = 100.0) shouldBe turned.planes
    }

    @Test
    fun `playing, a climb that changes the shown altitude without moving a dp is written once the interval is over`() {
        val pacing = ReplayPlanes(intervalMs = 250, label = { plane -> plane.altitudeFt?.let { "$it ft" }.orEmpty() })
        fun at(feet: Int) = replay(50.0, playing = true).let { frame ->
            frame.copy(planes = frame.planes.map { it.copy(altitudeFt = feet) })
        }
        pacing.next(at(3_025), now = 1_000, metersPerDp = 100.0) shouldBe at(3_025).planes

        // Same position, the label in feet says 3,075 ft now instead of 3,025 ft
        pacing.next(at(3_075), now = 1_300, metersPerDp = 100.0) shouldBe at(3_075).planes
    }

    @Test
    fun `Play while a flushed empty frame is still converting clears the other aircraft`() {
        val pacing = ReplayPlanes(intervalMs = 250)
        fun empty(playing: Boolean) = replay(50.0, playing = playing).copy(planes = emptyList())
        pacing.next(replay(50.0, playing = false), now = 1_000) shouldBe listOf(plane(50.0))

        // A seek inside the interval to where no other aircraft is: held back, then flushed and converting
        pacing.next(empty(playing = false), now = 1_010) shouldBe null
        val converting = pacing.flush(now = 1_250)
        converting shouldBe emptyList()

        // Play arrives before the conversion is written; playback has no other aircraft either
        val firstPlayed = pacing.next(empty(playing = true), now = 1_260)
        // The conversion finishes and is written only while it is still the latest
        val conversionWritten = pacing.isLatest(converting!!)
        val laterPlayed = listOf(1_520L, 1_800L, 2_100L).mapNotNull { pacing.next(empty(playing = true), now = it) }

        // Something writes the empty list, the old aircraft don't stay
        (firstPlayed != null || conversionWritten || laterPlayed.isNotEmpty()) shouldBe true
    }

    @Test
    fun `playing, a frame whose label inputs did not change formats no labels`() {
        var formatted = 0
        val pacing = ReplayPlanes(intervalMs = 250, label = { plane ->
            formatted++
            plane.altitudeFt?.let { "$it ft" }.orEmpty()
        })
        pacing.next(replay(50.0, playing = true), now = 1_000, metersPerDp = 100.0) shouldBe listOf(plane(50.0))
        formatted = 0

        // About 11 m, under a dp of 100 m, past the interval; altitude, speed and callsign as before
        pacing.next(replay(50.0001, playing = true), now = 1_300, metersPerDp = 100.0) shouldBe null

        formatted shouldBe 0
    }
}

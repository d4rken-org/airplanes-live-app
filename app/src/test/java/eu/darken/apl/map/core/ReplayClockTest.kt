package eu.darken.apl.map.core

import eu.darken.apl.map.core.HistoryTimeline.Step
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ReplayClockTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)

    // The session's window, 10:00 to 14:00
    private val from = at(10, 0)
    private val until = at(14, 0)

    private fun at(hour: Int, minute: Int, second: Int = 0, on: LocalDate = date, zone: ZoneId = utc): Long =
        LocalDateTime.of(on, LocalTime.of(hour, minute, second)).atZone(zone).toInstant().toEpochMilli()

    /** One point a minute from [start] to [end], both included. */
    private fun minutes(start: Long, end: Long) = (start..end step 60_000L).map { TrailPoint(50.0, 8.0, 35_000.0, it) }

    private fun timeline(points: List<TrailPoint>, zone: ZoneId = utc, windowFrom: Long = from, windowUntil: Long = until) =
        HistoryTimeline(AircraftHistoryTracks.Track(points, 300_000L, windowFrom, windowUntil), zone)

    private fun clock(vararg timelines: HistoryTimeline, load: ReplayLoad = ReplayLoad.loaded(from, until)) =
        ReplayClock(timelines.toList(), load)

    @Test
    fun `time is skipped only where every aircraft is out of sight`() {
        val a = timeline(minutes(at(10, 0), at(10, 2)) + minutes(at(10, 30), at(10, 32)))
        val b = timeline(minutes(at(10, 1), at(10, 20)))

        // b is still moving after a's first stretch
        clock(a, b).advance(day, at(10, 2), 1_000) shouldBe Step(at(10, 2) + 1_000, playing = true)
        clock(a).advance(day, at(10, 2), 1_000) shouldBe Step(at(10, 30) + 1_000, playing = true)
        // Both out of sight from 10:20 to 10:30
        clock(a, b).advance(day, at(10, 20), 1_000) shouldBe Step(at(10, 30) + 1_000, playing = true)
    }

    @Test
    fun `a single sighting is rested on only while nothing else moves`() {
        val sighting = timeline(listOf(TrailPoint(50.0, 8.0, 35_000.0, at(10, 5))) + listOf(TrailPoint(50.0, 8.0, 35_000.0, at(10, 15))))
        val moving = timeline(minutes(at(10, 0), at(10, 10)))

        clock(sighting).advance(day, at(10, 4), 120_000) shouldBe Step(at(10, 5), playing = true, holdMs = HistoryTimeline.SIGHTING_HOLD_MS)
        clock(sighting, moving).advance(day, at(10, 4), 120_000) shouldBe Step(at(10, 6), playing = true)
        // Once the other aircraft is gone, the next sighting holds again
        clock(sighting, moving).advance(day, at(10, 9), 600_000) shouldBe
                Step(at(10, 15), playing = true, holdMs = HistoryTimeline.SIGHTING_HOLD_MS)
    }

    @Test
    fun `playback waits at the start of an hour that is not loaded, also behind an empty loaded one`() {
        val a = timeline(minutes(at(10, 0), at(10, 5)))
        val b = timeline(minutes(at(13, 10), at(13, 20)))
        // 10:00 and 11:00 loaded, 11:00 has nobody; 12:00 unknown; 13:00 loaded
        val load = ReplayLoad.loaded(from, until).with(at(12, 0), HourState.UNKNOWN)

        clock(a, b, load = load).advance(day, at(10, 4), 120_000) shouldBe
                Step(at(12, 0), playing = true, buffering = true, blockingHour = at(12, 0))
        // Held there while it loads
        clock(a, b, load = load).advance(day, at(12, 0), 60_000) shouldBe
                Step(at(12, 0), playing = true, buffering = true, blockingHour = at(12, 0))
        clock(a, b, load = load.with(at(12, 0), HourState.LOADING)).advance(day, at(10, 4), 120_000).buffering shouldBe true
        clock(a, b, load = load.with(at(12, 0), HourState.FAILED)).advance(day, at(10, 4), 120_000) shouldBe
                Step(at(12, 0), playing = true, buffering = true, blockingHour = at(12, 0))

        // Loaded and empty, it is skipped like any time without positions
        clock(a, b, load = load.with(at(12, 0), HourState.LOADED)).advance(day, at(10, 4), 120_000) shouldBe
                Step(at(13, 10) + 60_000, playing = true)
    }

    @Test
    fun `an hour not loaded is waited for even while an aircraft moves through it`() {
        val a = timeline(minutes(at(11, 50), at(12, 10)))
        val load = ReplayLoad.loaded(from, until).with(at(12, 0), HourState.UNKNOWN)

        clock(a, load = load).advance(day, at(11, 59), 120_000) shouldBe
                Step(at(12, 0), playing = true, buffering = true, blockingHour = at(12, 0))
    }

    @Test
    fun `without any aircraft yet, playing waits for the first hour`() {
        val unknown = ReplayLoad(from, until)
        val nobody = ReplayClock(emptyList(), unknown)

        nobody.playFrom(day, at(10, 30)) shouldBe at(10, 30)
        nobody.advance(day, at(10, 30), 1_000) shouldBe Step(at(10, 30), playing = true, buffering = true, blockingHour = at(10, 0))

        val loaded = ReplayClock(emptyList(), ReplayLoad.loaded(from, until))
        loaded.playFrom(day, at(10, 30)) shouldBe at(10, 30)
        loaded.advance(day, at(10, 30), 1_000) shouldBe Step(at(10, 30), playing = false)
    }

    @Test
    fun `the day ends after the last positions of any aircraft, once everything after them is loaded`() {
        val a = timeline(minutes(at(10, 0), at(10, 2)))
        val b = timeline(minutes(at(10, 50), at(11, 0)))

        clock(a, b).advance(day, at(10, 0), 3_600_000) shouldBe Step(at(11, 0), playing = false)
        clock(a, b).playFrom(day, at(11, 0)) shouldBe at(10, 0)
        clock(a, b).playFrom(day, at(10, 30)) shouldBe at(10, 30)

        val later = ReplayLoad.loaded(from, until).with(at(13, 0), HourState.UNKNOWN)
        clock(a, b, load = later).advance(day, at(10, 0), 3_600_000) shouldBe
                Step(at(13, 0), playing = true, buffering = true, blockingHour = at(13, 0))
        // Something may still turn up there, Play goes on from the cursor
        clock(a, b, load = later).playFrom(day, at(11, 0)) shouldBe at(11, 0)
    }

    @Test
    fun `one aircraft with everything loaded plays like its own timeline`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val windowFrom = at(0, 0, on = date.minusDays(1), zone = berlin)
        val windowUntil = at(0, 0, on = date.plusDays(2), zone = berlin)
        fun local(hour: Int, minute: Int, on: LocalDate = date) = at(hour, minute, on = on, zone = berlin)
        val fixtures = listOf(
            // Stretches, a sighting in the gap, another stretch
            listOf(local(10, 0), local(10, 1), local(10, 30), local(11, 0), local(11, 1)),
            // Into the next day
            listOf(local(22, 0), local(22, 1), local(23, 58), local(0, 2, date.plusDays(1))),
        ).map { times -> timeline(times.map { TrailPoint(50.0, 8.0, 35_000.0, it) }, berlin, windowFrom, windowUntil) }
        val replayDay = ReplayDay.of(date, berlin)

        // What the single replay's clock gave before the session clock existed, written out:
        // gaps take no time, a sighting is stopped at for a second, playback ends at the day's last position
        val second = 1_000L
        fun play(at: Long) = Step(at, playing = true)
        fun held(at: Long) = Step(at, playing = true, holdMs = 1_000L)
        fun ended(at: Long) = Step(at, playing = false)
        val start = replayDay.start
        val last = replayDay.end - 1
        val cursors = listOf(start, local(9, 59), local(10, 0), local(10, 0) + 30 * second, local(10, 15), local(10, 30), local(11, 1), local(22, 0), local(23, 58), last)
        val deltas = listOf(0L, second, 30 * second, 600 * second, 3_600 * second, 86_400 * second)
        // By cursor: the steps for each delta, then where Play starts
        val beforeFirst = listOf(play(local(10, 0)), play(local(10, 0) + second), play(local(10, 0) + 30 * second), held(local(10, 30)), held(local(10, 30)), held(local(10, 30)))
        val stretchesAndSighting = listOf(
            beforeFirst to start,
            beforeFirst to local(9, 59),
            beforeFirst to local(10, 0),
            listOf(play(local(10, 0) + 30 * second), play(local(10, 0) + 31 * second), held(local(10, 30)), held(local(10, 30)), held(local(10, 30)), held(local(10, 30))) to local(10, 0) + 30 * second,
            List(6) { held(local(10, 30)) } to local(10, 15),
            listOf(play(local(11, 0)), play(local(11, 0) + second), play(local(11, 0) + 30 * second), ended(local(11, 1)), ended(local(11, 1)), ended(local(11, 1))) to local(10, 30),
            List(6) { ended(local(11, 1)) } to local(10, 0),
            List(6) { ended(local(22, 0)) } to local(10, 0),
            List(6) { ended(local(23, 58)) } to local(10, 0),
            List(6) { ended(last) } to local(10, 0),
        )
        val beforeEvening = listOf(play(local(22, 0)), play(local(22, 0) + second), play(local(22, 0) + 30 * second), ended(last), ended(last), ended(last))
        val intoNextDay = listOf(
            beforeEvening to start,
            beforeEvening to local(9, 59),
            beforeEvening to local(10, 0),
            beforeEvening to local(10, 0) + 30 * second,
            beforeEvening to local(10, 15),
            beforeEvening to local(10, 30),
            beforeEvening to local(11, 1),
            beforeEvening to local(22, 0),
            listOf(play(local(23, 58)), play(local(23, 58) + second), play(local(23, 58) + 30 * second), ended(last), ended(last), ended(last)) to local(23, 58),
            listOf(play(last), ended(last), ended(last), ended(last), ended(last), ended(last)) to local(22, 0),
        )

        fixtures.zip(listOf(stretchesAndSighting, intoNextDay)).forEach { (timeline, expected) ->
            val ownDay = timeline.day(date)
            val clocks = listOf(
                ReplayClock(listOf(timeline), ReplayLoad.loaded(windowFrom, windowUntil)),
                ReplayClock(listOf(timeline), ReplayLoad.COMPLETE),
            )
            cursors.zip(expected).forEach { (cursor, row) ->
                val (steps, playFrom) = row
                deltas.zip(steps).forEach { (delta, step) ->
                    clocks.forEach { clock -> clock.advance(replayDay, cursor, delta) shouldBe step }
                    timeline.advance(ownDay, cursor, delta) shouldBe step
                }
                clocks.forEach { clock -> clock.playFrom(replayDay, cursor) shouldBe playFrom }
                timeline.playFrom(ownDay, cursor) shouldBe playFrom
            }
        }
    }
}

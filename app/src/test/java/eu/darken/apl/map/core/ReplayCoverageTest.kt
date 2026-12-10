package eu.darken.apl.map.core

import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ReplayCoverageTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)
    private val loaded = ReplayLoad.loaded(day.start, day.end)

    private fun at(hour: Int, minute: Int, on: LocalDate = date, zone: ZoneId = utc): Long =
        LocalDateTime.of(on, LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    /** One point a minute from [start] to [end], both included. */
    private fun minutes(start: Long, end: Long) = (start..end step 60_000L).map { TrailPoint(50.0, 8.0, 35_000.0, it) }

    private fun sighting(time: Long) = TrailPoint(51.0, 9.0, 20_000.0, time)

    private fun timeline(points: List<TrailPoint>, zone: ZoneId = utc, from: Long = day.start - 86_400_000L, until: Long = day.end + 86_400_000L) =
        HistoryTimeline(AircraftHistoryTracks.Track(points.sortedBy { it.observedAt }, 300_000L, from, until), zone)

    @Test
    fun `overlapping stretches of two aircraft are one, apart ones stay apart`() {
        val a = timeline(minutes(at(10, 0), at(10, 30)) + minutes(at(12, 0), at(12, 10)))
        val b = timeline(minutes(at(10, 20), at(11, 0)))

        val coverage = ReplayCoverage.of(listOf(a, b), loaded, day)

        coverage.stretches shouldBe listOf(at(10, 0) to at(11, 0), at(12, 0) to at(12, 10))
    }

    @Test
    fun `sightings of all aircraft, once each and in order`() {
        val a = timeline(minutes(at(10, 0), at(10, 5)) + sighting(at(14, 0)))
        val b = timeline(minutes(at(11, 0), at(11, 5)) + sighting(at(13, 0)) + sighting(at(14, 0)))

        ReplayCoverage.of(listOf(a, b), loaded, day).sightings shouldBe listOf(at(13, 0), at(14, 0))
    }

    @Test
    fun `hours not loaded yet are joined, a failed one is flagged`() {
        val loading = loaded.with(at(15, 0), HourState.LOADING).with(at(16, 0), HourState.UNKNOWN)

        val waiting = ReplayCoverage.of(emptyList(), loading, day)
        waiting.notLoaded shouldBe listOf(at(15, 0) to at(17, 0))
        waiting.failed shouldBe false

        val failed = ReplayCoverage.of(emptyList(), loading.with(at(20, 0), HourState.FAILED), day)
        failed.notLoaded shouldBe listOf(at(15, 0) to at(17, 0), at(20, 0) to at(21, 0))
        failed.failed shouldBe true

        // Another day's failure is not this day's
        ReplayCoverage.of(emptyList(), loaded.with(day.end + 3_600_000L, HourState.FAILED), day).failed shouldBe false
    }

    @Test
    fun `the day the clocks go back covers its 25 hours`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val fallBack = LocalDate.of(2026, 10, 25)
        val long = ReplayDay.of(fallBack, berlin)
        val load = ReplayLoad(long.start - 86_400_000L, long.end + 86_400_000L)
        // From before midnight into the day, and up to its last minutes
        val track = timeline(
            minutes(at(23, 50, fallBack.minusDays(1), berlin), at(0, 10, fallBack, berlin)) +
                    minutes(at(23, 50, fallBack, berlin), at(0, 10, fallBack.plusDays(1), berlin)),
            zone = berlin,
            from = load.from,
            until = load.until,
        )

        val coverage = ReplayCoverage.of(listOf(track), load, long)

        (long.end - long.start) shouldBe 25 * 3_600_000L
        coverage.stretches shouldBe listOf(long.start to at(0, 10, fallBack, berlin), at(23, 50, fallBack, berlin) to long.end)
        coverage.notLoaded shouldBe listOf(long.start to long.end)
        coverage.failed shouldBe false
    }
}

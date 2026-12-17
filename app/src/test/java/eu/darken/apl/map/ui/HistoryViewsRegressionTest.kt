package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.AircraftHistoryTracks.Bounds
import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.AircraftHistoryTracks.Segment
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.RequestedHours
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Regressions of history loading on demand in [HistoryViews]. */
class HistoryViewsRegressionTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)
    private val days = listOf(date.minusDays(1), date, date.plusDays(1))
    private val sessionFrom = ReplayDay.of(days.first(), utc).start
    private val sessionUntil = ReplayDay.of(days.last(), utc).end
    private val hour = ReplayLoad.HOUR_MS
    private val beforeMidnight = day.start - hour

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    /** One segment of [points] owning [bounds]; nothing outside them is loaded for the aircraft. */
    private fun bounded(points: List<TrailPoint>, bounds: Bounds) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            maxGapMs = 300_000L,
            from = day.start - 72 * hour,
            until = day.end + 72 * hour,
            segments = listOf(Segment.bounded(points.map { HistoryPoint(it, Provenance.OBSERVED) }, bounds)),
        ),
        utc,
    )

    @Test
    fun `without a flight a failed boundary hour shows not loaded rather than no flight`() {
        val view = HistoryViews(days, utc, sessionFrom, sessionUntil).of(
            state = MapFrames.State(day = date, cursor = at(10, 0)),
            snapshot = ReplaySnapshot(
                mapOf("AAAAAA" to bounded(emptyList(), Bounds(day.start, day.end))),
                ReplayLoad.loaded(day.start, day.end),
                "AAAAAA",
                version = 1,
                requested = RequestedHours(
                    "AAAAAA",
                    revision = 1,
                    states = mapOf(beforeMidnight to RequestedHours.State.FAILED),
                    held = false,
                ),
            ),
            stats = true,
        )

        view.statsFlight.shouldBeNull()
        view.statsEmpty shouldBe StatsEmpty.NOT_LOADED
    }
}

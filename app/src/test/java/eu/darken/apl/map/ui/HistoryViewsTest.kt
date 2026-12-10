package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class HistoryViewsTest : BaseTest() {

    private val utc = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 10, 14)
    private val day = ReplayDay.of(date, utc)
    private val days = listOf(date.minusDays(1), date, date.plusDays(1))

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(utc).toInstant().toEpochMilli()

    private fun minutes(start: Long, end: Long) = (start..end step 60_000L).map { TrailPoint(50.0, 8.0, 35_000.0, it) }

    private val a = HistoryTimeline(
        AircraftHistoryTracks.Track(
            minutes(at(10, 0), at(10, 30)),
            300_000L,
            day.start,
            day.end,
            runs = listOf(HistoryRunSpan(kind = HistoryRunSpan.KIND_CALLSIGN, value = "DLH4", startAt = at(10, 0), lastSeenAt = at(10, 30))),
        ),
        utc,
    )
    private val b = HistoryTimeline(AircraftHistoryTracks.Track(minutes(at(10, 20), at(11, 0)), 300_000L, day.start, day.end), utc)

    // 12:00 failed, 13:00 still loading
    private val load = ReplayLoad.loaded(day.start, day.end)
        .with(at(12, 0), ReplayLoad.HourState.FAILED)
        .with(at(13, 0), ReplayLoad.HourState.LOADING)

    private fun snapshot(highlight: String?) = ReplaySnapshot(mapOf("AAAAAA" to a, "BBBBBB" to b), load, highlight, version = 1)

    private val state = MapFrames.State(day = date, cursor = at(10, 15), playing = true, buffering = true)

    @Test
    fun `a session without a highlight shows the session and no aircraft`() {
        val view = HistoryViews(days, utc).of(state, snapshot(highlight = null))

        view.zone shouldBe utc
        view.day shouldBe day
        view.cursor shouldBe at(10, 15)
        view.playing shouldBe true
        view.buffering shouldBe true
        view.canGoBack shouldBe true
        view.canGoForward shouldBe true
        view.aircraftCount shouldBe 2
        view.reducedDetail shouldBe false
        view.coverage.stretches shouldBe listOf(at(10, 0) to at(11, 0))
        view.coverage.notLoaded shouldBe listOf(at(12, 0) to at(14, 0))
        view.coverage.failed shouldBe true

        view.hex.shouldBeNull()
        view.timeline.shouldBeNull()
        view.aircraftDay.shouldBeNull()
        view.callsign.shouldBeNull()
        view.aircraftSpans shouldBe emptyList()
    }

    @Test
    fun `a highlighted aircraft is described as before, with the session around it`() {
        val view = HistoryViews(days, utc).of(state, snapshot(highlight = "AAAAAA"))

        view.hex shouldBe "AAAAAA"
        view.timeline shouldBeSameInstanceAs a
        view.aircraftDay shouldBeSameInstanceAs a.day(date)
        view.callsign shouldBe "DLH4"
        view.aircraftSpans shouldBe a.day(date).spansWith(load)
        view.aircraftSpans.filter { it.kind == HistoryTimeline.SpanKind.NOT_LOADED }.map { it.start to it.end } shouldBe
                listOf(at(12, 0) to at(14, 0))
        view.day shouldBe day
        view.aircraftCount shouldBe 2
        view.coverage.failed shouldBe true
    }

    @Test
    fun `the first and last days of the session can't be left further`() {
        val views = HistoryViews(days, utc)

        views.of(state.copy(day = days.first()), snapshot(null)).canGoBack shouldBe false
        views.of(state.copy(day = days.last()), snapshot(null)).canGoForward shouldBe false
    }

    @Test
    fun `only an area session notes that it shows airborne aircraft only`() {
        HistoryViews(days, utc, airborneOnly = true).of(state, snapshot(null)).airborneOnly shouldBe true
        HistoryViews(days, utc).of(state, snapshot(null)).airborneOnly shouldBe false
    }
}

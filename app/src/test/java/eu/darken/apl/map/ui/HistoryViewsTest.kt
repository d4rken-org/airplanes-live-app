package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.AircraftHistoryTracks.Bounds
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.AircraftHistoryTracks.Segment
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.RequestedHours
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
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

    // Covers all of [days]
    private val sessionFrom = ReplayDay.of(days.first(), utc).start
    private val sessionUntil = ReplayDay.of(days.last(), utc).end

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
        val view = HistoryViews(days, utc, sessionFrom, sessionUntil).of(state, snapshot(highlight = null))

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
        val view = HistoryViews(days, utc, sessionFrom, sessionUntil).of(state, snapshot(highlight = "AAAAAA"))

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
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)

        views.of(state.copy(day = days.first()), snapshot(null)).canGoBack shouldBe false
        views.of(state.copy(day = days.last()), snapshot(null)).canGoForward shouldBe false
    }

    @Test
    fun `the oldest and newest days show only the part the session covers`() {
        val from = LocalDateTime.of(days.first(), LocalTime.of(14, 30)).atZone(utc).toInstant().toEpochMilli()
        val until = LocalDateTime.of(days.last(), LocalTime.of(9, 15)).atZone(utc).toInstant().toEpochMilli()
        val views = HistoryViews(days, utc, from, until)

        views.of(state.copy(day = days.first(), cursor = from), snapshot(null)).let {
            it.shownStart shouldBe from
            it.shownEnd shouldBe it.day.end
        }
        views.of(state, snapshot(null)).let {
            it.shownStart shouldBe day.start
            it.shownEnd shouldBe day.end
        }
        views.of(state.copy(day = days.last(), cursor = until - 1), snapshot(null)).let {
            it.shownStart shouldBe it.day.start
            it.shownEnd shouldBe until
        }
    }

    @Test
    fun `a day the session covers none of shows whole`() {
        val outside = date.plusDays(5)
        val view = HistoryViews(days, utc, sessionFrom, sessionUntil)
            .of(state.copy(day = outside, cursor = ReplayDay.of(outside, utc).start), snapshot(null))

        view.shownStart shouldBe view.day.start
        view.shownEnd shouldBe view.day.end
    }

    @Test
    fun `Stats pads a flight cut at the session's end only up to that end`() {
        val until = at(10, 20)
        val timeline = bounded(climbing(at(10, 0), at(10, 19)), Bounds(at(10, 0), at(12, 0)))

        val view = HistoryViews(listOf(date), utc, day.start, until).of(
            state = MapFrames.State(day = date, cursor = at(10, 10)),
            snapshot = ReplaySnapshot(mapOf("AAAAAA" to timeline), ReplayLoad.loaded(day.start, until), "AAAAAA", version = 1),
            stats = true,
        )

        val flight = view.statsFlight.shouldNotBeNull()
        (flight.flight.end + HistoryFlights.PAD_MS > until) shouldBe true
        flight.rangeEnd shouldBe until
    }

    @Test
    fun `only an area session notes that it shows airborne aircraft only`() {
        HistoryViews(days, utc, sessionFrom, sessionUntil, airborneOnly = true).of(state, snapshot(null)).airborneOnly shouldBe true
        HistoryViews(days, utc, sessionFrom, sessionUntil).of(state, snapshot(null)).airborneOnly shouldBe false
    }

    @Test
    fun `Whole day is offered for an area or several aircraft, not for one`() {
        fun aircraft(vararg ids: String) = mockk<AircraftSource> { every { hexes } returns ids.toList() }

        HistoryViews.wholeDayOffered(mockk<WatchAreaSource>()) shouldBe true
        HistoryViews.wholeDayOffered(aircraft("AAAAAA", "BBBBBB")) shouldBe true
        HistoryViews.wholeDayOffered(aircraft("AAAAAA")) shouldBe false
        // The legacy single replay, handed everything
        HistoryViews.wholeDayOffered(null) shouldBe false
    }

    @Test
    fun `whether Whole day is offered stays with the session, also without a highlight`() {
        val offered = HistoryViews(days, utc, sessionFrom, sessionUntil, wholeDayOffered = true)
        offered.of(state, snapshot(highlight = "AAAAAA"), wholeDay = true).let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe true
        }
        offered.of(state, snapshot(highlight = null)).let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe false
        }

        val single = HistoryViews(days, utc, sessionFrom, sessionUntil)
        single.of(state, snapshot(highlight = "AAAAAA")).wholeDayOffered shouldBe false
        single.of(state, snapshot(highlight = null)).wholeDayOffered shouldBe false
    }

    /** [count] edges from midnight, one every [intervalMs], each in the band [altitudeOf] gives its end. */
    private fun dense(count: Int, intervalMs: Long, altitudeOf: (Int) -> Double) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            (0..count).map { TrailPoint(50.0, 8.0, altitudeOf(it), day.start + it * intervalMs) },
            300_000L,
            day.start,
            day.end,
        ),
        utc,
    )

    private fun crowd(timeline: HistoryTimeline) = ReplaySnapshot(mapOf("CCCCCC" to timeline), load, null, version = 1)

    @Test
    fun `with Whole day, reduced detail follows the shown aircraft above the line or edge limit`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)

        // Below the edge limit, but every edge changes band: more lines than the line limit
        views.of(state, crowd(dense(6_001, 10_000L) { if (it % 2 == 0) 1_000.0 else 5_000.0 }), wholeDay = true)
            .reducedDetail shouldBe true

        views.of(state, snapshot(null), wholeDay = true).reducedDetail shouldBe false

        // One band, but more edges than the edge limit
        views.of(state, crowd(dense(60_001, 1_000L) { 35_000.0 }), wholeDay = true).reducedDetail shouldBe true
    }

    @Test
    fun `without Whole day, reduced detail follows the tail's hours around the cursor`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        // More edges than the edge limit, all before 02:00
        val busy = crowd(dense(65_000, 100L) { 35_000.0 })
        val night = state.copy(cursor = at(0, 30))

        // The busy hours are far from 10:15
        val quiet = views.of(state, busy)
        quiet.reducedDetail shouldBe false
        views.of(state, busy, wholeDay = true).reducedDetail shouldBe true
        views.of(state, busy).reducedDetail shouldBe false

        val moved = views.of(night, busy)
        moved.reducedDetail shouldBe true
        moved.coverage shouldBeSameInstanceAs quiet.coverage

        // Many band changes are no reason without Whole day: nothing is merged. All of them lie in the tail's hours
        val banded = crowd(dense(6_001, 1_000L) { if (it % 2 == 0) 1_000.0 else 5_000.0 })
        views.of(night, banded).reducedDetail shouldBe false
        views.of(night, banded, wholeDay = true).reducedDetail shouldBe true
        views.of(night, banded).reducedDetail shouldBe false
    }

    @Test
    fun `a one-aircraft session notes reduced detail by the Whole day it draws`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        val banded = crowd(dense(6_001, 1_000L) { if (it % 2 == 0) 1_000.0 else 5_000.0 })

        val view = views.of(state.copy(cursor = at(0, 30)), banded, wholeDay = false, drawsWholeDay = true)

        view.wholeDay shouldBe false
        view.reducedDetail shouldBe true
    }

    // Stats: the flight's ends

    private val hour = ReplayLoad.HOUR_MS

    /** Airborne from [from] through [until] every [interval], climbing from 1,000 ft by 500 ft a point. */
    private fun climbing(from: Long, until: Long, interval: Long = 60_000L) =
        (from..until step interval).mapIndexed { i, time -> TrailPoint(50.0, 8.0, 1_000.0 + i * 500, time, onGround = false) }

    /** One segment of [points] owning [bounds]; nothing outside them is loaded for the aircraft. */
    private fun bounded(points: List<TrailPoint>, bounds: Bounds, omittedUntil: Long? = null) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            maxGapMs = 300_000L,
            from = day.start - 72 * hour,
            until = day.end + 72 * hour,
            segments = listOf(Segment.bounded(points.map { HistoryPoint(it, Provenance.OBSERVED) }, bounds)),
            omittedUntil = omittedUntil,
        ),
        utc,
    )

    // Takes off before the shown day: cut at the hour before its start, landing not seen
    private val overMidnight = bounded(climbing(at(0, 0), at(0, 30)), Bounds(at(0, 0), at(2, 0)))
    private val beforeMidnight = day.start - hour

    // The hours either side of the shown day, asked for while Stats is on
    private val boundary = setOf(beforeMidnight, day.end)
    private val settled = ReplayLoad.loaded(day.start, day.end)
    private val unsettled = settled.with(at(12, 0), ReplayLoad.HourState.LOADING)

    private fun statsView(
        timeline: HistoryTimeline,
        cursor: Long = at(0, 10),
        load: ReplayLoad = settled,
        requested: RequestedHours? = null,
        problem: ReplaySource.Problem = ReplaySource.Problem.NONE,
        stats: Boolean = true,
    ) = HistoryViews(days, utc, sessionFrom, sessionUntil).of(
        state = MapFrames.State(day = date, cursor = cursor),
        snapshot = ReplaySnapshot(mapOf("AAAAAA" to timeline), load, "AAAAAA", version = 1, requested = requested),
        problem = problem,
        stats = stats,
    )

    private fun requested(state: RequestedHours.State, hex: String = "AAAAAA", held: Boolean = false) =
        RequestedHours(hex, revision = 1, states = mapOf(beforeMidnight to state), held = held)

    @Test
    fun `with Stats off no flight, end or hour is worked out`() {
        val view = statsView(overMidnight, stats = false)

        view.statsFlight.shouldBeNull()
        view.statsTakeOff.shouldBeNull()
        view.statsLanding.shouldBeNull()
        view.statsHours shouldBe emptySet()
        view.statsPending shouldBe false
    }

    @Test
    fun `a take-off cut before the shown day is asked for and loading while the cursor is at the flight`() {
        val view = statsView(overMidnight, load = unsettled)

        view.statsHours shouldBe boundary
        view.statsTakeOff shouldBe StatsEnd.Loading
        view.statsLanding shouldBe StatsEnd.NotSeen
        view.statsPending shouldBe true
        view.showRetry shouldBe false
    }

    @Test
    fun `away from the flight its cut hour is asked for once the whole day loaded, loading until then`() {
        val waiting = statsView(overMidnight, cursor = at(12, 0), load = unsettled)
        val flight = waiting.statsFlight.shouldNotBeNull()
        flight.cursorInRange shouldBe false
        HistoryViews.statsHours(flight, day, unsettled) shouldBe emptySet()
        waiting.statsHours shouldBe boundary
        waiting.statsTakeOff shouldBe StatsEnd.Loading
        waiting.statsPending shouldBe true

        HistoryViews.statsHours(flight, day, settled) shouldBe setOf(beforeMidnight)
        statsView(overMidnight, cursor = at(12, 0), load = settled).statsHours shouldBe boundary
    }

    @Test
    fun `the requested hour's state tells the take-off's`() {
        statsView(overMidnight, requested = requested(RequestedHours.State.LOADING)).statsTakeOff shouldBe StatsEnd.Loading

        val failed = statsView(overMidnight, requested = requested(RequestedHours.State.FAILED))
        failed.statsTakeOff shouldBe StatsEnd.NotLoaded(retryable = true)
        failed.statsPending shouldBe false
        failed.showRetry shouldBe true

        // Loaded, and the flight still runs into it: the hour came without the take-off
        val loaded = statsView(overMidnight, requested = requested(RequestedHours.State.LOADED))
        loaded.statsTakeOff shouldBe StatsEnd.NotSeen
        loaded.statsPending shouldBe false
        loaded.showRetry shouldBe false
    }

    @Test
    fun `another aircraft's request says nothing of the take-off`() {
        val view = statsView(overMidnight, requested = requested(RequestedHours.State.FAILED, hex = "BBBBBB"))

        view.statsTakeOff shouldBe StatsEnd.Loading
        view.showRetry shouldBe false
    }

    @Test
    fun `while a problem holds loading the take-off is not loaded, a failed one can't be retried when the problem is terminal`() {
        statsView(overMidnight, requested = requested(RequestedHours.State.LOADING, held = true)).statsTakeOff shouldBe
                StatsEnd.NotLoaded(retryable = false)
        statsView(overMidnight, problem = ReplaySource.Problem.ALLOWANCE_EXHAUSTED).statsTakeOff shouldBe
                StatsEnd.NotLoaded(retryable = false)

        val terminal = statsView(
            overMidnight,
            requested = requested(RequestedHours.State.FAILED, held = true),
            problem = ReplaySource.Problem.TIER_RESTRICTED,
        )
        terminal.statsTakeOff shouldBe StatsEnd.NotLoaded(retryable = true)
        terminal.showRetry shouldBe false
    }

    @Test
    fun `a take-off cut inside the shown day is left to the day's loading`() {
        val timeline = bounded(climbing(at(10, 0), at(10, 30)), Bounds(at(10, 0), at(12, 0)))

        val loading = statsView(timeline, cursor = at(10, 10), load = settled.with(at(9, 0), ReplayLoad.HourState.LOADING))
        loading.statsHours shouldBe boundary
        loading.statsTakeOff shouldBe StatsEnd.Loading

        val failed = statsView(timeline, cursor = at(10, 10), load = settled.with(at(9, 0), ReplayLoad.HourState.FAILED))
        failed.statsHours shouldBe boundary
        failed.statsTakeOff shouldBe StatsEnd.NotLoaded(retryable = true)
        failed.showRetry shouldBe true
    }

    @Test
    fun `a take-off cut more than a day before the shown day is not loaded and not asked for`() {
        val start = day.start - 25 * hour
        val timeline = bounded(climbing(start, at(0, 10), interval = 300_000L), Bounds(start, at(2, 0)))

        val view = statsView(timeline, cursor = at(0, 5))

        view.statsFlight.shouldNotBeNull().flight.cutHours shouldBe listOf(day.start - 26 * hour)
        view.statsHours shouldBe boundary
        view.statsTakeOff shouldBe StatsEnd.NotLoaded(retryable = false)
        view.showRetry shouldBe false
    }

    @Test
    fun `a take-off the point cap dropped is not loaded and not asked for`() {
        val timeline = bounded(climbing(at(0, 0), at(0, 30)), Bounds(at(0, 0), at(2, 0)), omittedUntil = at(0, 0))

        val view = statsView(timeline)

        view.statsHours shouldBe boundary
        view.statsTakeOff shouldBe StatsEnd.NotLoaded(retryable = false)
        view.statsPending shouldBe false
        view.showRetry shouldBe false
    }

    @Test
    fun `without a flight Stats still asks for the hours either side of the shown day`() {
        val view = statsView(bounded(emptyList(), Bounds(day.start, day.end)), cursor = at(10, 0))

        view.statsFlight.shouldBeNull()
        view.statsEmpty shouldBe StatsEmpty.NO_FLIGHT
        view.statsHours shouldBe boundary
    }

    @Test
    fun `without a flight the hour before the shown day failing offers Retry, and once it loaded there is no flight`() {
        val empty = bounded(emptyList(), Bounds(day.start, day.end))

        val failed = statsView(empty, cursor = at(10, 0), requested = requested(RequestedHours.State.FAILED))
        failed.statsFlight.shouldBeNull()
        failed.statsEmpty shouldBe StatsEmpty.NOT_LOADED
        failed.showRetry shouldBe true

        val loaded = statsView(empty, cursor = at(10, 0), requested = requested(RequestedHours.State.LOADED))
        loaded.statsFlight.shouldBeNull()
        loaded.statsEmpty shouldBe StatsEmpty.NO_FLIGHT
        loaded.showRetry shouldBe false
    }

    @Test
    fun `without a flight an hour beside the shown day still to load keeps Stats loading`() {
        val empty = bounded(emptyList(), Bounds(day.start, day.end))
        // The session's load has the hour after the day unknown, and nothing was asked for yet
        val unloadedAfter = ReplayLoad.loaded(day.start, day.end + hour).with(day.end, ReplayLoad.HourState.UNKNOWN)

        statsView(empty, cursor = at(10, 0), requested = requested(RequestedHours.State.LOADING)).statsEmpty shouldBe
            StatsEmpty.LOADING
        statsView(empty, cursor = at(10, 0), load = unloadedAfter).statsEmpty shouldBe StatsEmpty.LOADING
        statsView(empty, cursor = at(10, 0), requested = requested(RequestedHours.State.LOADING, held = true)).let {
            it.statsEmpty shouldBe StatsEmpty.NOT_LOADED
            it.showRetry shouldBe false
        }
    }

    @Test
    fun `Stats asks for no hour outside the session, and for none without a highlight`() {
        val firstDay = ReplayDay.of(days.first(), utc)
        val lastDay = ReplayDay.of(days.last(), utc)

        HistoryViews.boundaryHours(firstDay, sessionFrom, sessionUntil) shouldBe setOf(firstDay.end)
        HistoryViews.boundaryHours(lastDay, sessionFrom, sessionUntil) shouldBe setOf(lastDay.start - hour)
        // A session ending within the day has no hour after it
        HistoryViews.boundaryHours(day, day.start - 30 * 60_000L, day.end - 1) shouldBe setOf(beforeMidnight)

        HistoryViews(days, utc, sessionFrom, sessionUntil).of(state, snapshot(highlight = null), stats = true).statsHours shouldBe emptySet()
    }

    @Test
    fun `in a zone half an hour off UTC the hours either side are those just outside the day's hours`() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val local = ReplayDay.of(date, kolkata)
        // 00:00 local is 18:30 UTC the day before: the day's first hour starts at 18:00 UTC
        val firstHour = ReplayLoad.hourOf(local.start)
        val lastHour = ReplayLoad.hourOf(local.end - 1)

        HistoryViews.boundaryHours(local, local.start - 72 * hour, local.end + 72 * hour) shouldBe
            setOf(firstHour - hour, lastHour + hour)
    }
}

package eu.darken.apl.map.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.RequestedHours
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryRunSpan
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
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

    // Stats

    private val hour = ReplayLoad.HOUR_MS
    private val nextDay = date.plusDays(1)

    private fun hoursOver(start: Long, end: Long): List<Long> = (ReplayLoad.hourOf(start) until end step hour).toList()

    /** Airborne from [from] through [until] a point a minute, climbing from 1,000 ft by 500 ft a point. */
    private fun climbing(from: Long, until: Long) =
        (from..until step 60_000L).mapIndexed { i, time -> TrailPoint(50.0, 8.0, 1_000.0 + i * 500, time, onGround = false) }

    /** The aircraft's [points] over the session, its loaded hours those with points unless [hours] says otherwise. */
    private fun timelineOf(
        points: List<TrailPoint>,
        hours: List<Long> = points.map { ReplayLoad.hourOf(it.observedAt) }.distinct(),
        final: Boolean = true,
        omittedUntil: Long? = null,
    ) = HistoryTimeline(
        AircraftHistoryTracks.Track(
            points = points,
            maxGapMs = 300_000L,
            from = sessionFrom,
            until = sessionUntil,
            omittedUntil = omittedUntil,
            hours = hours.map { HistoryHourStatus(it, HistoryHourStatus.COVERAGE_FULL, isFinal = final) },
        ),
        utc,
    )

    /** The session's load: `[from, until)` loaded, the rest of the session not yet. */
    private fun loadOf(from: Long = day.start, until: Long = day.end) =
        ReplayLoad(sessionFrom, sessionUntil, hours = hoursOver(from, until).associateWith { ReplayLoad.HourState.LOADED })

    /** [timeline]'s leg from its first to its last point. */
    private fun legOf(points: List<TrailPoint>) = testLeg(points.first().observedAt, points.last().observedAt, points.size)

    private fun statsView(
        timeline: HistoryTimeline,
        legs: StatsLegs,
        cursor: Long = at(10, 10),
        shown: LocalDate = date,
        load: ReplayLoad = loadOf(),
        requested: RequestedHours? = null,
        problem: ReplaySource.Problem = ReplaySource.Problem.NONE,
        others: Map<String, HistoryTimeline> = emptyMap(),
        views: HistoryViews = HistoryViews(days, utc, sessionFrom, sessionUntil),
        stats: Boolean = true,
        retained: RetainedLeg? = null,
    ) = views.of(
        state = MapFrames.State(day = shown, cursor = cursor),
        snapshot = ReplaySnapshot(others + ("AAAAAA" to timeline), load, "AAAAAA", version = 1, requested = requested),
        problem = problem,
        stats = stats,
        legs = legs,
        retained = retained,
    )

    // Airborne 10:00 to 10:30, its leg listed as it loaded
    private val morning = climbing(at(10, 0), at(10, 30))
    private val morningLeg = legOf(morning)

    @Test
    fun `with Stats off nothing of Stats is worked out`() {
        val view = statsView(timelineOf(morning), readyLegs("AAAAAA", morningLeg), stats = false)

        view.statsFlight.shouldBeNull()
        view.statsTakeOff.shouldBeNull()
        view.statsGraph.shouldBeNull()
        view.statsEmpty.shouldBeNull()
        view.statsHours shouldBe emptySet()
        view.statsSpans shouldBe emptyList()
    }

    @Test
    fun `a leg whose loaded positions are its points is complete, with both ends seen`() {
        val view = statsView(timelineOf(morning), readyLegs("AAAAAA", morningLeg))

        val flight = view.statsFlight.shouldNotBeNull()
        flight.leg shouldBe morningLeg
        flight.revision shouldBe "r1"
        flight.rangeStart shouldBe at(9, 55)
        flight.rangeEnd shouldBe at(10, 35)
        flight.cursorInRange shouldBe true
        view.statsTakeOff shouldBe StatsEnd.Seen(at(10, 0))
        view.statsLanding shouldBe StatsEnd.Seen(at(10, 30))
        view.statsGraph shouldBe StatsGraph.Complete
        view.statsHours shouldBe emptySet()
        view.statsSpans.none { it.kind == HistoryTimeline.SpanKind.NOT_LOADED } shouldBe true
        view.showRetry shouldBe false
    }

    @Test
    fun `the ends show the leg's take-off and landing times, the range and members its first and last points`() {
        val leg = testLeg(at(10, 0), at(10, 30), pointCount = morning.size, departureAt = at(9, 58), arrivalAt = at(10, 33))

        val view = statsView(timelineOf(morning), readyLegs("AAAAAA", leg))

        view.statsTakeOff shouldBe StatsEnd.Seen(at(9, 58))
        view.statsLanding shouldBe StatsEnd.Seen(at(10, 33))
        val flight = view.statsFlight.shouldNotBeNull()
        flight.rangeStart shouldBe at(9, 55)
        flight.rangeEnd shouldBe at(10, 35)
        flight.flight.firstMemberAt shouldBe at(10, 0)
        flight.flight.lastMemberAt shouldBe at(10, 30)
        view.statsGraph shouldBe StatsGraph.Complete
    }

    @Test
    fun `a leg with other points than those loaded is a mismatch`() {
        statsView(timelineOf(morning), readyLegs("AAAAAA", morningLeg.copy(pointCount = 32))).statsGraph shouldBe StatsGraph.Mismatch
        statsView(timelineOf(morning, hours = listOf(at(9, 0), at(10, 0))), readyLegs("AAAAAA", morningLeg.copy(firstAt = at(9, 59)))).statsGraph shouldBe StatsGraph.Mismatch
        statsView(timelineOf(morning), readyLegs("AAAAAA", morningLeg.copy(lastAt = at(10, 31)))).statsGraph shouldBe StatsGraph.Mismatch
    }

    @Test
    fun `an hour loaded without a chunk can't be verified, the same hour with its chunk can`() {
        // 11:00 is covered for the session, but no chunk of it reached the aircraft
        val points = climbing(at(10, 30), at(12, 30))
        val leg = legOf(points)
        val loaded = points.filter { ReplayLoad.hourOf(it.observedAt) != at(11, 0) }

        statsView(timelineOf(loaded), readyLegs("AAAAAA", leg), cursor = at(11, 0)).let {
            it.statsFlight.shouldNotBeNull().leg shouldBe leg
            it.statsTakeOff shouldBe StatsEnd.Seen(at(10, 30))
            it.statsLanding shouldBe StatsEnd.Seen(at(12, 30))
            it.statsSpans.none { span -> span.kind == HistoryTimeline.SpanKind.NOT_LOADED } shouldBe true
            it.statsGraph shouldBe StatsGraph.NotVerifiable
        }
        statsView(
            timelineOf(loaded, hours = listOf(at(10, 0), at(11, 0), at(12, 0))),
            readyLegs("AAAAAA", leg),
            cursor = at(11, 0),
        ).statsGraph shouldBe StatsGraph.Mismatch
    }

    @Test
    fun `an extra hour the request reports loaded without a chunk can't be verified`() {
        val points = climbing(at(23, 30), day.end + 30 * 60_000L)
        val leg = legOf(points)
        val beforeMidnight = points.filter { it.observedAt < day.end }
        val requested = RequestedHours("AAAAAA", revision = 1, states = mapOf(day.end to RequestedHours.State.LOADED), held = false)

        statsView(timelineOf(beforeMidnight), readyLegs("AAAAAA", leg), cursor = at(23, 40), requested = requested).let {
            it.statsFlight.shouldNotBeNull().leg shouldBe leg
            it.statsGraph shouldBe StatsGraph.NotVerifiable
        }
        statsView(
            timelineOf(beforeMidnight, hours = listOf(at(23, 0), day.end)),
            readyLegs("AAAAAA", leg),
            cursor = at(23, 40),
            requested = requested,
        ).statsGraph shouldBe StatsGraph.Mismatch
    }

    @Test
    fun `a flight list of another aircraft than the highlighted one shows no flight, as loading`() {
        val view = statsView(timelineOf(morning), readyLegs("BBBBBB", morningLeg))

        view.statsFlight.shouldBeNull()
        view.statsGraph.shouldBeNull()
        view.statsEmpty shouldBe StatsEmpty.LOADING
        view.statsListRetryable shouldBe false
        view.showRetry shouldBe false
        view.statsHours shouldBe emptySet()
        // The same aircraft, whatever the case of its hex
        statsView(timelineOf(morning), readyLegs("aaaaaa", morningLeg)).statsFlight.shouldNotBeNull()
    }

    @Test
    fun `a leg that may still change or reaches beyond what is kept can't be verified`() {
        fun graph(
            leg: FlightLeg = morningLeg,
            timeline: HistoryTimeline = timelineOf(morning),
            from: Long = sessionFrom,
            until: Long = sessionUntil,
        ) = statsView(timeline, readyLegs("AAAAAA", leg), views = HistoryViews(days, utc, from, until)).statsGraph

        assertSoftly {
            withClue("verified") { graph() shouldBe StatsGraph.Complete }
            withClue("provisional") { graph(leg = morningLeg.copy(provisional = true)) shouldBe StatsGraph.NotVerifiable }
            withClue("last point at the session's end") { graph(until = at(10, 30)) shouldBe StatsGraph.NotVerifiable }
            withClue("first point before the session") { graph(from = at(10, 15)) shouldBe StatsGraph.NotVerifiable }
            withClue("capped track") {
                graph(timeline = timelineOf(morning, omittedUntil = at(10, 0))) shouldBe StatsGraph.NotVerifiable
            }
            withClue("an hour not final") { graph(timeline = timelineOf(morning, final = false)) shouldBe StatsGraph.NotVerifiable }
        }
    }

    @Test
    fun `an ongoing leg is drawn to its newest point and lands in flight, unverified`() {
        val points = climbing(at(10, 0), at(10, 40))
        val leg = testLeg(at(10, 0), at(10, 30), pointCount = 31, ongoing = true)

        val view = statsView(timelineOf(points), readyLegs("AAAAAA", leg), cursor = at(10, 38))

        val flight = view.statsFlight.shouldNotBeNull()
        flight.flight.drawnEnd shouldBe at(10, 40)
        flight.rangeEnd shouldBe at(10, 45)
        flight.cursorInRange shouldBe true
        view.statsLanding shouldBe StatsEnd.InFlight
        view.statsGraph shouldBe StatsGraph.NotVerifiable
    }

    @Test
    fun `a take-off seen airborne is not seen, one before the kept history isn't kept`() {
        val timeline = timelineOf(morning)

        statsView(timeline, readyLegs("AAAAAA", morningLeg.copy(departure = morningLeg.departure.copy(evidence = LegEvidence.INFERRED))))
            .statsTakeOff shouldBe StatsEnd.NotSeen
        statsView(timeline, readyLegs("AAAAAA", morningLeg.copy(departure = morningLeg.departure.copy(evidence = LegEvidence.UNOBSERVED))))
            .statsTakeOff shouldBe StatsEnd.NotSeen
        // Wins over an observed departure
        statsView(timeline, readyLegs("AAAAAA", morningLeg.copy(censoredStart = true))).statsTakeOff shouldBe StatsEnd.NotKept
        statsView(timeline, readyLegs("AAAAAA", morningLeg.copy(arrival = morningLeg.arrival?.copy(evidence = LegEvidence.INFERRED))))
            .statsLanding shouldBe StatsEnd.NotSeen
    }

    @Test
    fun `a leg across midnight has the same range from both days, each asking for the other day's hours`() {
        val points = climbing(at(23, 30), day.end + 60 * 60_000L)
        val leg = legOf(points)
        val timeline = timelineOf(points)
        val load = loadOf(day.start, day.end + 24 * hour)

        val evening = statsView(timeline, readyLegs("AAAAAA", leg), cursor = at(23, 40), load = load)
        val night = statsView(timeline, readyLegs("AAAAAA", leg), cursor = day.end + 30 * 60_000L, shown = nextDay, load = load)

        val flight = evening.statsFlight.shouldNotBeNull()
        flight.rangeStart shouldBe at(23, 25)
        flight.rangeEnd shouldBe day.end + 65 * 60_000L
        night.statsFlight.shouldNotBeNull().flight shouldBe flight.flight
        evening.statsHours shouldBe setOf(day.end, day.end + hour)
        night.statsHours shouldBe setOf(day.end - hour)
        evening.statsGraph shouldBe StatsGraph.Complete
        night.statsGraph shouldBe StatsGraph.Complete
    }

    @Test
    fun `a missing middle hour leaves the ends seen and the graph loading, shaded not loaded`() {
        val points = climbing(at(10, 30), at(13, 30))
        val leg = legOf(points)
        val loaded = points.filter { ReplayLoad.hourOf(it.observedAt) != at(12, 0) }
        val load = loadOf().with(at(12, 0), ReplayLoad.HourState.LOADING)

        val view = statsView(timelineOf(loaded), readyLegs("AAAAAA", leg), cursor = at(11, 0), load = load)

        view.statsTakeOff shouldBe StatsEnd.Seen(at(10, 30))
        view.statsLanding shouldBe StatsEnd.Seen(at(13, 30))
        view.statsGraph shouldBe StatsGraph.Loading
        view.statsSpans.filter { it.kind == HistoryTimeline.SpanKind.NOT_LOADED }.map { it.start to it.end } shouldBe
            listOf(at(12, 0) to at(13, 0))
        view.showRetry shouldBe false
    }

    @Test
    fun `an extra hour that failed is not loaded and Retry is offered, one held by a problem is not`() {
        val points = climbing(at(23, 30), day.end + 30 * 60_000L)
        val leg = legOf(points)
        // Loaded up to midnight
        val timeline = timelineOf(points.filter { it.observedAt < day.end })
        fun requested(state: RequestedHours.State, held: Boolean = false) =
            RequestedHours("AAAAAA", revision = 1, states = mapOf(day.end to state), held = held)

        statsView(timeline, readyLegs("AAAAAA", leg), cursor = at(23, 40), requested = requested(RequestedHours.State.LOADING)).let {
            it.statsGraph shouldBe StatsGraph.Loading
            it.statsHours shouldBe setOf(day.end)
        }

        statsView(timeline, readyLegs("AAAAAA", leg), cursor = at(23, 40), requested = requested(RequestedHours.State.FAILED)).let {
            it.statsGraph shouldBe StatsGraph.NotLoaded(retryable = true)
            it.showRetry shouldBe true
            it.hoursRetryable shouldBe true
            it.statsListRetryable shouldBe false
        }

        statsView(timeline, readyLegs("AAAAAA", leg), cursor = at(23, 40), requested = requested(RequestedHours.State.LOADING, held = true)).let {
            it.statsGraph shouldBe StatsGraph.NotLoaded(retryable = false)
            it.showRetry shouldBe false
        }

        // Another aircraft's request says nothing of this one's hours
        statsView(
            timeline,
            readyLegs("AAAAAA", leg),
            cursor = at(23, 40),
            requested = RequestedHours("BBBBBB", revision = 1, states = mapOf(day.end to RequestedHours.State.FAILED), held = false),
        ).statsGraph shouldBe StatsGraph.Loading
    }

    @Test
    fun `hours of a leg further than a day from the shown one are not loaded and not asked for`() {
        val wide = (-3L..2L).map { date.plusDays(it) }
        val from = ReplayDay.of(wide.first(), utc).start
        val until = ReplayDay.of(wide.last(), utc).end
        val points = climbing(day.start - 26 * hour, day.start + 60 * 60_000L)
        val leg = legOf(points)
        val timeline = timelineOf(points.filter { it.observedAt >= day.start })

        val view = statsView(
            timeline,
            readyLegs("AAAAAA", leg),
            cursor = at(0, 30),
            load = ReplayLoad(from, until, hours = hoursOver(day.start, day.end).associateWith { ReplayLoad.HourState.LOADED }),
            views = HistoryViews(wide, utc, from, until),
        )

        view.statsGraph shouldBe StatsGraph.NotLoaded(retryable = false)
        view.showRetry shouldBe false
        view.statsHours shouldBe hoursOver(day.start - 24 * hour, day.start).toSet()
    }

    @Test
    fun `only the highlighted aircraft's own hours count as loaded for it`() {
        val points = climbing(at(23, 30), day.end + 30 * 60_000L)
        val other = timelineOf(climbing(at(10, 0), at(10, 30)))

        // The session's load has the next day only once every aircraft has it
        val view = statsView(timelineOf(points), readyLegs("AAAAAA", legOf(points)), cursor = at(23, 40), others = mapOf("BBBBBB" to other))

        view.statsSpans.none { it.kind == HistoryTimeline.SpanKind.NOT_LOADED } shouldBe true
        view.statsGraph shouldBe StatsGraph.Complete
    }

    @Test
    fun `of the legs on the shown day the one nearest the cursor is shown, the earlier of two as near`() {
        val first = climbing(at(8, 0), at(8, 30))
        val second = climbing(at(11, 0), at(11, 30))
        val timeline = timelineOf(first + second)
        val legs = readyLegs("AAAAAA", legOf(first), legOf(second))

        statsView(timeline, legs, cursor = at(8, 10)).statsFlight.shouldNotBeNull().leg.firstAt shouldBe at(8, 0)
        statsView(timeline, legs, cursor = at(10, 50)).statsFlight.shouldNotBeNull().let {
            it.leg.firstAt shouldBe at(11, 0)
            it.cursorInRange shouldBe false
        }
        // 09:45 is 75 min from either
        statsView(timeline, legs, cursor = at(9, 45)).statsFlight.shouldNotBeNull().leg.firstAt shouldBe at(8, 0)
    }

    @Test
    fun `a day without a leg has no flight, a leg landing before midnight is the day before's`() {
        val evening = climbing(at(23, 0), at(23, 58))
        val view = statsView(timelineOf(evening), readyLegs("AAAAAA", legOf(evening)), cursor = day.end + 60 * 60_000L, shown = nextDay)

        view.statsFlight.shouldBeNull()
        view.statsEmpty shouldBe StatsEmpty.NO_FLIGHT
        view.showRetry shouldBe false
        statsView(timelineOf(evening), readyLegs("AAAAAA")).statsEmpty shouldBe StatsEmpty.NO_FLIGHT
    }

    @Test
    fun `a newer revision of the list replaces the leg`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        val timeline = timelineOf(morning)

        statsView(timeline, readyLegs("AAAAAA", morningLeg.copy(pointCount = 40)), views = views).let {
            it.statsFlight.shouldNotBeNull().revision shouldBe "r1"
            it.statsGraph shouldBe StatsGraph.Mismatch
        }
        statsView(timeline, readyLegs("AAAAAA", morningLeg, revision = "r2"), views = views).let {
            it.statsFlight.shouldNotBeNull().revision shouldBe "r2"
            it.statsFlight.shouldNotBeNull().leg shouldBe morningLeg
            it.statsGraph shouldBe StatsGraph.Complete
        }
    }

    @Test
    fun `the hours asked for stay while the cursor moves along the leg`() {
        val points = climbing(at(22, 0), day.end + 30 * 60_000L)
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        val timeline = timelineOf(points.filter { it.observedAt < day.end })
        val legs = readyLegs("AAAAAA", legOf(points))

        val hours = listOf(at(20, 0), at(22, 10), at(23, 0), at(23, 59)).map { cursor ->
            statsView(timeline, legs, cursor = cursor, views = views).statsHours
        }

        hours.forEach { it shouldBe setOf(day.end) }
    }

    @Test
    fun `without the flight list Stats says why, and offers Retry where asking again may help`() {
        fun view(legs: StatsLegs) = statsView(timelineOf(morning), legs)

        assertSoftly {
            listOf(
                StatsLegs.Off to (StatsEmpty.LOADING to false),
                StatsLegs.Loading to (StatsEmpty.LOADING to false),
                StatsLegs.NotListed to (StatsEmpty.NOT_READY to true),
                StatsLegs.NotReady to (StatsEmpty.NOT_READY to true),
                StatsLegs.Failed(retryable = true) to (StatsEmpty.FAILED to true),
                StatsLegs.Failed(retryable = false) to (StatsEmpty.FAILED to false),
                StatsLegs.AllowanceExhausted to (StatsEmpty.ALLOWANCE to true),
                StatsLegs.NotEntitled to (StatsEmpty.NOT_ENTITLED to true),
            ).forEach { (legs, expected) ->
                withClue(legs) {
                    val view = view(legs)
                    view.statsFlight.shouldBeNull()
                    view.statsEmpty shouldBe expected.first
                    view.statsListRetryable shouldBe expected.second
                    view.showRetry shouldBe expected.second
                }
            }
        }
    }

    @Test
    fun `F5 a list not entitled offers Retry`() {
        val view = statsView(timelineOf(morning), StatsLegs.NotEntitled)

        view.statsEmpty shouldBe StatsEmpty.NOT_ENTITLED
        view.statsListRetryable shouldBe true
    }

    @Test
    fun `F4 a failed padding hour on the next day offers Retry`() {
        // Lands 23:58, its range padded to 00:03; the shown day and its member hour loaded
        val evening = climbing(at(23, 0), at(23, 58))
        val leg = legOf(evening)
        val requested = RequestedHours("AAAAAA", revision = 1, states = mapOf(day.end to RequestedHours.State.FAILED), held = false)

        val view = statsView(timelineOf(evening), readyLegs("AAAAAA", leg), cursor = at(23, 30), requested = requested)

        view.statsFlight.shouldNotBeNull().rangeEnd shouldBe day.end + 3 * 60_000L
        view.statsHours shouldBe setOf(day.end)
        withClue("statsGraph=${view.statsGraph}, coverage.failed=${view.coverage.failed}") { view.showRetry shouldBe true }
    }

    @Test
    fun `Stats pads a leg at the session's end only up to that end`() {
        val until = at(10, 20)
        val points = climbing(at(10, 0), at(10, 19))

        val view = statsView(timelineOf(points), readyLegs("AAAAAA", legOf(points)), views = HistoryViews(listOf(date), utc, day.start, until))

        val flight = view.statsFlight.shouldNotBeNull()
        (flight.leg.lastAt + HistoryFlights.PAD_MS > until) shouldBe true
        flight.rangeEnd shouldBe until
    }

    // Stats: the leg a graph seek was made on

    private fun retain(leg: FlightLeg, hex: String = "AAAAAA") = RetainedLeg(hex, leg.firstAt, leg.lastAt)

    @Test
    fun `after a landing at 23_58 the next day shows its own flight at midnight, the retained leg inside its padding`() {
        val evening = climbing(at(23, 0), at(23, 58))
        // Ground reports go on past midnight
        val parked = (day.end - 60_000L..day.end + 10 * 60_000L step 60_000L).map { TrailPoint(50.0, 8.0, null, it, onGround = true) }
        val eveningLeg = legOf(evening)
        val load = loadOf(day.start, day.end + 24 * hour)

        statsView(timelineOf(evening + parked), readyLegs("AAAAAA", eveningLeg), cursor = day.end, shown = nextDay, load = load).let {
            it.statsFlight.shouldBeNull()
            it.statsEmpty shouldBe StatsEmpty.NO_FLIGHT
        }
        // 00:01, within the 5 minutes after its landing
        statsView(
            timelineOf(evening + parked),
            readyLegs("AAAAAA", eveningLeg),
            cursor = day.end + 60_000L,
            shown = nextDay,
            load = load,
            retained = retain(eveningLeg),
        ).let {
            val flight = it.statsFlight.shouldNotBeNull()
            flight.leg shouldBe eveningLeg
            flight.cursorInRange shouldBe true
        }

        // With a flight later that day
        val morningAfter = climbing(day.end + 6 * hour, day.end + 7 * hour)
        val nextLeg = legOf(morningAfter)
        val timeline = timelineOf(evening + parked + morningAfter)
        val legs = readyLegs("AAAAAA", eveningLeg, nextLeg)

        statsView(timeline, legs, cursor = day.end, shown = nextDay, load = load).statsFlight.shouldNotBeNull().leg shouldBe nextLeg
        statsView(timeline, legs, cursor = day.end + 60_000L, shown = nextDay, load = load, retained = retain(eveningLeg))
            .statsFlight.shouldNotBeNull().leg shouldBe eveningLeg
        // 00:04, past its range
        statsView(timeline, legs, cursor = day.end + 4 * 60_000L, shown = nextDay, load = load, retained = retain(eveningLeg))
            .statsFlight.shouldNotBeNull().leg shouldBe nextLeg
    }

    // 10:00 to 10:30 and 10:36 to 11:00: their padded ranges share 10:31 to 10:35
    private val earlyHop = climbing(at(10, 0), at(10, 30))
    private val lateHop = climbing(at(10, 36), at(11, 0))
    private val earlyLeg = legOf(earlyHop)
    private val lateLeg = legOf(lateHop)

    @Test
    fun `of two legs under 10 minutes apart the retained one wins where their ranges overlap`() {
        val timeline = timelineOf(earlyHop + lateHop)
        val legs = readyLegs("AAAAAA", earlyLeg, lateLeg)

        // Nearer to the later one
        statsView(timeline, legs, cursor = at(10, 34)).statsFlight.shouldNotBeNull().leg shouldBe lateLeg
        statsView(timeline, legs, cursor = at(10, 34), retained = retain(earlyLeg)).statsFlight.shouldNotBeNull().leg shouldBe earlyLeg
        // Nearer to the earlier one
        statsView(timeline, legs, cursor = at(10, 32)).statsFlight.shouldNotBeNull().leg shouldBe earlyLeg
        statsView(timeline, legs, cursor = at(10, 32), retained = retain(lateLeg)).statsFlight.shouldNotBeNull().leg shouldBe lateLeg
        // Another aircraft's leg of the same times
        statsView(timeline, legs, cursor = at(10, 34), retained = retain(earlyLeg, hex = "BBBBBB"))
            .statsFlight.shouldNotBeNull().leg shouldBe lateLeg
    }

    @Test
    fun `a retained leg a newer list lacks has no effect, also once a later list has it again`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        val timeline = timelineOf(earlyHop + lateHop)
        val retained = retain(earlyLeg)
        fun shown(legs: StatsLegs, retained: RetainedLeg) =
            statsView(timeline, legs, cursor = at(10, 34), views = views, retained = retained).statsFlight.shouldNotBeNull().leg

        shown(readyLegs("AAAAAA", earlyLeg, lateLeg), retained) shouldBe earlyLeg
        // The earlier leg now ends a minute sooner
        shown(readyLegs("AAAAAA", earlyLeg.copy(lastAt = at(10, 29)), lateLeg, revision = "r2"), retained) shouldBe lateLeg
        shown(readyLegs("AAAAAA", earlyLeg, lateLeg, revision = "r3"), retained) shouldBe lateLeg
        // Another seek on it
        shown(readyLegs("AAAAAA", earlyLeg, lateLeg, revision = "r3"), retain(earlyLeg)) shouldBe earlyLeg
    }

    @Test
    fun `F9 the cursor at the range's exclusive end is outside it, also for a retained leg`() {
        assertSoftly {
            val flight = statsView(timelineOf(morning), readyLegs("AAAAAA", morningLeg), cursor = at(10, 35)).statsFlight.shouldNotBeNull()
            flight.rangeEnd shouldBe at(10, 35)
            withClue("cursorInRange at rangeEnd") { flight.cursorInRange shouldBe false }

            val timeline = timelineOf(earlyHop + lateHop)
            val legs = readyLegs("AAAAAA", earlyLeg, lateLeg)
            withClue("retained earlyLeg at its rangeEnd 10:35") {
                statsView(timeline, legs, cursor = at(10, 35), retained = retain(earlyLeg)).statsFlight.shouldNotBeNull().leg shouldBe lateLeg
            }
        }
    }

    @Test
    fun `a retained leg a newer list lacks entirely isn't revived by a later list that has it`() {
        val views = HistoryViews(days, utc, sessionFrom, sessionUntil)
        val timeline = timelineOf(earlyHop + lateHop)
        val retained = retain(earlyLeg)
        fun shown(legs: StatsLegs) =
            statsView(timeline, legs, cursor = at(10, 34), views = views, retained = retained).statsFlight.shouldNotBeNull().leg

        shown(readyLegs("AAAAAA", earlyLeg, lateLeg)) shouldBe earlyLeg
        shown(readyLegs("AAAAAA", lateLeg, revision = "r2")) shouldBe lateLeg
        shown(readyLegs("AAAAAA", earlyLeg, lateLeg, revision = "r3")) shouldBe lateLeg
    }
}

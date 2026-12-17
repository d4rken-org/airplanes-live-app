package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftSource.ObservedPoints
import eu.darken.apl.map.core.AircraftSource.Opening
import eu.darken.apl.map.core.AircraftSource.Opening.Target
import eu.darken.apl.map.core.AircraftSourceTest.Companion.DAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.HOUR_10
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Where [AircraftSource.opening] opens for each [Target], and which hours it and a day change load. */
class AircraftSourceOpeningTest : BaseTest() {

    private val utc = ZoneOffset.UTC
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

    private fun TestScope.source(
        hexes: List<String>,
        highlight: String?,
        window: ReplayWindow = WINDOW,
        zone: ZoneId = utc,
    ): AircraftSource {
        virtualTime = { testScheduler.currentTime }
        return AircraftSource(
            hexes = hexes,
            highlight = highlight,
            window = window,
            zone = zone,
            clip = HistoryTrackAssembly.Clip.AIRCRAFT,
            repo = server.repo,
            store = store,
            accessRepo = accessRepo,
            serverClock = clock,
        )
    }

    /** Published paused at [cursor], the source running as it does while the frames are collected. */
    private fun TestScope.session(source: AircraftSource, cursor: Long): Pair<MapFrames, MapFrames.Replay> {
        val frames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        val window = source.window
        val replay = frames.publish(source.zone, window.from, window.until, cursor, source.snapshot(source.highlight))
        backgroundScope.launch { source.run(frames, replay) }
        runCurrent()
        return frames to replay
    }

    /** Positions by lowercase id, answered instead of [FakeTracksServer.fly]'s, see [serveTracks]. */
    private val tracks = HashMap<String, List<TrailPoint>>()

    private fun trackHour(hour: Long, ids: Collection<String>) = HistoryTrackHour(
        hour = hour,
        from = hour,
        until = hour + HOUR,
        coverage = HistoryHourStatus.COVERAGE_FULL,
        isFinal = true,
        aircraft = ids.mapNotNull { id ->
            tracks[id]?.filter { it.observedAt >= hour && it.observedAt < hour + HOUR }?.takeIf { it.isNotEmpty() }?.let {
                HistoryTrackAircraft(aircraftId = id, runs = emptyList(), segments = listOf(HistoryTrackSegment(it)))
            }
        },
    )

    private fun serveTracks() {
        server.script = { request ->
            val start = request.cursor?.hour ?: request.from
            server.response((start until request.until step HOUR).map { trackHour(it, request.aircraftIds) })
        }
    }

    /** Every [stepMs] from [from] through [until]. */
    private fun points(from: Long, until: Long, stepMs: Long) = (from..until step stepMs).map { TrailPoint(50.0, 8.0, 35_000.0, it) }

    /** [hex] with every hour of [WINDOW] loaded, each as [answer] gives it, by default [FakeTracksServer.fly]'s. */
    private fun fullyLoaded(
        hex: String,
        answer: (Long) -> HistoryTrackHour = { server.hour(it, listOf(hex.lowercase())) },
    ): HistoryTimeline {
        val window = WINDOW
        val chunks = window.hours.map { hour ->
            val dto = answer(hour)
            dto.aircraft.singleOrNull()?.let { AircraftHourChunk.of(dto, it) } ?: AircraftHourChunk.empty(hex, dto)
        }
        val track = HistoryTrackAssembly.track(
            from = window.from,
            until = window.until,
            maxGapMs = ReplaySource.DEFAULT_MAX_GAP_MS,
            load = ReplayLoad.loaded(window.from, window.until),
            chunks = chunks,
            clip = HistoryTrackAssembly.Clip.AIRCRAFT,
            maxPoints = null,
        )
        return HistoryTimeline(track, utc)
    }

    private fun HistoryTracksRequest.hours(): List<Long> = (from until until step HOUR).toList()

    private fun List<HistoryTracksRequest>.ranges() = map { Triple(it.aircraftIds, it.from, it.until) }

    private fun instant(iso: String) = Instant.parse(iso).toEpochMilli()

    // Newest

    @Test
    fun `the newest day with positions of the highlighted aircraft opens, the empty newer days loaded for it alone`() = runTest {
        server.fly("AAAAAA", TODAY - 2 * DAY + 5 * HOUR)
        server.fly("BBBBBB", TODAY + 5 * HOUR)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening() shouldBe Opening.At(TODAY - 2 * DAY + 5 * HOUR)

        server.requests.ranges() shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY, HOUR_10 + HOUR),
            Triple(listOf("aaaaaa"), TODAY - DAY, TODAY),
            Triple(listOf("aaaaaa"), TODAY - 2 * DAY, TODAY - DAY),
        )
    }

    @Test
    fun `a stretch that began the day before opens at its start, that day loaded once more`() = runTest {
        tracks["aaaaaa"] = points(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE, MINUTE)
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening() shouldBe Opening.At(TODAY - 30 * MINUTE)

        server.requests.ranges() shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY, HOUR_10 + HOUR),
            Triple(listOf("aaaaaa"), TODAY - DAY, TODAY),
        )
    }

    @Test
    fun `a stretch running over two midnights opens at the day before's start and loads no further day`() = runTest {
        // A position every 4 minutes, within the gap, from 22:00 two days ago through 01:00 today
        tracks["aaaaaa"] = points(TODAY - DAY - 2 * HOUR, TODAY + HOUR, 4 * MINUTE)
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening() shouldBe Opening.At(TODAY - DAY)

        server.requests.ranges() shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY, HOUR_10 + HOUR),
            Triple(listOf("aaaaaa"), TODAY - DAY, TODAY),
        )
    }

    // At

    @Test
    fun `a time with a position opens there with only its day loaded`() = runTest {
        val seen = TODAY - 2 * DAY + 5 * HOUR
        server.fly("AAAAAA", seen)
        server.fly("AAAAAA", TODAY + 5 * HOUR)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening(Target.At(seen + MINUTE, otherwise = Target.Newest)) shouldBe Opening.At(seen + MINUTE)

        server.requests.ranges() shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - 2 * DAY, TODAY - DAY))
    }

    @Test
    fun `a time without a position opens at the newest positions`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening(Target.At(TODAY - 2 * DAY + 12 * HOUR, otherwise = Target.Newest)) shouldBe Opening.At(TODAY + 5 * HOUR)

        server.requests.ranges() shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY - 2 * DAY, TODAY - DAY),
            Triple(listOf("aaaaaa"), TODAY, HOUR_10 + HOUR),
        )
    }

    @Test
    fun `a sighting 30 s before midnight still counts 10 s after it, with the hour before loaded`() = runTest {
        tracks["aaaaaa"] = listOf(TrailPoint(50.0, 8.0, 35_000.0, TODAY - 30_000L))
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val at = TODAY + 10_000L

        source.opening(Target.At(at, otherwise = Target.Newest)) shouldBe Opening.At(at)

        server.requests.ranges() shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - HOUR, HOUR_10 + HOUR))
        // Fully loaded it has the same position
        val full = fullyLoaded("AAAAAA") { trackHour(it, listOf("aaaaaa")) }
        (full.positionAt(at) != null) shouldBe true
        source.snapshot("AAAAAA").highlighted!!.positionAt(at) shouldBe full.positionAt(at)
    }

    // Exact

    @Test
    fun `an exact time on the day before a flight opens there without a position, its day and the hours around it loaded`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")
        // 23:40 the day before, nothing of it then
        val at = TODAY - 20 * MINUTE

        source.opening(Target.Exact(at)) shouldBe Opening.At(at)

        server.requests.ranges() shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - DAY, TODAY + HOUR))
        source.snapshot("AAAAAA").highlighted!!.positionAt(at).shouldBeNull()
        val (_, replay) = session(source, at)
        replay.state.value.day shouldBe MapFrames.localDate(at, utc)
        replay.state.value.day shouldBe LocalDate.of(2026, 11, 14)
    }

    @Test
    fun `an exact time outside the window or without a highlight fails, loading nothing`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)

        source(listOf("AAAAAA"), highlight = "AAAAAA").opening(Target.Exact(WINDOW.from - MINUTE)) shouldBe Opening.Failed
        source(listOf("AAAAAA"), highlight = null).opening(Target.Exact(TODAY + 10 * MINUTE)) shouldBe Opening.Failed

        server.requests.shouldBeEmpty()
    }

    // Observed points

    /**
     * [tracks]' positions by hour, each hour's answer with a neighbour 5 minutes outside each of its edges that no hour
     * owns.
     */
    private fun serveTracksWithNeighbours() {
        server.script = { request ->
            val start = request.cursor?.hour ?: request.from
            server.response((start until request.until step HOUR).map { hour ->
                trackHour(hour, emptyList()).copy(
                    aircraft = request.aircraftIds.mapNotNull { id ->
                        val inside = tracks[id].orEmpty().filter { it.observedAt >= hour && it.observedAt < hour + HOUR }
                        if (inside.isEmpty()) return@mapNotNull null
                        val neighbours = listOf(hour - 5 * MINUTE, hour + HOUR + 5 * MINUTE).map { TrailPoint(49.0, 8.0, 35_000.0, it) }
                        val points = listOf(neighbours.first()) + inside + listOf(neighbours.last())
                        HistoryTrackAircraft(aircraftId = id, runs = emptyList(), segments = listOf(HistoryTrackSegment(points)))
                    },
                )
            })
        }
    }

    @Test
    fun `observed points across midnight load both days' hours and are the owned ones, once per time, inclusive`() = runTest {
        // Every 10 minutes from 23:20 the day before through 00:50, at 00:30 on the ground, 00:10 served twice
        tracks["aaaaaa"] = (TODAY - 40 * MINUTE..TODAY + 50 * MINUTE step 10 * MINUTE).flatMap { time ->
            val point = TrailPoint(50.0, 8.0, 35_000.0, time, onGround = time == TODAY + 30 * MINUTE)
            if (time == TODAY + 10 * MINUTE) listOf(point, point.copy(latitude = 50.1)) else listOf(point)
        }
        serveTracksWithNeighbours()
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        val observed = source.observedPoints(TODAY - 20 * MINUTE, TODAY + 30 * MINUTE)

        server.requests.ranges() shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - HOUR, TODAY + HOUR))
        val points = observed.shouldBeInstanceOf<ObservedPoints.Points>().points
        points.map { it.observedAt } shouldBe (TODAY - 20 * MINUTE..TODAY + 30 * MINUTE step 10 * MINUTE).toList()
        points.map { it.onGround } shouldBe listOf(false, false, false, false, false, true)
    }

    @Test
    fun `observed points of hours already resident or in the store send nothing`() = runTest {
        tracks["aaaaaa"] = points(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE, 10 * MINUTE)
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val first = source.observedPoints(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE)
        val sent = server.requests.size
        sent shouldBe 1

        source.observedPoints(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE) shouldBe first
        source(listOf("AAAAAA"), highlight = "AAAAAA").observedPoints(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE) shouldBe first

        server.requests.size shouldBe sent
        first.shouldBeInstanceOf<ObservedPoints.Points>().points.size shouldBe 7
    }

    @Test
    fun `observed points are unavailable when a page fails`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        server.script = { throw IOException("offline") }

        source(listOf("AAAAAA"), highlight = "AAAAAA").observedPoints(TODAY, TODAY + 20 * MINUTE) shouldBe ObservedPoints.Unavailable
    }

    @Test
    fun `observed points are unavailable when the pages end without an hour of the range`() = runTest {
        tracks["aaaaaa"] = points(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE, 10 * MINUTE)
        // Only the first hour asked for is ever answered
        server.script = { request -> server.response(listOf(trackHour(request.from, request.aircraftIds))) }
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.observedPoints(TODAY - 30 * MINUTE, TODAY + 30 * MINUTE) shouldBe ObservedPoints.Unavailable

        server.requests.ranges() shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - HOUR, TODAY + HOUR))
    }

    @Test
    fun `observed points without a highlight are unavailable, loading nothing`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)

        source(listOf("AAAAAA"), highlight = null).observedPoints(TODAY, TODAY + 20 * MINUTE) shouldBe ObservedPoints.Unavailable

        server.requests.shouldBeEmpty()
    }

    // Nearest

    @Test
    fun `a window with positions in an older hour opens at its first one, that hour and its neighbours loaded first, then its day`() = runTest {
        val from = TODAY - 3 * DAY + 5 * HOUR
        server.fly("AAAAAA", from + 10 * MINUTE)
        server.fly("AAAAAA", TODAY + 5 * HOUR)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening(Target.Nearest(from, from + HOUR)) shouldBe Opening.At(from + 10 * MINUTE)

        server.requests.ranges() shouldBe listOf(
            Triple(listOf("aaaaaa"), from - HOUR, from + 2 * HOUR),
            Triple(listOf("aaaaaa"), TODAY - 3 * DAY, from - HOUR),
            Triple(listOf("aaaaaa"), from + 2 * HOUR, TODAY - 2 * DAY),
        )
        fullyLoaded("AAAAAA").replayTimeFor(from, from + HOUR) shouldBe from + 10 * MINUTE
    }

    @Test
    fun `an empty window opens at the nearest position, the earlier one of two as near`() = runTest {
        val from = TODAY - 3 * DAY + 12 * HOUR
        val until = from + HOUR
        // Ends 3 h before the window
        server.fly("AAAAAA", from - 3 * HOUR - 2 * MINUTE)
        // Starts 3 h after the window's last ms
        server.fly("AAAAAA", until - 1 + 3 * HOUR)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        val opening = source.opening(Target.Nearest(from, until))

        opening shouldBe Opening.At(from - 3 * HOUR)
        opening shouldBe Opening.At(fullyLoaded("AAAAAA").replayTimeFor(from, until)!!)
    }

    @Test
    fun `an empty window opens at the nearer position after it`() = runTest {
        val from = TODAY - 3 * DAY + 12 * HOUR
        val until = from + HOUR
        server.fly("AAAAAA", from - 3 * HOUR - 2 * MINUTE)
        server.fly("AAAAAA", until - 1 + 2 * HOUR)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        val opening = source.opening(Target.Nearest(from, until))

        opening shouldBe Opening.At(until - 1 + 2 * HOUR)
        opening shouldBe Opening.At(fullyLoaded("AAAAAA").replayTimeFor(from, until)!!)
    }

    @Test
    fun `a sparse week is searched in a few growing ranges, not hour by hour`() = runTest {
        server.fly("AAAAAA", TODAY - 6 * DAY + 12 * HOUR)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val from = TODAY + 5 * HOUR

        val opening = source.opening(Target.Nearest(from, from + HOUR))

        opening shouldBe Opening.At(TODAY - 6 * DAY + 12 * HOUR + 2 * MINUTE)
        opening shouldBe Opening.At(fullyLoaded("AAAAAA").replayTimeFor(from, from + HOUR)!!)
        server.requests.all { it.aircraftIds == listOf("aaaaaa") } shouldBe true
        withClue("${server.requests.size} requests for ${WINDOW.hours.size} hours") {
            (server.requests.size <= 2 * 8 + 1) shouldBe true
        }
    }

    @Test
    fun `nothing of the highlighted aircraft near or far is empty once the window is searched`() = runTest {
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening(Target.Nearest(TODAY, TODAY + HOUR)) shouldBe Opening.Empty

        server.requests.flatMap { it.hours() }.toSet() shouldBe WINDOW.hours.toSet()
    }

    // Failures

    @Test
    fun `a page failing while the opening is worked out fails it, for every target`() = runTest {
        server.fly("AAAAAA", TODAY + 5 * HOUR)
        server.script = { throw IOException("offline") }

        source(listOf("AAAAAA"), highlight = "AAAAAA").opening() shouldBe Opening.Failed
        source(listOf("AAAAAA"), highlight = "AAAAAA")
            .opening(Target.At(TODAY + 5 * HOUR, otherwise = Target.Newest)) shouldBe Opening.Failed
        source(listOf("AAAAAA"), highlight = "AAAAAA").opening(Target.Nearest(TODAY, TODAY + HOUR)) shouldBe Opening.Failed
        source(listOf("AAAAAA"), highlight = "AAAAAA").opening(Target.Exact(TODAY + 5 * HOUR)) shouldBe Opening.Failed
    }

    // After the opening

    @Test
    fun `an older day of an aircraft with more than 20,000 newer positions keeps all of its positions`() = runTest {
        val old = TODAY - 2 * DAY + 5 * HOUR
        val oldPoints = points(old, old + 29 * MINUTE, MINUTE)
        // A position a second for 6 hours today: more than a single answer keeps
        val newer = points(TODAY + 2 * HOUR, TODAY + 8 * HOUR - 1_000, 1_000)
        tracks["aaaaaa"] = oldPoints + newer
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        val opening = source.opening(Target.At(old + 10 * MINUTE, otherwise = Target.Newest))
        opening shouldBe Opening.At(old + 10 * MINUTE)
        val (frames, replay) = session(source, old + 10 * MINUTE)

        frames.showDay(replay, replay.days.last())
        runCurrent()

        val timeline = replay.snapshot.value.tracks.getValue("AAAAAA")
        val oldDate = MapFrames.localDate(old, utc)
        timeline.track.omittedUntil.shouldBeNull()
        timeline.track.points.size shouldBe oldPoints.size + newer.size
        timeline.track.points.count { MapFrames.localDate(it.observedAt, utc) == oldDate } shouldBe oldPoints.size
        timeline.day(oldDate).spans.none { it.kind == HistoryTimeline.SpanKind.OMITTED } shouldBe true
        timeline.flights.flights.none { it.takeOff == FlightEnd.Capped || it.landing == FlightEnd.Capped } shouldBe true
    }

    @Test
    fun `with pins, a day change sends the highlighted aircraft's new day first, alone`() = runTest {
        listOf("AAAAAA", "BBBBBB").forEach {
            server.fly(it, TODAY + 5 * HOUR)
            server.fly(it, TODAY - DAY + 5 * HOUR)
        }
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")
        val cursor = (source.opening() as Opening.At).cursor
        val (frames, replay) = session(source, cursor)
        val sent = server.requests.size

        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()

        val after = server.requests.drop(sent)
        after.first().let { Triple(it.aircraftIds, it.from, it.until) } shouldBe Triple(listOf("aaaaaa"), TODAY - DAY, TODAY)
        after.drop(1).shouldNotBeEmpty()
        after.drop(1).all { it.aircraftIds == listOf("bbbbbb") } shouldBe true
    }

    @Test
    fun `paused at 23 30 on an older day nothing of the next day loads`() = runTest {
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        session(source, TODAY - DAY - 30 * MINUTE)

        server.requests.shouldNotBeEmpty()
        server.requests.all { it.until <= TODAY - DAY } shouldBe true
    }

    // Local days

    /** The UTC hours [date]'s local day in [zone] overlaps, within [window]. */
    private fun localHours(date: LocalDate, zone: ZoneId, window: ReplayWindow): Set<Long> {
        val day = ReplayDay.of(date, zone)
        return window.hours.filter { it + HOUR > day.start && it < day.end }.toSet()
    }

    /**
     * Opened at noon on [opened] and then on [changed]: the opening loads [opened]'s local hours, the day change the
     * rest of [changed]'s, both for the highlighted aircraft alone.
     */
    private suspend fun TestScope.loadsLocalDays(zone: ZoneId, window: ReplayWindow, opened: LocalDate, changed: LocalDate) {
        val noon = opened.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        server.fly("AAAAAA", noon - MINUTE)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA", window = window, zone = zone)

        source.opening(Target.At(noon, otherwise = Target.Newest)) shouldBe Opening.At(noon)

        withClue("the opening on $opened in $zone") {
            server.requests.single().aircraftIds shouldBe listOf("aaaaaa")
            server.requests.single().hours().toSet() shouldBe localHours(opened, zone, window)
        }
        val (frames, replay) = session(source, noon)
        val sent = server.requests.size

        frames.showDay(replay, changed)
        runCurrent()

        withClue("the day change to $changed in $zone") {
            val after = server.requests.drop(sent)
            after.first().aircraftIds shouldBe listOf("aaaaaa")
            after.filter { it.aircraftIds == listOf("aaaaaa") }.flatMap { it.hours() }.toSet() shouldBe
                localHours(changed, zone, window) - localHours(opened, zone, window)
        }
    }

    @Test
    fun `Berlin's spring clock change day loads its 23 hours`() = runTest {
        val berlin = ZoneId.of("Europe/Berlin")
        val changed = LocalDate.of(2026, 3, 29)
        localHours(changed, berlin, ReplayWindow(instant("2026-03-25T00:00:00Z"), instant("2026-04-01T00:00:00Z"))).let {
            it.size shouldBe 23
            it.minOrNull() shouldBe instant("2026-03-28T23:00:00Z")
        }

        loadsLocalDays(berlin, ReplayWindow(instant("2026-03-25T00:00:00Z"), instant("2026-04-01T00:00:00Z")), changed.plusDays(1), changed)
    }

    @Test
    fun `Berlin's autumn clock change day loads its 25 hours`() = runTest {
        val berlin = ZoneId.of("Europe/Berlin")
        val changed = LocalDate.of(2026, 10, 25)
        localHours(changed, berlin, ReplayWindow(instant("2026-10-20T00:00:00Z"), instant("2026-10-28T00:00:00Z"))).let {
            it.size shouldBe 25
            it.minOrNull() shouldBe instant("2026-10-24T22:00:00Z")
        }

        loadsLocalDays(berlin, ReplayWindow(instant("2026-10-20T00:00:00Z"), instant("2026-10-28T00:00:00Z")), changed.plusDays(1), changed)
    }

    @Test
    fun `a day half an hour off UTC loads the 25 hours it overlaps`() = runTest {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val changed = LocalDate.of(2026, 11, 9)
        val window = ReplayWindow(instant("2026-11-05T00:00:00Z"), instant("2026-11-13T00:00:00Z"))
        localHours(changed, kolkata, window).let {
            it.size shouldBe 25
            it.minOrNull() shouldBe instant("2026-11-08T18:00:00Z")
        }

        loadsLocalDays(kolkata, window, changed.plusDays(1), changed)
    }

    @Test
    fun `Lord Howe's half hour clock change day loads the hours it overlaps`() = runTest {
        val lordHowe = ZoneId.of("Australia/Lord_Howe")
        val changed = LocalDate.of(2026, 10, 4)
        ReplayDay.of(changed, lordHowe).let { it.end - it.start } shouldBe 23 * HOUR + 30 * MINUTE

        loadsLocalDays(
            lordHowe,
            ReplayWindow(instant("2026-09-30T00:00:00Z"), instant("2026-10-08T00:00:00Z")),
            changed.plusDays(1),
            changed,
        )
    }

    @Test
    fun `in Kolkata half an hour after midnight the kept week has a ninth date of half an hour`() = runTest {
        val kolkata = ZoneId.of("Asia/Kolkata")
        // 00:10 local on 2026-11-11
        val now = instant("2026-11-10T18:40:00Z")
        val window = ReplayWindow(MapAircraftProvider.historyRetentionStart(now), now)
        val noon = LocalDate.of(2026, 11, 8).atTime(12, 0).atZone(kolkata).toInstant().toEpochMilli()
        server.fly("AAAAAA", noon - MINUTE)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA", window = window, zone = kolkata)

        source.days.size shouldBe 9
        source.days.first() shouldBe LocalDate.of(2026, 11, 3)
        ReplayDay.of(source.days.first(), kolkata).shown(window.from, window.until)!!.let { it.end - it.start } shouldBe 30 * MINUTE

        source.opening(Target.At(noon, otherwise = Target.Newest)) shouldBe Opening.At(noon)
        val (frames, replay) = session(source, noon)
        val sent = server.requests.size
        frames.showDay(replay, source.days.first())
        runCurrent()

        server.requests.drop(sent).flatMap { it.hours() } shouldBe listOf(instant("2026-11-03T18:00:00Z"))
    }
}

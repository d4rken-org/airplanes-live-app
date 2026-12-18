package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftSource.Opening
import eu.darken.apl.map.core.AircraftSource.Opening.Target
import eu.darken.apl.map.core.AircraftSourceTest.Companion.DAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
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
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Regressions of history loading on demand in [AircraftSource]. */
class AircraftSourceRegressionTest : BaseTest() {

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
        budget: Int = AircraftSource.MAX_RESIDENT_POINTS,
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
            maxResidentPoints = budget,
        )
    }

    /** Published paused at [cursor], the source running as it does while the frames are collected. */
    private fun TestScope.session(source: AircraftSource, cursor: Long): Pair<MapFrames, MapFrames.Replay> {
        val frames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        val window = source.window
        val replay = frames.publish(
            source.zone, window.from, window.until, cursor, source.snapshot(source.highlight), source = StaticReplaySource(),
        )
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

    private fun points(from: Long, until: Long, stepMs: Long) = (from..until step stepMs).map { TrailPoint(50.0, 8.0, 35_000.0, it) }

    private fun HistoryTracksRequest.hours(): List<Long> = (from until until step HOUR).toList()

    private fun instant(iso: String) = Instant.parse(iso).toEpochMilli()

    /** The UTC hours [date]'s local day in [zone] overlaps, within [window]. */
    private fun localHours(date: LocalDate, zone: ZoneId, window: ReplayWindow): Set<Long> {
        val day = ReplayDay.of(date, zone)
        return window.hours.filter { it + HOUR > day.start && it < day.end }.toSet()
    }

    /** Every hour requested for [id] alone or with others. */
    private fun requestedFor(id: String): Set<Long> =
        server.requests.filter { id in it.aircraftIds }.flatMap { it.hours() }.toSet()

    @Test
    fun `a nearest opening returns only once the found time's whole local day has been requested`() = runTest {
        val day = TODAY - 3 * DAY
        listOf(6, 12, 20).forEach { server.fly("AAAAAA", day + it * HOUR + 10 * MINUTE) }
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")

        source.opening(Target.Nearest(day + 12 * HOUR, day + 13 * HOUR)) shouldBe Opening.At(day + 12 * HOUR + 10 * MINUTE)

        val missing = localHours(MapFrames.localDate(day, utc), utc, WINDOW) - requestedFor("aaaaaa")
        withClue("hours of the found time's local day not requested when the opening returned") {
            missing shouldBe emptySet()
        }
    }

    @Test
    fun `in Kolkata a newest stretch begun 23 45 the day before returns only once that day has been requested`() = runTest {
        val kolkata = ZoneId.of("Asia/Kolkata")
        // Ends at 11:30 local on 2026-11-11
        val window = ReplayWindow(instant("2026-11-05T00:00:00Z"), instant("2026-11-11T06:00:00Z"))
        // 23:45 local on 2026-11-10 through 00:20 local on 2026-11-11, a position a minute
        val start = instant("2026-11-10T18:15:00Z")
        tracks["aaaaaa"] = points(start, instant("2026-11-10T18:50:00Z"), MINUTE)
        serveTracks()
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA", window = window, zone = kolkata)
        source.days.last() shouldBe LocalDate.of(2026, 11, 11)

        source.opening() shouldBe Opening.At(start)

        val missing = localHours(LocalDate.of(2026, 11, 10), kolkata, window) - requestedFor("aaaaaa")
        withClue("UTC hours of 2026-11-10 local, the opened time's day, not requested when the opening returned") {
            missing shouldBe emptySet()
        }
    }

    @Test
    fun `after highlighting a pin a day change sends that pin's day first, alone`() = runTest {
        listOf("AAAAAA", "BBBBBB", "CCCCCC").forEach { hex -> (0..3).forEach { server.fly(hex, TODAY - it * DAY + 5 * HOUR) } }
        val source = source(listOf("AAAAAA", "BBBBBB", "CCCCCC"), highlight = "AAAAAA")
        val cursor = (source.opening() as Opening.At).cursor
        val (frames, replay) = session(source, cursor)
        frames.highlight(replay, "BBBBBB")
        runCurrent()
        replay.snapshot.value.highlight shouldBe "BBBBBB"
        val sent = server.requests.size

        // Two days back, not loaded for anyone yet
        frames.showDay(replay, replay.days[replay.days.size - 3])
        runCurrent()

        val first = server.requests.drop(sent).first()
        Triple(first.aircraftIds, first.from, first.until) shouldBe Triple(listOf("bbbbbb"), TODAY - 2 * DAY, TODAY - DAY)
    }

    @Test
    fun `a later highlighted pin's earlier requested hour within 24 h of the shown day survives the next request`() = runTest {
        val h1 = TODAY - 4 * HOUR
        val h2 = TODAY - 2 * HOUR
        server.fly("AAAAAA", TODAY + 3 * HOUR + 10 * MINUTE)
        server.fly("BBBBBB", h1 + 10 * MINUTE)
        server.fly("BBBBBB", h2 + 10 * MINUTE)
        // B's newest hour with positions, kept anyway
        server.fly("BBBBBB", TODAY + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA", budget = 1)
        val (frames, replay) = session(source, cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        frames.highlight(replay, "BBBBBB")
        runCurrent()
        val owner = Any()

        source.requestExtraHours(owner, "BBBBBB", setOf(h1))
        runCurrent()
        advanceTimeBy(10 * MINUTE)
        runCurrent()
        withClue("precondition: B's first requested hour loaded") { source.resident()["BBBBBB"]?.get(h1) shouldBe 3 }

        source.requestExtraHours(owner, "BBBBBB", setOf(h2))
        runCurrent()
        advanceTimeBy(10 * MINUTE)
        runCurrent()
        withClue("precondition: B's second requested hour loaded") { source.resident()["BBBBBB"]?.get(h2) shouldBe 3 }

        withClue("B, highlighted in the replay, lost its hour 4 h before the shown day to eviction") {
            source.resident()["BBBBBB"]?.get(h1) shouldBe 3
        }
    }
}

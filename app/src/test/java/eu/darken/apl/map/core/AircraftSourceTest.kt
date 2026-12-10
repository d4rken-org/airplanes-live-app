package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.TrailPoint
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset

class AircraftSourceTest : BaseTest() {

    private val zone = ZoneOffset.UTC
    private val server = FakeTracksServer()

    private var virtualTime: () -> Long = { 0L }
    private val clock = mockk<ServerClock>().also {
        every { it.elapsed() } answers { virtualTime() }
        every { it.now() } answers { Instant.ofEpochMilli(NOW + virtualTime()) }
    }
    private val store = HistoryStore(clock)
    private val access = MutableStateFlow<AccessState?>(offering(true))
    private val accessRepo = mockk<AccessRepo>().also { every { it.state } returns access }

    private fun offering(offered: Boolean) = mockk<AccessState>().also {
        every { it.offersHistoryTracks } returns offered
        every { it.offersHistoryAreaTracks } returns offered
        every { it.resetsAt } returns Instant.ofEpochMilli(1_794_787_200_000L)
        every { it.tier } returns AccessState.Tier.FREE
        every { it.allowanceScope } returns "principal"
    }

    private fun TestScope.source(hexes: List<String>, highlight: String? = null): AircraftSource {
        virtualTime = { testScheduler.currentTime }
        return AircraftSource(
            hexes = hexes,
            highlight = highlight,
            window = WINDOW,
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
        val replay = frames.publish(zone, WINDOW.from, WINDOW.until, cursor, source.snapshot(source.highlight))
        backgroundScope.launch { source.run(frames, replay) }
        runCurrent()
        return frames to replay
    }

    private fun stored(hex: String, hour: Long, flightAt: Long? = null) = AircraftHourChunk(
        hex = hex,
        hour = hour,
        from = hour,
        until = hour + HOUR,
        coverage = HistoryHourStatus.COVERAGE_FULL,
        isFinal = true,
        segments = listOfNotNull(
            flightAt?.let { start -> (0..2).map { HistoryPoint(TrailPoint(50.0, 8.0, 35_000.0, start + it * MINUTE), Provenance.OBSERVED) } }
        ),
    )

    private fun MapFrames.Replay.load(hour: Long) = snapshot.value.load.state(hour)

    @Test
    fun `101 aircraft go out in two batches, none dropped`() = runTest {
        val hexes = (0 until 101).map { "%06X".format(0x400000 + it) }
        server.fly(hexes.last(), TODAY + 8 * HOUR + 10 * MINUTE)
        val source = source(hexes)

        source.opening() shouldBe AircraftSource.Opening.At(TODAY + 8 * HOUR + 10 * MINUTE)

        server.requests.map { it.aircraftIds.size } shouldBe listOf(100, 1)
        server.requests.flatMap { it.aircraftIds }.toSet() shouldBe hexes.map { it.lowercase() }.toSet()
        server.requests.forEach {
            it.from shouldBe TODAY
            it.until shouldBe HOUR_10 + HOUR
        }
    }

    @Test
    fun `the highlighted aircraft's window loads first and opens at its newest positions`() = runTest {
        server.fly("AAAAAA", TODAY - 10 * HOUR)
        server.fly("AAAAAA", TODAY + 8 * HOUR + 10 * MINUTE)
        // Newer, but not highlighted
        server.fly("BBBBBB", TODAY + 9 * HOUR + 10 * MINUTE)
        val source = source(listOf("BBBBBB", "AAAAAA"), highlight = "aaaaaa")

        source.opening() shouldBe AircraftSource.Opening.At(TODAY + 8 * HOUR + 10 * MINUTE)

        server.requests.map { it.aircraftIds } shouldBe listOf(listOf("aaaaaa"), listOf("aaaaaa"))
        source.snapshot("AAAAAA").tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a rolling window of 169 hours needs two ranges, and the search reuses them`() = runTest {
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        WINDOW.hours.size shouldBe 169

        source.opening() shouldBe AircraftSource.Opening.Empty

        server.requests.map { it.from to it.until } shouldBe listOf(
            WINDOW_HOUR_0 to WINDOW_HOUR_0 + 168 * HOUR,
            HOUR_10 to HOUR_10 + HOUR,
        )
    }

    @Test
    fun `without positions of the highlighted aircraft, the newest day with any opens`() = runTest {
        server.fly("BBBBBB", TODAY - 9 * HOUR)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening() shouldBe AircraftSource.Opening.At(TODAY - 9 * HOUR)

        server.requests.drop(2).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("bbbbbb"), TODAY, HOUR_10 + HOUR),
            Triple(listOf("bbbbbb"), TODAY - DAY, TODAY),
        )
    }

    @Test
    fun `nothing anywhere in the window is empty, after searching every day`() = runTest {
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening() shouldBe AircraftSource.Opening.Empty

        source.days.size shouldBe 8
        server.requests.drop(2).map { it.from } shouldBe (0 until 7).map { TODAY - it * DAY } + WINDOW_HOUR_0
    }

    @Test
    fun `only the aircraft hours the store lacks are requested`() = runTest {
        val h9 = TODAY + 9 * HOUR
        store.putAircraftHour(stored("AAAAAA", h9, flightAt = h9 + 10 * MINUTE)) shouldBe true
        store.putAircraftHour(stored("BBBBBB", h9)) shouldBe true
        store.putAircraftHour(stored("AAAAAA", HOUR_10)) shouldBe true
        val source = source(listOf("AAAAAA", "BBBBBB"))

        source.opening() shouldBe AircraftSource.Opening.At(h9 + 10 * MINUTE)

        server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa", "bbbbbb"), TODAY, h9),
            Triple(listOf("bbbbbb"), HOUR_10, HOUR_10 + HOUR),
        )
    }

    @Test
    fun `without access to history tracks the store is not read and loading stops`() = runTest {
        val noon = TODAY - 12 * HOUR
        store.putAircraftHour(stored("AAAAAA", noon, flightAt = noon + 10 * MINUTE))
        val source = source(listOf("AAAAAA"))
        val (frames, replay) = session(source, cursor = TODAY + 5 * HOUR + 10 * MINUTE)
        val sent = server.requests.size
        (sent > 0) shouldBe true

        access.value = offering(false)
        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()

        server.requests.size shouldBe sent
        source.problem.value shouldBe ReplaySource.Problem.TIER_RESTRICTED
        replay.snapshot.value.tracks.keys.shouldBeEmpty()
        replay.load(noon) shouldNotBe HourState.LOADED
    }

    @Test
    fun `a short page with next is followed with the same aircraft and range`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.script = { request ->
            if (request.from == h5 && request.cursor == null) {
                server.response(listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")), next = HistoryTracksCursor(h5, "aaaaaa"))
            } else {
                null
            }
        }

        val (_, replay) = session(source(listOf("AAAAAA", "BBBBBB")), cursor = h5 + 10 * MINUTE)

        val (first, second) = server.requests
        second.cursor shouldBe HistoryTracksCursor(h5, "aaaaaa")
        // Each logical page is an operation of its own
        second.operationId shouldNotBe first.operationId
        second.copy(operationId = first.operationId, cursor = null) shouldBe first
        replay.load(h5) shouldBe HourState.LOADED
        replay.load(h5 + HOUR) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
    }

    @Test
    fun `an empty page with next is followed`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.script = { request ->
            if (request.from == h5 && request.cursor == null) {
                server.response(listOf(server.hour(h5, emptyList())), next = HistoryTracksCursor(h5, null))
            } else {
                null
            }
        }

        val (_, replay) = session(source(listOf("AAAAAA")), cursor = h5 + 10 * MINUTE)

        server.requests[1].cursor shouldBe HistoryTracksCursor(h5, null)
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a page adding an aircraft not known before draws it, the hour loads once all are covered`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.gated = true
        server.script = { request ->
            if (request.from == h5 && request.cursor == null) {
                server.response(listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")), next = HistoryTracksCursor(h5, "aaaaaa"))
            } else {
                null
            }
        }
        val (_, replay) = session(source(listOf("AAAAAA", "BBBBBB")), cursor = h5 + 10 * MINUTE)
        replay.load(h5) shouldBe HourState.LOADING

        server.permit()
        runCurrent()
        server.requests.size shouldBe 2
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        replay.load(h5) shouldBe HourState.LOADING

        server.permit()
        runCurrent()
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        replay.load(h5) shouldBe HourState.LOADED
    }

    @Test
    fun `a failed page fails its hours, playback waits there, and a retry loads them`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        var failing = true
        server.script = { request ->
            if (request.from == h5 && failing) throw IOException("offline") else null
        }
        val source = source(listOf("AAAAAA"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val failed = server.requests.first()

        replay.load(h5) shouldBe HourState.FAILED
        replay.load(h5 + HOUR) shouldBe HourState.FAILED
        // The rest of the day loads on
        replay.load(h5 + 2 * HOUR) shouldBe HourState.LOADED
        source.problem.value shouldBe ReplaySource.Problem.NONE
        val day = ReplayDay.of(replay.state.value.day, zone)
        val step = replay.snapshot.value.clock.advance(day, h5 + 10 * MINUTE, MINUTE)
        step.buffering shouldBe true
        step.blockingHour shouldBe h5

        failing = false
        source.retry()
        runCurrent()

        // Asked again as the same operation
        server.requests.last() shouldBe failed
        server.requests.last().operationId shouldBe failed.operationId
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a failed continuation keeps the hour's drawn aircraft, holds playback there and only its success loads it`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        var failing = true
        server.script = { request ->
            when {
                request.from == h5 && request.cursor == null ->
                    server.response(listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")), next = continuation)

                request.cursor == continuation && failing -> throw IOException("offline")
                else -> null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val failed = server.requests.single { it.cursor == continuation }

        // The first page's aircraft stays drawn, the hour is neither loaded nor kept
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        replay.snapshot.value.planesAt(h5 + 10 * MINUTE).map { it.hex } shouldBe listOf("AAAAAA")
        replay.load(h5) shouldBe HourState.FAILED
        store.aircraftHour("AAAAAA", h5).shouldBeNull()
        val day = ReplayDay.of(replay.state.value.day, zone)
        val step = replay.snapshot.value.clock.advance(day, h5 + 10 * MINUTE, MINUTE)
        step.buffering shouldBe true
        step.blockingHour shouldBe h5

        // Still failing, asked again under the same operation, still held
        source.retry()
        runCurrent()
        server.requests.last() shouldBe failed
        replay.load(h5) shouldBe HourState.FAILED

        failing = false
        source.retry()
        runCurrent()

        server.requests.last() shouldBe failed
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        replay.snapshot.value.clock.advance(day, h5 + 10 * MINUTE, MINUTE).buffering shouldBe false
    }

    @Test
    fun `a provisional hour reloaded without an aircraft drops it, also from later openings`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.provisional += h5
        server.script = { request ->
            // The reload of the provisional hour: BBBBBB is gone, the hour final now
            if (request.from == h5 && request.until == h5 + HOUR && request.cursor == null) {
                server.response(listOf(server.hour(h5, listOf("aaaaaa"), final = true)))
            } else {
                null
            }
        }
        val (_, replay) = session(source(listOf("AAAAAA", "BBBBBB")), cursor = h5 + 20 * MINUTE)
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        replay.snapshot.value.planesAt(h5 + 20 * MINUTE).map { it.hex } shouldBe listOf("BBBBBB")

        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()

        server.requests.last().let {
            it.from shouldBe h5
            it.until shouldBe h5 + HOUR
        }
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        replay.snapshot.value.planesAt(h5 + 20 * MINUTE).shouldBeEmpty()
        store.aircraftHour("BBBBBB", h5)!!.isEmpty shouldBe true

        // Opened again, the final hour comes from the store, still without BBBBBB
        val (_, again) = session(source(listOf("AAAAAA", "BBBBBB")), cursor = h5 + 20 * MINUTE)
        again.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        again.snapshot.value.planesAt(h5 + 20 * MINUTE).shouldBeEmpty()
    }

    @Test
    fun `a day change during prefetch drops the queued prefetch and the page that was out`() = runTest {
        val h2 = TODAY + 2 * HOUR
        val h4 = TODAY + 4 * HOUR
        server.gated = true
        server.script = { request ->
            if (request.from == h4 && request.cursor == null) {
                server.response(listOf(server.hour(h4, request.aircraftIds)), next = HistoryTracksCursor(h4 + HOUR, null))
            } else {
                null
            }
        }
        val (frames, replay) = session(source(listOf("AAAAAA")), cursor = h2 + 10 * MINUTE)
        server.permit()
        runCurrent()
        server.requests.map { it.from to it.until } shouldBe listOf(h2 to h4, h4 to HOUR_10 + HOUR)

        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()
        server.open()
        runCurrent()

        val later = server.requests.drop(2)
        later.shouldNotBeEmpty()
        later.first().from shouldBe TODAY - DAY
        later.forEach {
            (it.until <= TODAY) shouldBe true
            it.cursor.shouldBeNull()
        }
        // The page for h4 was out when the day changed: dropped, its answer is never folded
        replay.load(h4) shouldNotBe HourState.LOADED
        replay.load(h4 + HOUR) shouldNotBe HourState.LOADED
        replay.load(TODAY) shouldNotBe HourState.LOADED
    }

    @Test
    fun `a day change while a page waits to go out loads the new day without waiting for that page`() = runTest {
        val h2 = TODAY + 2 * HOUR
        // Every answer waits, as a page does in admission or before a resend
        server.gated = true
        val (frames, replay) = session(source(listOf("AAAAAA")), cursor = h2 + 10 * MINUTE)
        server.requests.size shouldBe 1
        server.requests.single().from shouldBe h2

        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()

        // The obsolete page is still unanswered; the new day's cursor hour must not wait behind it
        server.requests.drop(1).any { it.until <= TODAY } shouldBe true
    }

    @Test
    fun `the pins fallback opens on the day it found positions on`() = runTest {
        val india = ZoneOffset.ofHoursMinutes(5, 30)
        // Local midnight of 2026-11-15 in +05:30
        val midnight = TODAY - 5 * HOUR - 30 * MINUTE
        // The pin's latest stretch runs 23:59 to 00:01 local
        server.fly("BBBBBB", midnight - MINUTE)
        virtualTime = { testScheduler.currentTime }
        val source = AircraftSource(
            hexes = listOf("BBBBBB"),
            highlight = "AAAAAA",
            window = WINDOW,
            zone = india,
            clip = HistoryTrackAssembly.Clip.AIRCRAFT,
            repo = server.repo,
            store = store,
            accessRepo = accessRepo,
            serverClock = clock,
        )
        source.days.last() shouldBe java.time.LocalDate.of(2026, 11, 15)

        val opening = source.opening()

        val cursor = (opening as AircraftSource.Opening.At).cursor
        MapFrames.localDate(cursor, india) shouldBe java.time.LocalDate.of(2026, 11, 15)
    }

    @Test
    fun `a provisional hour is loaded again and replaced, a late page of the old one changes nothing`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val continuation = HistoryTracksCursor(h6, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        var failContinuation = true
        server.script = { request ->
            when {
                request.from == h5 && request.until == h5 + 2 * HOUR && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, final = false), server.hour(h6, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                )

                request.cursor == continuation -> {
                    if (failContinuation) throw IOException("offline")
                    // The provisional hour as it was, listed again
                    server.response(
                        listOf(server.hour(h5, request.aircraftIds, final = false), server.hour(h6, request.aircraftIds, after = "aaaaaa")),
                    )
                }

                request.from == h5 && request.until == h6 ->
                    server.response(listOf(server.hour(h5, request.aircraftIds, latitude = 51.0)))

                else -> null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        fun latitude() = replay.snapshot.value.planesAt(h5 + 10 * MINUTE).single().latitude
        latitude() shouldBe 50.0
        store.aircraftHour("AAAAAA", h5).shouldBeNull()
        val before = server.requests.size

        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()

        server.requests.size shouldBe before + 1
        server.requests.last().let {
            it.from shouldBe h5
            it.until shouldBe h6
            it.cursor.shouldBeNull()
            it.aircraftIds shouldBe listOf("aaaaaa", "bbbbbb")
        }
        latitude() shouldBe 51.0
        store.aircraftHour("AAAAAA", h5)!!.isFinal shouldBe true

        failContinuation = false
        source.retry()
        runCurrent()

        server.requests.last().cursor shouldBe continuation
        latitude() shouldBe 51.0
        replay.load(h6) shouldBe HourState.LOADED
    }

    @Test
    fun `final hours are stored, also empty ones, provisional ones are not`() = runTest {
        server.fly("AAAAAA", TODAY + 8 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", TODAY + 9 * HOUR + 10 * MINUTE)
        server.provisional += TODAY + 9 * HOUR
        val source = source(listOf("AAAAAA"))

        source.opening() shouldBe AircraftSource.Opening.At(TODAY + 9 * HOUR + 10 * MINUTE)

        store.aircraftHour("AAAAAA", TODAY + 8 * HOUR)!!.isEmpty shouldBe false
        store.aircraftHour("AAAAAA", TODAY + 7 * HOUR)!!.isEmpty shouldBe true
        store.aircraftHour("AAAAAA", TODAY + 9 * HOUR).shouldBeNull()
    }

    @Test
    fun `a page answered just as the day changes is not folded into the day left`() = runTest {
        val h2 = TODAY + 2 * HOUR
        val h4 = TODAY + 4 * HOUR
        server.gated = true
        val (frames, replay) = session(source(listOf("AAAAAA")), cursor = h2 + 10 * MINUTE)
        server.permit()
        runCurrent()
        server.requests.map { it.from to it.until } shouldBe listOf(h2 to h4, h4 to HOUR_10 + HOUR)
        replay.load(h4) shouldNotBe HourState.LOADED

        // The page for the rest of today is answered in the same moment the day changes
        server.permit()
        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()

        replay.state.value.day shouldBe replay.days[replay.days.size - 2]
        replay.load(h4) shouldNotBe HourState.LOADED
    }

    @Test
    fun `a held hour laid out with another gap is loaded again once an answer changes the session's gap`() = runTest {
        val h8 = TODAY + 8 * HOUR
        val h9 = TODAY + 9 * HOUR
        // Held with another gap than the server answers with now; taken, it sets the session's gap
        store.putAircraftHour(stored("AAAAAA", h8, flightAt = h8 + 10 * MINUTE).copy(maxGapMs = 900_000L)) shouldBe true
        // Held with the server's gap, rejected for not matching the session's
        store.putAircraftHour(stored("AAAAAA", h9, flightAt = h9 + 10 * MINUTE)) shouldBe true

        session(source(listOf("AAAAAA")), cursor = h8 + 10 * MINUTE)

        server.requests.any { it.from <= h9 && h9 < it.until } shouldBe true
        // The answer for h9 switched the session to 300 s; h8 came with 900 s and has to be loaded again
        server.requests.any { it.from <= h8 && h8 < it.until && "aaaaaa" in it.aircraftIds } shouldBe true
    }

    @Test
    fun `answers that move no hour on are not counted as progress`() = runTest {
        // Each page stops before the hour's first aircraft and sends its incoming position back
        server.gated = true
        server.script = { request ->
            val hour = request.cursor?.hour ?: request.from
            server.response(listOf(server.hour(hour, emptyList())), next = HistoryTracksCursor(hour, null))
        }
        val source = source(listOf("AAAAAA"))
        backgroundScope.launch { source.opening() }
        runCurrent()
        server.permit()
        runCurrent()
        val counted = source.pages.value

        repeat(3) {
            server.permit()
            runCurrent()
        }

        server.requests.size shouldBe 5
        source.pages.value shouldBe counted
    }

    @Test
    fun `a chain whose first page came with another gap than the session's now loads its hour again from the first page`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        var firstPages = 0
        var failing = true
        server.script = { request ->
            when {
                request.from == h5 && request.cursor == null -> {
                    // Laid out with a 300 s gap the first time, the server's 900 s since
                    val first = ++firstPages == 1
                    server.response(
                        listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa", latitude = if (first) 50.0 else 51.0)),
                        next = continuation,
                    ).copy(maxGapMs = if (first) 300_000L else 900_000L)
                }

                request.cursor == continuation -> {
                    if (failing) throw IOException("offline")
                    server.response(
                        listOf(server.hour(h5, request.aircraftIds, after = "aaaaaa"), server.hour(h5 + HOUR, request.aircraftIds)),
                    ).copy(maxGapMs = 900_000L)
                }

                // The rest of the day changes the session's gap while the chain over h5 waits
                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        replay.load(h5) shouldBe HourState.FAILED

        failing = false
        source.retry()
        runCurrent()

        replay.load(h5) shouldBe HourState.LOADED
        // Drawn from an answer laid out with the session's gap, not from the first page's old one
        replay.snapshot.value.planesAt(h5 + 10 * MINUTE).single().latitude shouldBe 51.0
    }

    @Test
    fun `a retry after one of two batches failed to reload a provisional hour keeps reporting that failure`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h7 = h5 + 2 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.provisional += h5
        var reloads = 0
        server.script = { request ->
            if (request.from == h5 && request.until == h5 + HOUR && request.cursor == null) {
                // The provisional hour loaded again, one batch at a time: the first batch fails, the other one loads it
                if (++reloads == 1) throw IOException("offline")
                server.response(listOf(server.hour(h5, request.aircraftIds, final = true)))
            } else {
                null
            }
        }
        // The selection's window and the pin go out in separate batches
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")
        val (frames, replay) = session(source, cursor = h5 + 10 * MINUTE)
        fun failed(): Boolean {
            val snapshot = replay.snapshot.value
            return ReplayCoverage.of(snapshot.tracks.values, snapshot.load, ReplayDay.of(replay.state.value.day, zone)).failed
        }
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")

        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        reloads shouldBe 2
        failed() shouldBe true

        // On to another hour of the same day, then asked again
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        source.retry()
        runCurrent()

        // Nothing loaded the failed batch's share of h5 again, its reload still failed
        reloads shouldBe 2
        failed() shouldBe true
    }

    @Test
    fun `the selection's failed reload of a provisional hour is still reported once a pin's failed first load of it succeeds`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h7 = h5 + 2 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.provisional += h5
        var pinFails = true
        var reloads = 0
        server.script = { request ->
            when {
                // The pin's first load of h5 fails until the retry
                request.aircraftIds == listOf("bbbbbb") && request.from == h5 && request.cursor == null ->
                    if (pinFails) throw IOException("offline") else null

                // The selection's reload of the provisional h5 fails
                request.aircraftIds == listOf("aaaaaa") && request.from == h5 && request.until == h5 + HOUR && request.cursor == null -> {
                    reloads++
                    throw IOException("offline")
                }

                else -> null
            }
        }
        // The selection's window and the pin go out in separate batches
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")
        val (frames, replay) = session(source, cursor = h5 + 10 * MINUTE)
        fun failed(): Boolean {
            val snapshot = replay.snapshot.value
            return ReplayCoverage.of(snapshot.tracks.values, snapshot.load, ReplayDay.of(replay.state.value.day, zone)).failed
        }
        replay.load(h5) shouldBe HourState.FAILED

        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        reloads shouldBe 1

        // On to another hour of the same day, then asked again: the pin's share of h5 loads now
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        pinFails = false
        source.retry()
        runCurrent()
        replay.load(h5) shouldBe HourState.LOADED

        // Nothing loaded the selection's share of h5 again, its reload still failed
        reloads shouldBe 1
        replay.snapshot.value.load.refreshFailed shouldBe setOf(h5)
        failed() shouldBe true
    }

    @Test
    fun `after a gap change the chain left with the following hour does not page through the hour moved to a fresh chain`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val h7 = h5 + 2 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        var failing = true
        server.script = { request ->
            when {
                // The first page of a chain over h5 lists AAAAAA only, the chain over h5 and h6 came with a 300 s gap
                request.from == h5 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                ).copy(maxGapMs = if (request.until == h7) 300_000L else 900_000L)

                request.cursor == continuation -> {
                    if (failing) throw IOException("offline")
                    server.answer(request).copy(maxGapMs = 900_000L)
                }

                // The rest of the day changes the session's gap while the chain over h5 and h6 waits
                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        server.requests.first().let { it.from to it.until } shouldBe (h5 to h7)
        replay.load(h5) shouldBe HourState.FAILED
        val before = server.requests.size

        failing = false
        source.retry()
        runCurrent()

        replay.load(h5) shouldBe HourState.LOADED
        replay.load(h6) shouldBe HourState.LOADED
        // h5 loads on its fresh chain, nothing pages through it on the old one for h6
        server.requests.drop(before).filter { it.until == h7 && it.cursor?.hour == h5 }.shouldBeEmpty()
    }

    companion object {
        const val MINUTE = 60_000L
        const val DAY = 24 * HOUR

        /** 2026-11-15T10:00Z. */
        const val HOUR_10 = 1_794_736_800_000L
        const val TODAY = HOUR_10 - 10 * HOUR
        const val NOW = HOUR_10 + 30 * MINUTE
        const val WINDOW_HOUR_0 = HOUR_10 - 7 * DAY
        val WINDOW = ReplayWindow(NOW - 7 * DAY, NOW)
    }
}

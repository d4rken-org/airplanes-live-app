package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.TrailPoint
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

    private fun offering(offered: Boolean, resetsAt: Long = 1_794_787_200_000L) = mockk<AccessState>().also {
        every { it.offersHistoryTracks } returns offered
        every { it.offersHistoryAreaTracks } returns offered
        every { it.resetsAt } returns Instant.ofEpochMilli(resetsAt)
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
        val replay = frames.publish(zone, WINDOW.from, WINDOW.until, cursor, source.snapshot(source.highlight), source = StaticReplaySource())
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
    fun `the highlighted aircraft's newest day loads first, alone, and opens at its newest positions`() = runTest {
        server.fly("AAAAAA", TODAY - 10 * HOUR)
        server.fly("AAAAAA", TODAY + 8 * HOUR + 10 * MINUTE)
        // Newer, but not highlighted
        server.fly("BBBBBB", TODAY + 9 * HOUR + 10 * MINUTE)
        val source = source(listOf("BBBBBB", "AAAAAA"), highlight = "aaaaaa")

        source.opening() shouldBe AircraftSource.Opening.At(TODAY + 8 * HOUR + 10 * MINUTE)

        server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY, HOUR_10 + HOUR),
        )
        source.snapshot("AAAAAA").tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a highlighted aircraft seen nowhere is looked for day by day, and the search of all reuses those days`() = runTest {
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA")
        WINDOW.hours.size shouldBe 169

        source.opening() shouldBe AircraftSource.Opening.Empty

        server.requests.map { it.from to it.until } shouldBe
            listOf(TODAY to HOUR_10 + HOUR) +
            (1 until 7).map { TODAY - it * DAY to TODAY - (it - 1) * DAY } +
            listOf(WINDOW_HOUR_0 to TODAY - 6 * DAY)
    }

    @Test
    fun `without positions of the highlighted aircraft, the newest day with any opens`() = runTest {
        server.fly("BBBBBB", TODAY - 9 * HOUR)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening() shouldBe AircraftSource.Opening.At(TODAY - 9 * HOUR)

        // After the highlighted aircraft's 8 days
        server.requests.take(8).all { it.aircraftIds == listOf("aaaaaa") } shouldBe true
        server.requests.drop(8).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("bbbbbb"), TODAY, HOUR_10 + HOUR),
            Triple(listOf("bbbbbb"), TODAY - DAY, TODAY),
        )
    }

    @Test
    fun `nothing anywhere in the window is empty, after searching every day`() = runTest {
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA")

        source.opening() shouldBe AircraftSource.Opening.Empty

        source.days.size shouldBe 8
        server.requests.drop(8).map { it.from } shouldBe (0 until 7).map { TODAY - it * DAY } + WINDOW_HOUR_0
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
        // The selection's day and the pin go out in separate batches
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
    fun `a provisional hour's reload refused for an allowance no longer in force reports neither the limit nor a failed reload`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.provisional += h5
        fun isReload(request: HistoryTracksRequest) = request.from == h5 && request.until == h5 + HOUR && request.cursor == null
        var reloads = 0
        server.script = { request ->
            if (isReload(request)) {
                // The first reload went out under the allowance that rolled over since
                if (++reloads == 1) throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429)
                server.response(listOf(server.hour(h5, request.aircraftIds, final = true)))
            } else {
                null
            }
        }
        val source = source(listOf("AAAAAA"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        fun failed(): Boolean {
            val snapshot = replay.snapshot.value
            return ReplayCoverage.of(snapshot.tracks.values, snapshot.load, ReplayDay.of(replay.state.value.day, zone)).failed
        }
        replay.load(h5) shouldBe HourState.LOADED
        val problems = mutableListOf<ReplaySource.Problem>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.problem.collect { problems += it } }

        // The reload is out when the allowance rolls over, then its refusal arrives
        server.gated = true
        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        server.requests.count { isReload(it) } shouldBe 1
        access.value = offering(true, resetsAt = 1_794_787_200_000L + DAY)
        runCurrent()
        server.permit()
        runCurrent()

        // Asked again under the new allowance, nothing failed while that answer is still held back
        server.requests.count { isReload(it) } shouldBe 2
        replay.snapshot.value.load.refreshFailed.shouldBeEmpty()
        failed() shouldBe false

        server.open()
        runCurrent()

        problems shouldNotContain ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        source.problem.value shouldBe ReplaySource.Problem.NONE
        replay.load(h5) shouldBe HourState.LOADED
        failed() shouldBe false
        store.aircraftHour("AAAAAA", h5)!!.isFinal shouldBe true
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
        // The selection's day and the pin go out in separate batches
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

    @Test
    fun `after a gap change the hour the changing answer brought from its first page is not loaded again`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val h7 = h5 + 2 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.fly("BBBBBB", h6 + 20 * MINUTE)
        var pages = 0
        server.script = { request ->
            // A chain paging on without end fails instead of hanging the test
            if (++pages > 30) throw IOException("paging without end")
            when {
                // The chain over h5 and h6 starts with a 300 s gap and stops inside h5
                request.from == h5 && request.until == h7 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                ).copy(maxGapMs = 300_000L)

                // h5 loaded again from its first page
                request.from == h5 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, latitude = 51.0)),
                ).copy(maxGapMs = 900_000L)

                // Finishes h5 and brings all of h6 with 900 s
                request.cursor == continuation -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, after = "aaaaaa"), server.hour(h6, request.aircraftIds)),
                ).copy(maxGapMs = 900_000L)

                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)

        val changing = server.requests.indexOfFirst { it.cursor == continuation }
        changing shouldNotBe -1
        val later = server.requests.drop(changing + 1)
        later.filter { it.from <= h6 && h6 < it.until }.shouldBeEmpty()
        later.count { it.from == h5 && it.cursor == null } shouldBe 1
        replay.load(h5) shouldBe HourState.LOADED
        replay.load(h6) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        replay.snapshot.value.tracks.values.forEach { it.track.maxGapMs shouldBe 900_000L }
        // h5 drawn from its reload, not from the first page laid out with 300 s
        replay.snapshot.value.planesAt(h5 + 10 * MINUTE).single { it.hex == "AAAAAA" }.latitude shouldBe 51.0
        replay.snapshot.value.planesAt(h6 + 20 * MINUTE).single { it.hex == "BBBBBB" }.latitude shouldBe 50.0
    }

    @Test
    fun `after a gap change the chain goes on inside the hour the changing answer stopped in`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val h7 = h5 + 2 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        val stopped = HistoryTracksCursor(h6, "aaaaaa")
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.fly("BBBBBB", h6 + 20 * MINUTE)
        var pages = 0
        server.script = { request ->
            // A chain paging on without end fails instead of hanging the test
            if (++pages > 30) throw IOException("paging without end")
            when {
                // The chain over h5 and h6 starts with a 300 s gap and stops inside h5
                request.from == h5 && request.until == h7 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                ).copy(maxGapMs = 300_000L)

                // Finishes h5 with 900 s and stops inside h6
                request.cursor == continuation -> server.response(
                    listOf(
                        server.hour(h5, request.aircraftIds, after = "aaaaaa"),
                        server.hour(h6, request.aircraftIds, through = "aaaaaa"),
                    ),
                    next = stopped,
                ).copy(maxGapMs = 900_000L)

                request.cursor == stopped -> server.response(
                    listOf(server.hour(h6, request.aircraftIds, after = "aaaaaa")),
                ).copy(maxGapMs = 900_000L)

                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)

        server.requests.filter { it.cursor == stopped }.map { it.from to it.until } shouldBe listOf(h5 to h7)
        // h5 alone loads again from its first page, h6 nowhere else
        server.requests.filter { it.cursor == null && it.from <= h6 && h6 < it.until }.map { it.from to it.until } shouldBe
            listOf(h5 to h7)
        server.requests.filter { it.from == h5 && it.until == h6 && it.cursor == null }.size shouldBe 1
        replay.load(h5) shouldBe HourState.LOADED
        replay.load(h6) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        // Drawn from the pages, not an hour given up as unavailable
        listOf(h5 + 10 * MINUTE to "AAAAAA", h5 + 20 * MINUTE to "BBBBBB", h6 + 10 * MINUTE to "AAAAAA", h6 + 20 * MINUTE to "BBBBBB")
            .forEach { (time, hex) -> replay.snapshot.value.planesAt(time).map { it.hex } shouldContain hex }
    }

    @Test
    fun `after a gap change the chain goes on at the start of the hour the changing answer stopped before`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val h7 = h5 + 2 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        val stopped = HistoryTracksCursor(h6, null)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.fly("BBBBBB", h6 + 20 * MINUTE)
        var pages = 0
        server.script = { request ->
            // A chain paging on without end fails instead of hanging the test
            if (++pages > 30) throw IOException("paging without end")
            when {
                // The chain over h5 and h6 starts with a 300 s gap and stops inside h5
                request.from == h5 && request.until == h7 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                ).copy(maxGapMs = 300_000L)

                // Finishes h5 with 900 s and stops before h6's first aircraft
                request.cursor == continuation -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, after = "aaaaaa"), server.hour(h6, emptyList())),
                    next = stopped,
                ).copy(maxGapMs = 900_000L)

                request.cursor == stopped -> server.response(
                    listOf(server.hour(h6, request.aircraftIds)),
                ).copy(maxGapMs = 900_000L)

                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)

        server.requests.filter { it.cursor == stopped }.map { it.from to it.until } shouldBe listOf(h5 to h7)
        server.requests.filter { it.cursor == null && it.from <= h6 && h6 < it.until }.map { it.from to it.until } shouldBe
            listOf(h5 to h7)
        replay.load(h6) shouldBe HourState.LOADED
        listOf(h6 + 10 * MINUTE to "AAAAAA", h6 + 20 * MINUTE to "BBBBBB")
            .forEach { (time, hex) -> replay.snapshot.value.planesAt(time).map { it.hex } shouldContain hex }
    }

    @Test
    fun `after a gap change following two idle answers the chain still goes on at the start of the hour the changing answer stopped before`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val h6 = h5 + HOUR
        val h7 = h5 + 2 * HOUR
        val continuation = HistoryTracksCursor(h5, "aaaaaa")
        val stopped = HistoryTracksCursor(h6, null)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("AAAAAA", h6 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.fly("BBBBBB", h6 + 20 * MINUTE)
        var pages = 0
        var continuations = 0
        server.script = { request ->
            // A chain paging on without end fails instead of hanging the test
            if (++pages > 30) throw IOException("paging without end")
            when {
                // The chain over h5 and h6 starts with a 300 s gap and stops inside h5
                request.from == h5 && request.until == h7 && request.cursor == null -> server.response(
                    listOf(server.hour(h5, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                ).copy(maxGapMs = 300_000L)

                request.cursor == continuation -> if (++continuations <= 2) {
                    // Sends its incoming position back, still with 300 s: moves no hour on
                    server.response(listOf(server.hour(h5, emptyList())), next = continuation).copy(maxGapMs = 300_000L)
                } else {
                    // Finishes h5 with 900 s and stops before h6's first aircraft
                    server.response(
                        listOf(server.hour(h5, request.aircraftIds, after = "aaaaaa"), server.hour(h6, emptyList())),
                        next = stopped,
                    ).copy(maxGapMs = 900_000L)
                }

                request.cursor == stopped -> server.response(
                    listOf(server.hour(h6, request.aircraftIds)),
                ).copy(maxGapMs = 900_000L)

                else -> server.answer(request).copy(maxGapMs = 900_000L)
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)

        // Two idle answers, then the gap-changing one
        server.requests.filter { it.cursor == continuation }.map { it.from to it.until } shouldBe List(3) { h5 to h7 }
        continuations shouldBe 3

        assertSoftly {
            withClue("h6 continuation sent over h5..h7") {
                server.requests.filter { it.cursor == stopped }.map { it.from to it.until } shouldBe listOf(h5 to h7)
            }
            withClue("h6 state without retry") { replay.load(h6) shouldBe HourState.LOADED }
            listOf(h6 + 10 * MINUTE to "AAAAAA", h6 + 20 * MINUTE to "BBBBBB")
                .forEach { (time, hex) -> replay.snapshot.value.planesAt(time).map { it.hex } shouldContain hex }
        }
    }

    private fun MapFrames.Replay.requested(hour: Long) = snapshot.value.requested?.states?.get(hour)

    @Test
    fun `requested hours load for that aircraft alone, outside the shown day, and nothing goes out for an empty request`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val owner = Any()
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        server.requests.all { it.from >= TODAY } shouldBe true
        val sent = server.requests.size

        source.requestExtraHours(owner, "aaaaaa", emptySet())
        runCurrent()
        server.requests.size shouldBe sent

        source.requestExtraHours(owner, "aaaaaa", setOf(TODAY - 2 * HOUR, TODAY - HOUR, TODAY + 3 * HOUR))
        runCurrent()

        server.requests.drop(sent).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa"), TODAY - 2 * HOUR, TODAY),
        )
        replay.snapshot.value.requested!!.let {
            it.hex shouldBe "AAAAAA"
            it.held shouldBe false
            it.states shouldBe mapOf(
                TODAY - 2 * HOUR to RequestedHours.State.LOADED,
                TODAY - HOUR to RequestedHours.State.LOADED,
                TODAY + 3 * HOUR to RequestedHours.State.LOADED,
            )
        }
        // The session's own load of the hour is as before, the pin isn't loaded there
        replay.load(TODAY - HOUR) shouldBe HourState.UNKNOWN

        // The same request again sends nothing
        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - 2 * HOUR, TODAY - HOUR, TODAY + 3 * HOUR))
        runCurrent()
        server.requests.size shouldBe sent + 1
    }

    @Test
    fun `an idle source wakes for a request made as it went idle, not for an unchanged one, and a held one stays idle`() = runTest {
        val h5 = TODAY + 5 * HOUR
        (0..10).forEach { store.putAircraftHour(stored("AAAAAA", TODAY + it * HOUR, flightAt = if (it == 5) h5 + 10 * MINUTE else null)) }
        val owner = Any()
        val source = source(listOf("AAAAAA"))
        val frames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        val replay = frames.publish(zone, WINDOW.from, WINDOW.until, h5 + 10 * MINUTE, source.snapshot(null), source = StaticReplaySource())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            // Published by the step that found nothing to send, before the source waits for a change
            replay.snapshot.first { it.tracks.isNotEmpty() }
            source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - HOUR))
        }
        backgroundScope.launch { source.run(frames, replay) }
        runCurrent()

        server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(Triple(listOf("aaaaaa"), TODAY - HOUR, TODAY))
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADED

        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        server.requests.size shouldBe 1

        access.value = offering(false)
        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - 2 * HOUR))
        runCurrent()
        source.problem.value shouldBe ReplaySource.Problem.TIER_RESTRICTED
        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - 3 * HOUR))
        runCurrent()

        server.requests.size shouldBe 1
        replay.snapshot.value.requested!!.let {
            it.held shouldBe true
            it.states shouldBe mapOf(TODAY - 3 * HOUR to RequestedHours.State.LOADING)
        }
    }

    @Test
    fun `a half-finished broad chain is not resumed for a request, a chain of the requested aircraft alone is made`() = runTest {
        val h21 = TODAY - 3 * HOUR
        val h22 = TODAY - 2 * HOUR
        val continuation = HistoryTracksCursor(h22, "aaaaaa")
        server.gated = true
        server.script = { request ->
            // The cursor's hour and the next: the first page stops inside the next one
            if (request.from == h21 && request.cursor == null) {
                server.response(
                    listOf(server.hour(h21, request.aircraftIds), server.hour(h22, request.aircraftIds, through = "aaaaaa")),
                    next = continuation,
                )
            } else {
                null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB", "CCCCCC"))
        val (frames, replay) = session(source, cursor = h21 + 10 * MINUTE)
        server.permit()
        runCurrent()
        server.requests.last().cursor shouldBe continuation

        // The next day: nothing asks for the day before anymore, the continuation is dropped
        frames.showDay(replay, replay.days.last())
        runCurrent()
        server.open()
        runCurrent()
        val sent = server.requests.size

        source.requestExtraHours(Any(), "BBBBBB", setOf(h22, h22 + HOUR))
        runCurrent()

        server.requests.drop(sent).map { listOf(it.aircraftIds, it.from, it.until, it.cursor) } shouldBe listOf(
            listOf(listOf("bbbbbb"), h22, h22 + 2 * HOUR, null),
        )
        replay.requested(h22) shouldBe RequestedHours.State.LOADED
        replay.requested(h22 + HOUR) shouldBe RequestedHours.State.LOADED
    }

    @Test
    fun `clearing the request drops its page waiting to go out, not a page the shown day still wants`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val owner = Any()
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val sent = server.requests.size

        server.gated = true
        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        server.requests.size shouldBe sent + 1
        val waiting = server.requests.last()
        waiting.aircraftIds shouldBe listOf("aaaaaa")

        // Another owner's clear changes nothing
        source.clearExtraHours(Any())
        runCurrent()
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADING

        source.clearExtraHours(owner)
        runCurrent()
        replay.snapshot.value.requested.shouldBeNull()
        server.open()
        runCurrent()
        server.requests.size shouldBe sent + 1

        // Its answer was not taken: asked again, the same page goes out again
        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        server.requests.size shouldBe sent + 2
        server.requests.last() shouldBe waiting
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADED
    }

    @Test
    fun `clearing the request keeps the shown day's page that is out`() = runTest {
        val h5 = TODAY + 5 * HOUR
        val owner = Any()
        server.gated = true
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        server.requests.single().from shouldBe h5

        source.requestExtraHours(owner, "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        source.clearExtraHours(owner)
        runCurrent()
        server.requests.size shouldBe 1

        server.open()
        runCurrent()

        server.requests.count { it.from == h5 } shouldBe 1
        server.requests.none { it.from < TODAY } shouldBe true
        replay.load(h5) shouldBe HourState.LOADED
    }

    @Test
    fun `answers that move no hour on stop after three in a running session, the hour fails for that aircraft and a retry loads it`() = runTest {
        val h5 = TODAY + 5 * HOUR
        var repeating = true
        server.script = { request ->
            if (request.aircraftIds == listOf("aaaaaa") && repeating) {
                // Each page stops before the hour's first aircraft and sends its incoming position back
                val hour = request.cursor?.hour ?: request.from
                server.response(listOf(server.hour(hour, emptyList())), next = HistoryTracksCursor(hour, null))
            } else {
                null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val sent = server.requests.size

        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()

        server.requests.drop(sent).size shouldBe 3
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.FAILED
        source.problem.value shouldBe ReplaySource.Problem.NONE

        repeating = false
        source.retry()
        runCurrent()

        server.requests.drop(sent).size shouldBe 4
        server.requests.last().cursor shouldBe HistoryTracksCursor(TODAY - HOUR, null)
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADED
    }

    @Test
    fun `a failed page for one pin's requested hour fails it for that pin only`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.script = { request ->
            if (request.aircraftIds == listOf("aaaaaa") && request.from == TODAY - HOUR) throw IOException("offline") else null
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val sent = server.requests.size

        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.FAILED
        // Held until a retry
        server.requests.size shouldBe sent + 1

        source.requestExtraHours(Any(), "BBBBBB", setOf(TODAY - HOUR))
        runCurrent()

        server.requests.drop(sent).map { it.aircraftIds } shouldBe listOf(listOf("aaaaaa"), listOf("bbbbbb"))
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADED
    }

    @Test
    fun `a requested hour a page leaves out is unavailable for that pin only`() = runTest {
        val h5 = TODAY + 5 * HOUR
        server.script = { request ->
            // Ends without the hour
            if (request.aircraftIds == listOf("aaaaaa") && request.from == TODAY - HOUR) server.response(emptyList()) else null
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        val sent = server.requests.size

        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.FAILED

        source.requestExtraHours(Any(), "BBBBBB", setOf(TODAY - HOUR))
        runCurrent()
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.LOADED

        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()
        replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.FAILED
        server.requests.drop(sent).map { it.aircraftIds } shouldBe listOf(listOf("aaaaaa"), listOf("bbbbbb"))
    }

    @Test
    fun `F1 a requested hour before midnight the final page omits keeps the flight's take-off cut`() = runTest {
        val h5 = TODAY + 5 * HOUR
        // Cruising at 450 kt from 30 s after midnight for 20 min
        val points = (1..40).map { i -> TrailPoint(50.0 + i * 0.0625, 8.0, 35_000.0, TODAY + i * 30_000L, onGround = false) }
        server.script = { request ->
            if (request.aircraftIds == listOf("aaaaaa") && request.from == TODAY - HOUR) {
                // The final page, without the hour
                server.response(emptyList())
            } else {
                val start = request.cursor?.hour ?: request.from
                server.response((start until request.until step HOUR).map { hour ->
                    val owned = points.filter { it.observedAt >= hour && it.observedAt < hour + HOUR }
                    HistoryTrackHour(
                        hour = hour,
                        from = hour,
                        until = hour + HOUR,
                        coverage = HistoryHourStatus.COVERAGE_FULL,
                        isFinal = true,
                        aircraft = if (owned.isEmpty() || "aaaaaa" !in request.aircraftIds) {
                            emptyList()
                        } else {
                            listOf(HistoryTrackAircraft(aircraftId = "aaaaaa", runs = emptyList(), segments = listOf(HistoryTrackSegment(owned))))
                        },
                    )
                })
            }
        }
        val source = source(listOf("AAAAAA"))
        val (_, replay) = session(source, cursor = h5 + 10 * MINUTE)
        // Where its loaded positions start and end: an hour not loaded next to them cuts the flight there
        fun track() = replay.snapshot.value.tracks.getValue("AAAAAA").track
        track().segments.first().bounds?.start shouldBe TODAY

        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY - HOUR))
        runCurrent()

        assertSoftly {
            replay.requested(TODAY - HOUR) shouldBe RequestedHours.State.FAILED
            track().segments.first().bounds?.start shouldBe TODAY
        }
    }

    @Test
    fun `F1 a requested hour resumed from an ordinary single-aircraft chain whose final page omits it keeps the landing cut`() = runTest {
        val h23 = TODAY - HOUR
        // Held: the hour before midnight, cruising at 450 kt from 23 40 to 23 59 30
        val cruise = (0 until 40).map { i ->
            HistoryPoint(TrailPoint(50.0 + i * 0.0625, 8.0, 35_000.0, h23 + 40 * MIN + i * 30_000L, onGround = false), Provenance.OBSERVED)
        }
        store.putAircraftHour(
            AircraftHourChunk(
                hex = "AAAAAA",
                hour = h23,
                from = h23,
                until = h23 + HOUR,
                coverage = HistoryHourStatus.COVERAGE_FULL,
                isFinal = true,
                segments = listOf(cruise),
            ),
        ) shouldBe true
        // Held empty: the cursor's next hour, so the cursor's chain is over the hour after midnight alone
        store.putAircraftHour(stored("AAAAAA", TODAY + HOUR)) shouldBe true
        var available = false
        server.script = { request ->
            // The hour after midnight: the final page leaves it out until it is available
            if (request.from == TODAY && request.aircraftIds == listOf("aaaaaa") && !available) server.response(emptyList()) else null
        }
        server.gated = true
        val source = source(listOf("AAAAAA"))
        // Pinned replay at 00 10: the cursor's hour, after midnight, goes out in a chain of the one aircraft
        val (frames, replay) = session(source, cursor = TODAY + 10 * MIN)
        withClue("the cursor chain's page for the hour after midnight is out") {
            server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(Triple(listOf("aaaaaa"), TODAY, TODAY + HOUR))
        }

        // To the day before: the page for the hour after midnight is dropped, its chain stays pending
        frames.showDay(replay, replay.days[replay.days.size - 2])
        runCurrent()
        server.open()
        runCurrent()
        // Where its loaded positions start and end: an hour not loaded next to them cuts the flight there
        fun track() = replay.snapshot.value.tracks.getValue("AAAAAA").track
        withClue("before the request") { track().segments.last().bounds?.end shouldBe TODAY }
        val sent = server.requests.size

        // Stats asks for the hour the flight runs into
        source.requestExtraHours(Any(), "AAAAAA", setOf(TODAY))
        runCurrent()
        withClue("requests after the Stats request") {
            server.requests.drop(sent).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe
                listOf(Triple(listOf("aaaaaa"), TODAY, TODAY + HOUR))
        }

        assertSoftly {
            replay.requested(TODAY) shouldBe RequestedHours.State.FAILED
            track().segments.last().bounds?.end shouldBe TODAY
        }

        available = true
        source.retry()
        runCurrent()
        replay.requested(TODAY) shouldBe RequestedHours.State.LOADED
    }

    /** Held for [hex]: the hour before midnight, cruising at 450 kt from 23 40 to 23 59 30, or empty. */
    private fun storeHourBeforeMidnight(hex: String, cruising: Boolean) {
        val h23 = TODAY - HOUR
        val segments = if (!cruising) {
            emptyList()
        } else {
            listOf(
                (0 until 40).map { i ->
                    HistoryPoint(TrailPoint(50.0 + i * 0.0625, 8.0, 35_000.0, h23 + 40 * MIN + i * 30_000L, onGround = false), Provenance.OBSERVED)
                },
            )
        }
        store.putAircraftHour(
            AircraftHourChunk(
                hex = hex,
                hour = h23,
                from = h23,
                until = h23 + HOUR,
                coverage = HistoryHourStatus.COVERAGE_FULL,
                isFinal = true,
                segments = segments,
            ),
        ) shouldBe true
    }

    @Test
    fun `F1 a requested midnight a two-pin cursor chain ended without is loaded for that pin after a retry`() = runTest {
        val h23 = TODAY - HOUR
        storeHourBeforeMidnight("AAAAAA", cruising = true)
        storeHourBeforeMidnight("BBBBBB", cruising = false)
        // After midnight the flight goes on, three points from 00 01
        server.fly("AAAAAA", TODAY + MIN)
        // Held empty: the cursor's next hour, so the cursor's chain is over midnight's hour alone
        store.putAircraftHour(stored("AAAAAA", TODAY + HOUR)) shouldBe true
        store.putAircraftHour(stored("BBBBBB", TODAY + HOUR)) shouldBe true
        var available = false
        server.script = { request ->
            // The cursor's next hour for both pins: the final page leaves midnight out
            if (request.from == TODAY && request.aircraftIds == listOf("aaaaaa", "bbbbbb") && !available) {
                server.response(emptyList())
            } else {
                null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"))
        // A request still for the day before, where Stats asked for the hours either side, before the step that plans
        // the cursor's hours on the day after
        source.requestExtraHours(Any(), "AAAAAA", setOf(h23, TODAY))
        val (_, replay) = session(source, cursor = TODAY + 5 * MIN)
        // Where its loaded positions start and end: an hour not loaded next to them cuts the flight there
        fun track() = replay.snapshot.value.tracks.getValue("AAAAAA").track

        withClue("the ordinary two-pin chain covered midnight first") {
            server.requests.first().let { Triple(it.aircraftIds, it.from, it.until) } shouldBe
                Triple(listOf("aaaaaa", "bbbbbb"), TODAY, TODAY + HOUR)
        }
        withClue("before the retry") {
            replay.requested(TODAY) shouldBe RequestedHours.State.FAILED
            track().segments.last().bounds?.end shouldBe TODAY
        }
        val sent = server.requests.size

        available = true
        source.retry()
        runCurrent()

        assertSoftly {
            withClue("pages sent for AAAAAA's midnight after the retry") {
                server.requests.drop(sent).filter { "aaaaaa" in it.aircraftIds && it.from <= TODAY && it.until > TODAY }
                    .shouldNotBeEmpty()
            }
            replay.requested(TODAY) shouldBe RequestedHours.State.LOADED
            withClue("the flight takes in the points after midnight") { track().points.maxOf { it.observedAt } shouldBeGreaterThan TODAY }
            track().segments.last().bounds?.end shouldNotBe TODAY
        }
    }

    @Test
    fun `F26 a requested hour an ordinary page left out after Stats turned off is not a failure for that pin`() = runTest {
        val h23 = TODAY - HOUR
        val owner = Any()
        storeHourBeforeMidnight("AAAAAA", cruising = true)
        store.putAircraftHour(stored("AAAAAA", TODAY + HOUR)) shouldBe true
        server.script = { request ->
            // The hour after midnight: the final page leaves it out
            if (request.from == TODAY && request.aircraftIds == listOf("aaaaaa")) server.response(emptyList()) else null
        }
        server.gated = true
        val source = source(listOf("AAAAAA"))
        // Stats on, a request still for the day before asking for the hour after midnight, before the cursor's page
        // goes out
        source.requestExtraHours(owner, "AAAAAA", setOf(h23, TODAY))
        val (_, replay) = session(source, cursor = TODAY + 10 * MIN)
        withClue("the ordinary cursor page for the hour after midnight is out") {
            server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(Triple(listOf("aaaaaa"), TODAY, TODAY + HOUR))
        }

        // Stats off while that page is out
        source.clearExtraHours(owner)
        runCurrent()
        server.open()
        runCurrent()

        assertSoftly {
            replay.snapshot.value.requested.shouldBeNull()
            withClue("the hour an ordinary page ended without, with Stats off") {
                replay.load(TODAY) shouldBe HourState.LOADED
            }
        }
    }

    @Test
    fun `F26 a requested hour an ordinary page that was out when Stats turned on left out fails for that pin`() = runTest {
        val h23 = TODAY - HOUR
        storeHourBeforeMidnight("AAAAAA", cruising = true)
        store.putAircraftHour(stored("AAAAAA", TODAY + HOUR)) shouldBe true
        server.script = { request ->
            // The hour after midnight: the final page leaves it out
            if (request.from == TODAY && request.aircraftIds == listOf("aaaaaa")) server.response(emptyList()) else null
        }
        server.gated = true
        val source = source(listOf("AAAAAA"))
        val (_, replay) = session(source, cursor = TODAY + 10 * MIN)
        withClue("the ordinary cursor page for the hour after midnight is out") {
            server.requests.map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(Triple(listOf("aaaaaa"), TODAY, TODAY + HOUR))
        }
        // Where its loaded positions start and end: an hour not loaded next to them cuts the flight there
        fun track() = replay.snapshot.value.tracks.getValue("AAAAAA").track

        // Stats on while that page is out, a request still for the day before asking for the hour the flight runs into
        // and the one it is seen in
        source.requestExtraHours(Any(), "AAAAAA", setOf(h23, TODAY))
        runCurrent()
        server.open()
        runCurrent()

        assertSoftly {
            replay.requested(TODAY) shouldBe RequestedHours.State.FAILED
            track().segments.last().bounds?.end shouldBe TODAY
        }
    }

    companion object {
        const val MINUTE = 60_000L
        const val MIN = MINUTE
        const val DAY = 24 * HOUR

        /** 2026-11-15T10:00Z. */
        const val HOUR_10 = 1_794_736_800_000L
        const val TODAY = HOUR_10 - 10 * HOUR
        const val NOW = HOUR_10 + 30 * MINUTE
        const val WINDOW_HOUR_0 = HOUR_10 - 7 * DAY
        val WINDOW = ReplayWindow(NOW - 7 * DAY, NOW)
    }
}

package eu.darken.apl.map.core

import eu.darken.apl.common.debug.logging.Logging
import eu.darken.apl.map.core.AircraftSourceTest.Companion.DAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.Instant
import java.time.ZoneOffset

/** Which hours [AircraftSource] drops once a session holds more positions than its budget, and how they come back. */
class AircraftSourceEvictionTest : BaseTest() {

    private val zone = ZoneOffset.UTC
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

    private val logged = mutableListOf<String>()
    private val logSink = object : Logging.Logger {
        override fun log(priority: Logging.Priority, tag: String, message: String, metaData: Map<String, Any>?) {
            synchronized(logged) { logged += message }
        }
    }

    init {
        Logging.install(logSink)
    }

    @AfterEach
    fun removeLogSink() = Logging.remove(logSink)

    private fun TestScope.source(
        hexes: List<String>,
        highlight: String? = null,
        budget: Int,
        store: HistoryStore = this@AircraftSourceEvictionTest.store,
    ): AircraftSource {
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
            maxResidentPoints = budget,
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

    /** The start of the local day [daysBack] days before today's. */
    private fun day(daysBack: Int) = TODAY - daysBack * DAY

    private fun TestScope.show(frames: MapFrames, replay: MapFrames.Replay, daysBack: Int) {
        frames.showDay(replay, replay.days[replay.days.size - 1 - daysBack])
        runCurrent()
    }

    private fun MapFrames.Replay.load(hour: Long) = snapshot.value.load.state(hour)

    /** The resident hours with positions, by aircraft. */
    private suspend fun AircraftSource.withPositions(): Map<String, Set<Long>> =
        resident().mapValues { (_, hours) -> hours.filterValues { it > 0 }.keys }.filterValues { it.isNotEmpty() }

    @Test
    fun `over the budget the hours farthest from the shown day go first`() = runTest {
        (0..4).forEach { server.fly("BBBBBB", day(it) + 5 * HOUR + 10 * MINUTE) }
        val source = source(listOf("BBBBBB"), budget = 9)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)

        (1..4).forEach { show(frames, replay, it) }

        // The shown day, the nearest day to it, and the aircraft's newest hour with positions
        source.withPositions() shouldBe mapOf(
            "BBBBBB" to setOf(day(4) + 5 * HOUR, day(3) + 5 * HOUR, day(0) + 5 * HOUR),
        )
        replay.load(day(2) + 5 * HOUR) shouldBe HourState.UNKNOWN
        replay.load(day(1) + 5 * HOUR) shouldBe HourState.UNKNOWN
        replay.load(day(3) + 5 * HOUR) shouldBe HourState.LOADED
        logged.filter { it.startsWith("Dropped 1 hours far from") && it.endsWith("12 positions before, 9 after") }.size shouldBe 2
    }

    @Test
    fun `under a tiny budget only the protected hours stay`() = runTest {
        val requested = day(5) + 5 * HOUR
        val provisional = day(1) + 8 * HOUR
        server.provisional += provisional
        listOf(
            requested,
            day(4) + 5 * HOUR,
            day(3) + 5 * HOUR,
            // The hour after the shown day the cursor is in the last hour of
            day(2),
            day(2) + 5 * HOUR,
            day(1) + 5 * HOUR,
            provisional,
            day(0) + 5 * HOUR,
        ).forEach { server.fly("BBBBBB", it + 10 * MINUTE) }
        // The first one within 24 h of the last shown day
        listOf(day(2) + 2 * HOUR, day(1) + 3 * HOUR, day(0) + 3 * HOUR).forEach { server.fly("AAAAAA", it + 10 * MINUTE) }
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA", budget = 1)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)

        show(frames, replay, 1)
        show(frames, replay, 4)
        show(frames, replay, 2)
        frames.showDay(replay, replay.days[replay.days.size - 1 - 3])
        frames.seek(replay, day(2) - 50 * MINUTE)
        source.requestExtraHours(Any(), "BBBBBB", setOf(requested))
        runCurrent()

        replay.state.value.cursor shouldBe day(2) - 50 * MINUTE
        replay.snapshot.value.requested!!.states shouldBe mapOf(requested to RequestedHours.State.LOADED)
        source.withPositions() shouldBe mapOf(
            // Within 24 h of the shown day, and the newest
            "AAAAAA" to setOf(day(2) + 2 * HOUR, day(0) + 3 * HOUR),
            // Requested, shown, the cursor's next hour, within 24 h of the shown day while requested, provisional, the
            // newest. Its hour 4 days back went while it had no request, nothing asks for it again.
            "BBBBBB" to setOf(requested, day(3) + 5 * HOUR, day(2), day(2) + 5 * HOUR, provisional, day(0) + 5 * HOUR),
        )
        // More than 24 h after the shown day and not requested
        replay.load(day(1) + 5 * HOUR) shouldBe HourState.UNKNOWN
    }

    @Test
    fun `a pin highlighted later keeps the hours its request walked back over, each loaded once`() = runTest {
        val walked = (1..3).map { day(0) - it * HOUR }
        walked.forEach { server.fly("BBBBBB", it + 10 * MINUTE) }
        server.fly("AAAAAA", day(0) + 3 * HOUR + 10 * MINUTE)
        server.fly("BBBBBB", day(0) + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA", budget = 1)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)
        frames.highlight(replay, "BBBBBB")
        runCurrent()
        val owner = Any()

        // As Stats asks while a flight's cut hour moves back, each request replacing the one before
        walked.forEach { hour ->
            source.requestExtraHours(owner, "BBBBBB", setOf(hour))
            runCurrent()
            advanceTimeBy(10 * MINUTE)
            runCurrent()
        }
        val settled = server.requests.size
        advanceTimeBy(10 * MINUTE)
        runCurrent()

        source.resident().getValue("BBBBBB").filterKeys { it in walked } shouldBe walked.associateWith { 3 }
        server.requests.size shouldBe settled
        walked.forEach { hour ->
            server.requests.count { "bbbbbb" in it.aircraftIds && hour >= it.from && hour < it.until } shouldBe 1
        }
    }

    @Test
    fun `an evicted hour the store still holds comes back without a request`() = runTest {
        val dropped = day(1) + 5 * HOUR
        server.fly("BBBBBB", dropped + 10 * MINUTE)
        server.fly("BBBBBB", day(0) + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("BBBBBB"), budget = 3)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)
        show(frames, replay, 1)
        show(frames, replay, 2)
        source.resident().getValue("BBBBBB").containsKey(dropped) shouldBe false
        replay.load(dropped) shouldBe HourState.UNKNOWN
        store.aircraftHour("BBBBBB", dropped).shouldNotBeNull()
        val sent = server.requests.size

        show(frames, replay, 1)

        server.requests.size shouldBe sent
        replay.load(dropped) shouldBe HourState.LOADED
        source.resident().getValue("BBBBBB")[dropped] shouldBe 3
        replay.snapshot.value.tracks.getValue("BBBBBB").positionAt(dropped + 11 * MINUTE).shouldNotBeNull()
    }

    @Test
    fun `an evicted hour the store dropped loads again in one page`() = runTest {
        val tiny = HistoryStore(clock, HistoryStore.Limits(maxPoints = 3))
        val dropped = day(1) + 5 * HOUR
        server.fly("BBBBBB", dropped + 10 * MINUTE)
        server.fly("BBBBBB", day(0) + 5 * HOUR + 10 * MINUTE)
        // Pushes the dropped hour out of the store
        server.fly("CCCCCC", day(2) + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("BBBBBB", "CCCCCC"), budget = 6, store = tiny)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)
        show(frames, replay, 1)
        show(frames, replay, 2)
        source.resident().getValue("BBBBBB").containsKey(dropped) shouldBe false
        tiny.aircraftHour("BBBBBB", dropped).shouldBeNull()
        val sent = server.requests.size

        show(frames, replay, 1)

        server.requests.drop(sent).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("bbbbbb"), dropped, dropped + HOUR),
        )
        replay.load(dropped) shouldBe HourState.LOADED
        source.resident().getValue("BBBBBB")[dropped] shouldBe 3
    }

    @Test
    fun `evicting a chain's final hour keeps its provisional hour's reload working`() = runTest {
        val provisional = day(1) + 5 * HOUR
        val final = provisional + HOUR
        server.provisional += provisional
        server.fly("AAAAAA", provisional + 10 * MINUTE)
        server.fly("AAAAAA", final + 10 * MINUTE)
        server.fly("AAAAAA", day(0) + 5 * HOUR + 10 * MINUTE)
        server.script = { request ->
            if (request.from == provisional && request.until == final && request.cursor == null) {
                server.response(listOf(server.hour(provisional, request.aircraftIds, final = true, latitude = 51.0)))
            } else {
                null
            }
        }
        val source = source(listOf("AAAAAA", "BBBBBB"), budget = 6)
        val (frames, replay) = session(source, cursor = provisional + 10 * MINUTE)
        // One chain over both hours
        server.requests.first().let {
            it.from shouldBe provisional
            it.until shouldBe final + HOUR
        }
        show(frames, replay, 0)
        source.resident().getValue("AAAAAA").containsKey(final) shouldBe false
        val sent = server.requests.size

        show(frames, replay, 1)
        frames.seek(replay, provisional + 10 * MINUTE)
        runCurrent()
        // The final hour from the store
        server.requests.size shouldBe sent
        replay.load(final) shouldBe HourState.LOADED
        fun latitude() = replay.snapshot.value.planesAt(provisional + 10 * MINUTE).single().latitude
        latitude() shouldBe 50.0

        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()

        server.requests.drop(sent).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa", "bbbbbb"), provisional, final),
        )
        latitude() shouldBe 51.0
        store.aircraftHour("AAAAAA", provisional)!!.isFinal shouldBe true
        replay.load(final) shouldBe HourState.LOADED
    }

    @Test
    fun `the highlighted aircraft's newest hour with positions survives a tiny budget, its timeline with it`() = runTest {
        val earlier = day(3) + 5 * HOUR
        val newest = day(3) + 7 * HOUR
        server.fly("AAAAAA", earlier + 10 * MINUTE)
        server.fly("AAAAAA", newest + 10 * MINUTE)
        server.script = { request ->
            server.answer(request).let { response ->
                response.copy(
                    hours = response.hours.map { hour ->
                        hour.copy(aircraft = hour.aircraft.map { it.copy(registration = "D-AIAB", aircraftType = "A320") })
                    },
                )
            }
        }
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA", budget = 1)
        val (frames, replay) = session(source, cursor = earlier + 10 * MINUTE)

        show(frames, replay, 0)

        source.withPositions() shouldBe mapOf("AAAAAA" to setOf(newest))
        val timeline = replay.snapshot.value.tracks["AAAAAA"].shouldNotBeNull()
        timeline.track.registration shouldBe "D-AIAB"
        timeline.track.aircraftType shouldBe "A320"
        timeline.positionAt(newest + 11 * MINUTE).shouldNotBeNull()
    }

    @Test
    fun `requested hours outside the shown day under a tiny budget load once and stay`() = runTest {
        val flight = listOf(day(1) + 21 * HOUR, day(1) + 22 * HOUR, day(1) + 23 * HOUR)
        flight.forEach { server.fly("AAAAAA", it + 10 * MINUTE) }
        server.fly("AAAAAA", day(0) + HOUR + 10 * MINUTE)
        server.fly("BBBBBB", day(0) + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("AAAAAA", "BBBBBB"), highlight = "AAAAAA", budget = 1)
        val (_, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)
        val before = server.requests.size

        source.requestExtraHours(Any(), "AAAAAA", flight.toSet())
        runCurrent()
        advanceTimeBy(10 * MINUTE)
        runCurrent()

        server.requests.drop(before).map { Triple(it.aircraftIds, it.from, it.until) } shouldBe listOf(
            Triple(listOf("aaaaaa"), flight.first(), flight.last() + HOUR),
        )
        replay.snapshot.value.requested!!.states shouldBe flight.associateWith { RequestedHours.State.LOADED }
        source.withPositions().getValue("AAAAAA").containsAll(flight) shouldBe true
    }

    @Test
    fun `protected hours over the budget are kept and logged`() = runTest {
        server.fly("AAAAAA", day(0) + 2 * HOUR + 10 * MINUTE)
        server.fly("AAAAAA", day(0) + 5 * HOUR + 10 * MINUTE)
        val source = source(listOf("AAAAAA"), highlight = "AAAAAA", budget = 1)

        session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)

        source.withPositions() shouldBe mapOf("AAAAAA" to setOf(day(0) + 2 * HOUR, day(0) + 5 * HOUR))
        logged.filter { "hours far from" in it }.shouldBeEmpty()
        logged.filter { it.endsWith("hold 6 positions, over 1") }.shouldNotBeEmpty()
    }

    @Test
    fun `a session of many pins stepping through days stays within the budget outside the protected hours`() = runTest {
        val pins = (0 until 10).map { "%06X".format(0x400000 + it) }
        pins.forEach { pin -> (0..6).forEach { server.fly(pin, day(it) + 5 * HOUR + 10 * MINUTE) } }
        val budget = 90
        val source = source(pins, budget = budget)
        val (frames, replay) = session(source, cursor = day(0) + 5 * HOUR + 10 * MINUTE)

        suspend fun check() {
            val resident = source.resident()
            val shown = ReplayDay.of(replay.state.value.day, zone)
            // The shown day and each pin's newest hour with positions
            val protected = resident.values.sumOf { hours ->
                val newest = hours.filterValues { it > 0 }.keys.maxOrNull()
                hours.filterKeys { (it + HOUR > shown.start && it < shown.end) || it == newest }.values.sum()
            }
            resident.values.sumOf { it.values.sum() } shouldBeLessThanOrEqual maxOf(budget, protected)
        }

        (1..6).forEach {
            show(frames, replay, it)
            check()
        }
        (5 downTo 2).forEach {
            show(frames, replay, it)
            check()
        }

        source.resident().values.sumOf { it.values.sum() } shouldBe budget
        source.withPositions() shouldBe pins.associateWith { setOf(day(2) + 5 * HOUR, day(3) + 5 * HOUR, day(0) + 5 * HOUR) }
        replay.load(day(6) + 5 * HOUR) shouldNotBe HourState.LOADED
    }
}

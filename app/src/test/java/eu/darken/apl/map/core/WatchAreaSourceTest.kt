package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Provenance
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer.Companion.HOUR
import eu.darken.apl.map.core.ReplayLoad.HourState
import eu.darken.apl.map.ui.HistoryViews
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import java.time.ZoneOffset

class WatchAreaSourceTest : BaseTest() {

    private val zone = ZoneOffset.UTC
    private val server = FakeTracksServer()
    private val h5 = TODAY + 5 * HOUR

    private var virtualTime: () -> Long = { 0L }
    private val clock = mockk<ServerClock>().also {
        every { it.elapsed() } answers { virtualTime() }
        every { it.now() } answers { Instant.ofEpochMilli(NOW + virtualTime()) }
    }
    private val store = HistoryStore(clock)
    private val access = MutableStateFlow<AccessState?>(
        mockk<AccessState>().also {
            every { it.offersHistoryAreaTracks } returns true
            every { it.resetsAt } returns Instant.ofEpochMilli(1_794_787_200_000L)
            every { it.tier } returns AccessState.Tier.FREE
            every { it.allowanceScope } returns "principal"
        }
    )
    private val accessRepo = mockk<AccessRepo>().also { every { it.state } returns access }
    private val sessionState = MutableStateFlow<SessionState>(SessionState.Active(INSTALLATION))
    private val sessionManager = mockk<SessionManager>().also { every { it.state } returns sessionState }
    private var rereads = 0

    private fun TestScope.session(
        cursor: Long = h5 + 10 * MINUTE,
        currentIdentity: Flow<WatchServerIdentity?> = flowOf(IDENTITY),
    ): Triple<WatchAreaSource, MapFrames, MapFrames.Replay> {
        virtualTime = { testScheduler.currentTime }
        val source = WatchAreaSource(
            identity = IDENTITY,
            zone = zone,
            window = WINDOW,
            repo = server.repo,
            store = store,
            accessRepo = accessRepo,
            sessionManager = sessionManager,
            serverClock = clock,
            watchChanged = { rereads++ },
            currentIdentity = currentIdentity,
        )
        val frames = MapFrames(mockk(relaxed = true), clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        val replay = frames.publish(zone, WINDOW.from, WINDOW.until, cursor, source.snapshot(null), source = StaticReplaySource())
        backgroundScope.launch { source.run(frames, replay) }
        runCurrent()
        return Triple(source, frames, replay)
    }

    private fun MapFrames.Replay.load(hour: Long) = snapshot.value.load.state(hour)

    /** Whether the shown day reports a failed hour, also a failed reload. */
    private fun MapFrames.Replay.failed(): Boolean {
        val current = snapshot.value
        return ReplayCoverage.of(current.tracks.values, current.load, ReplayDay.of(state.value.day, zone)).failed
    }

    private fun allowance(resetsAt: Long) = mockk<AccessState>().also {
        every { it.offersHistoryAreaTracks } returns true
        every { it.resetsAt } returns Instant.ofEpochMilli(resetsAt)
        every { it.tier } returns AccessState.Tier.FREE
        every { it.allowanceScope } returns "principal"
    }

    /** Every value [source]'s problem takes from now on, none skipped. */
    private fun TestScope.problems(source: ReplaySource): List<ReplaySource.Problem> {
        val seen = mutableListOf<ReplaySource.Problem>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.problem.collect { seen += it } }
        return seen
    }

    @Test
    fun `an empty first page with next keeps the hour loading, the page without next loads it`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.gated = true
        server.areaScript = { request ->
            if (server.areaRequests.size == 1) {
                server.response(listOf(server.hour(h5, emptyList())), next = HistoryTracksCursor(h5, null))
            } else {
                server.response(listOf(server.hour(h5, listOf("aaaaaa"), after = request.after)))
            }
        }
        val (_, _, replay) = session()
        replay.load(h5) shouldBe HourState.LOADING

        server.permit()
        runCurrent()
        server.areaRequests.size shouldBe 2
        server.areaRequests[1].hour shouldBe h5
        server.areaRequests[1].after shouldBe null
        replay.load(h5) shouldBe HourState.LOADING

        server.permit()
        runCurrent()
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `aircraft are drawn before their hour completes`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        server.gated = true
        server.areaScript = { request ->
            if (request.after == null) {
                server.response(listOf(server.hour(h5, listOf("aaaaaa", "bbbbbb"), through = "aaaaaa")), next = HistoryTracksCursor(h5, "aaaaaa"))
            } else {
                server.response(listOf(server.hour(h5, listOf("aaaaaa", "bbbbbb"), after = request.after)))
            }
        }
        val (_, _, replay) = session()

        server.permit()
        runCurrent()
        server.areaRequests[1].after shouldBe "aaaaaa"
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
        replay.load(h5) shouldBe HourState.LOADING

        server.permit()
        runCurrent()
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
        replay.load(h5) shouldBe HourState.LOADED
        store.areaHour(IDENTITY, h5)!!.aircraft.map { it.hex } shouldBe listOf("AAAAAA", "BBBBBB")
    }

    @Test
    fun `a revision conflict reports a changed watch, has the watch list read again and stops loading`() = runTest {
        server.areaScript = { throw ServerApiException(code = ServerCodes.REVISION_CONFLICT, status = 409) }
        val (source, frames, replay) = session()

        source.problem.value shouldBe ReplaySource.Problem.WATCH_CHANGED
        rereads shouldBe 1
        replay.load(h5) shouldBe HourState.FAILED

        frames.seek(replay, h5 + 2 * HOUR)
        runCurrent()
        server.areaRequests.size shouldBe 1
    }

    @Test
    fun `an hour out of range fails alone`() = runTest {
        server.areaScript = { request ->
            if (request.hour == h5) throw ServerApiException(code = ServerCodes.INVALID_REQUEST, status = 400)
            server.response(listOf(server.hour(request.hour, emptyList())))
        }
        val (source, frames, replay) = session()
        source.problem.value shouldBe ReplaySource.Problem.OUT_OF_RANGE
        replay.load(h5) shouldBe HourState.FAILED

        frames.seek(replay, h5 + 2 * HOUR)
        runCurrent()
        replay.load(h5 + 2 * HOUR) shouldBe HourState.LOADED
    }

    @Test
    fun `a stored hour is used only while the session is the watch's installation`() = runTest {
        val chunk = AircraftHourChunk(
            hex = "AAAAAA",
            hour = h5,
            from = h5,
            until = h5 + HOUR,
            coverage = HistoryHourStatus.COVERAGE_FULL,
            isFinal = true,
            segments = listOf((0..2).map { HistoryPoint(TrailPoint(50.0, 8.0, 35_000.0, h5 + (10 + it) * MINUTE), Provenance.OBSERVED) }),
        )
        store.putAreaHour(IDENTITY, AreaHourChunk(h5, h5, h5 + HOUR, HistoryHourStatus.COVERAGE_FULL, true, listOf(chunk))) shouldBe true
        sessionState.value = SessionState.Active("installation-2")
        server.areaScript = { throw HistoryTracksInstallationChangedException(INSTALLATION, "installation-2") }

        val (source, _, replay) = session()

        server.areaRequests.size shouldBe 1
        replay.snapshot.value.tracks.keys.shouldBeEmpty()
        source.problem.value shouldBe ReplaySource.Problem.WATCH_CHANGED
        rereads shouldBe 0
    }

    @Test
    fun `a stored hour of the watch's installation is used without a request`() = runTest {
        val chunk = AircraftHourChunk(
            hex = "AAAAAA",
            hour = h5,
            from = h5,
            until = h5 + HOUR,
            coverage = HistoryHourStatus.COVERAGE_FULL,
            isFinal = true,
            segments = listOf((0..2).map { HistoryPoint(TrailPoint(50.0, 8.0, 35_000.0, h5 + (10 + it) * MINUTE), Provenance.OBSERVED) }),
        )
        store.putAreaHour(IDENTITY, AreaHourChunk(h5, h5, h5 + HOUR, HistoryHourStatus.COVERAGE_FULL, true, listOf(chunk))) shouldBe true

        val (_, _, replay) = session()

        // Only the hour before, which the store doesn't hold
        server.areaRequests.map { it.hour } shouldBe listOf(h5 - HOUR)
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `each area page is an operation of its own, a page asked for again keeps its id`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.fly("BBBBBB", h5 + 20 * MINUTE)
        var failing = true
        server.areaScript = { request ->
            when {
                // The hour before, nothing in it
                request.hour != h5 -> server.response(listOf(server.hour(request.hour, emptyList())))
                // Empty, yet the scan moved on
                request.after == null -> server.response(listOf(server.hour(h5, emptyList())), next = HistoryTracksCursor(h5, "a00000"))
                request.after == "a00000" -> server.response(
                    listOf(server.hour(h5, listOf("aaaaaa", "bbbbbb"), after = "a00000", through = "aaaaaa")),
                    next = HistoryTracksCursor(h5, "aaaaaa"),
                )

                else -> {
                    if (failing) throw java.io.IOException("offline")
                    server.response(listOf(server.hour(h5, listOf("aaaaaa", "bbbbbb"), after = request.after)))
                }
            }
        }
        val (source, _, replay) = session()

        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5, h5, h5 - HOUR)
        server.areaRequests.take(3).map { it.after } shouldBe listOf(null, "a00000", "aaaaaa")
        server.areaRequests.map { it.operationId }.distinct().size shouldBe 4
        replay.load(h5) shouldBe HourState.FAILED

        failing = false
        source.retry()
        runCurrent()

        server.areaRequests.size shouldBe 5
        server.areaRequests[4] shouldBe server.areaRequests[2]
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA", "BBBBBB")
    }

    @Test
    fun `a page answered after the session moved to another installation is not drawn`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.gated = true
        val (source, _, replay) = session()
        server.areaRequests.size shouldBe 1

        // The page is out for installation-1 when the session becomes installation-2
        sessionState.value = SessionState.Active("installation-2")
        server.permit()
        runCurrent()

        replay.snapshot.value.tracks.keys.shouldBeEmpty()
        source.problem.value shouldBe ReplaySource.Problem.WATCH_CHANGED
    }

    @Test
    fun `a provisional hour whose refresh failed reports the failure`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.provisional += h5
        val (_, _, replay) = session()
        replay.load(h5) shouldBe HourState.LOADED
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR)

        server.areaScript = { throw java.io.IOException("offline") }
        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR, h5)

        val snapshot = replay.snapshot.value
        val coverage = ReplayCoverage.of(snapshot.tracks.values, snapshot.load, ReplayDay.of(replay.state.value.day, zone))
        coverage.failed shouldBe true
    }

    @Test
    fun `an hour reopened from the store keeps the server's maxGapMs`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.areaScript = { request ->
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after))).copy(maxGapMs = 900_000L)
        }
        val (_, _, first) = session()
        first.snapshot.value.tracks.getValue("AAAAAA").track.maxGapMs shouldBe 900_000L
        store.areaHour(IDENTITY, h5) shouldNotBe null
        val requests = server.areaRequests.size

        // Opened again: the hour comes from the store, no request
        val (_, _, second) = session()

        server.areaRequests.size shouldBe requests
        second.snapshot.value.tracks.getValue("AAAAAA").track.maxGapMs shouldBe 900_000L
    }

    @Test
    fun `a new watch revision while a page is out hides the old revision's aircraft at once`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val h7 = h5 + 2 * HOUR
        val identity = MutableStateFlow<WatchServerIdentity?>(IDENTITY)
        val (source, frames, replay) = session(currentIdentity = identity)
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")

        // A page for revision 4 is out when the watch list moves the watch to revision 5
        server.gated = true
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        server.areaRequests.last().hour shouldBe h7
        identity.value = IDENTITY.copy(revision = 5)
        runCurrent()

        replay.snapshot.value.tracks.keys.shouldBeEmpty()
        source.problem.value shouldBe ReplaySource.Problem.WATCH_CHANGED

        // Answered after the change, the old revision's page is not drawn either
        server.permit()
        runCurrent()
        replay.snapshot.value.tracks.keys.shouldBeEmpty()
    }

    @Test
    fun `a retry that loads nothing for a failed provisional refresh keeps reporting the failure`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.provisional += h5
        val h7 = h5 + 2 * HOUR
        val (source, frames, replay) = session()
        replay.load(h5) shouldBe HourState.LOADED
        fun failed(): Boolean {
            val snapshot = replay.snapshot.value
            return ReplayCoverage.of(snapshot.tracks.values, snapshot.load, ReplayDay.of(replay.state.value.day, zone)).failed
        }

        // The provisional hour's refresh fails
        server.areaScript = { request ->
            if (request.hour == h5) throw java.io.IOException("offline")
            server.response(listOf(server.hour(request.hour, emptyList())))
        }
        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        server.areaRequests.count { it.hour == h5 } shouldBe 2
        failed() shouldBe true

        // On to another hour of the same day, then asked again
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        replay.load(h7) shouldBe HourState.LOADED
        source.retry()
        runCurrent()

        // Nothing replaced h5, its refresh still failed
        server.areaRequests.count { it.hour == h5 } shouldBe 2
        failed() shouldBe true
    }

    @Test
    fun `an area hour that was not recorded shows apart from one nothing flew in, without a highlight`() = runTest {
        fun MapFrames.Replay.view() = HistoryViews(days, zone, from, until, airborneOnly = true).of(state.value, snapshot.value)
        server.areaScript = { request -> server.response(listOf(server.hour(request.hour, emptyList()))) }
        val (_, _, recorded) = session()
        recorded.load(h5) shouldBe HourState.LOADED
        recorded.snapshot.value.tracks.keys.shouldBeEmpty()
        store.clear()

        server.areaScript = { request ->
            server.response(listOf(server.hour(request.hour, emptyList()).copy(coverage = HistoryHourStatus.COVERAGE_NONE)))
        }
        val (_, _, unrecorded) = session()
        unrecorded.load(h5) shouldBe HourState.LOADED
        unrecorded.snapshot.value.tracks.keys.shouldBeEmpty()

        // No aircraft carries the hour's status: only the session can tell the bar that h5 was not recorded
        unrecorded.view() shouldNotBe recorded.view()
    }

    @Test
    fun `a page failing just as the session moves on leaves its hour to load when the session comes back`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val h7 = h5 + 2 * HOUR
        val (_, frames, replay) = session()
        replay.load(h5) shouldBe HourState.LOADED

        server.areaScript = { request ->
            if (request.hour == h7 && server.areaRequests.count { it.hour == h7 } == 1) {
                // The session goes back to h5 in the moment the page for h7 fails
                frames.seek(replay, h5 + 10 * MINUTE)
                throw java.io.IOException("offline")
            }
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
        }
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        server.areaRequests.count { it.hour == h7 } shouldBe 1

        // Back at h7 without a retry: the page nobody wanted anymore did not fail the hour
        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()

        server.areaRequests.count { it.hour == h7 } shouldBe 2
        replay.load(h7) shouldBe HourState.LOADED
    }

    @Test
    fun `an area page that ends without completing its hour is not counted as progress`() = runTest {
        // The answer lists no hour and has no next: the pages ended before the hour completed
        server.areaScript = { server.response(emptyList()) }
        val (source, _, replay) = session()

        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR)
        replay.load(h5) shouldBe HourState.FAILED
        source.pages.value shouldBe 0L
    }

    @Test
    fun `an area hour loaded again after another hour changed the gap drops an aircraft it no longer lists`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val h7 = h5 + 2 * HOUR
        var reloaded = false
        server.areaScript = { request ->
            when {
                // The first answers for h5 and the hour before come with a 300 s gap, h5 lists AAAAAA
                request.hour <= h5 && !reloaded -> server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
                // h7 comes with another gap; h5 loaded again with it no longer lists AAAAAA
                else -> server.response(listOf(server.hour(request.hour, emptyList(), after = request.after))).copy(maxGapMs = 900_000L)
            }
        }
        val (_, frames, replay) = session()
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")

        frames.seek(replay, h7 + 10 * MINUTE)
        runCurrent()
        replay.load(h7) shouldBe HourState.LOADED

        reloaded = true
        frames.seek(replay, h5 + 10 * MINUTE)
        runCurrent()

        server.areaRequests.count { it.hour == h5 } shouldBe 2
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys.shouldBeEmpty()
        replay.snapshot.value.planesAt(h5 + 10 * MINUTE).shouldBeEmpty()
    }

    @Test
    fun `hours held by a used up allowance load once a new allowance period starts`() = runTest {
        val period = 1_794_787_200_000L
        access.value = allowance(resetsAt = period)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        var exhausted = true
        server.areaScript = { request ->
            if (exhausted) throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429)
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
        }
        val (source, _, replay) = session()
        source.problem.value shouldBe ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        replay.load(h5) shouldBe HourState.FAILED

        // The allowance rolls over while the replay stays open
        exhausted = false
        access.value = allowance(resetsAt = period + 24 * HOUR)
        runCurrent()

        source.problem.value shouldBe ReplaySource.Problem.NONE
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a used up allowance answered after a new allowance came into force while the page was out neither stops loading nor reports the limit`() = runTest {
        val period = 1_794_787_200_000L
        access.value = allowance(resetsAt = period)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.gated = true
        server.areaScript = { request ->
            // The first page was sent under the old allowance, the server refuses it for that one
            if (server.areaRequests.size == 1) throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429)
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
        }
        val (source, _, replay) = session()
        server.areaRequests.size shouldBe 1
        val problems = problems(source)

        // The allowance rolls over while that page is out, then its refusal arrives
        access.value = allowance(resetsAt = period + 24 * HOUR)
        runCurrent()
        server.open()
        runCurrent()

        problems shouldNotContain ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        source.problem.value shouldBe ReplaySource.Problem.NONE
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a provisional hour's reload refused for an allowance no longer in force reports no failed reload`() = runTest {
        val period = 1_794_787_200_000L
        access.value = allowance(resetsAt = period)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.provisional += h5
        val (source, _, replay) = session()
        replay.load(h5) shouldBe HourState.LOADED
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR)
        val problems = problems(source)

        // The reload goes out under the old allowance, its refusal for that one arrives after the allowance rolled over
        server.gated = true
        server.areaScript = { request ->
            if (server.areaRequests.size == 3) throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429)
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after, final = true)))
        }
        advanceTimeBy(ReplaySource.PROVISIONAL_REFRESH_MS + 1)
        runCurrent()
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR, h5)
        access.value = allowance(resetsAt = period + 24 * HOUR)
        runCurrent()
        server.permit()
        runCurrent()

        // Asked again under the new allowance, nothing failed while that answer is still held back
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR, h5, h5)
        replay.snapshot.value.load.refreshFailed.shouldBeEmpty()
        replay.failed() shouldBe false

        server.open()
        runCurrent()

        problems shouldNotContain ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        replay.load(h5) shouldBe HourState.LOADED
        replay.failed() shouldBe false
    }

    @Test
    fun `a used up allowance whose hint ends a later period than the page went out under holds until the period after it`() = runTest {
        // The page goes out under a period that already ended, the server refuses it for the one in force
        val period = 1_794_787_200_000L
        access.value = allowance(resetsAt = period - 24 * HOUR)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        var exhausted = true
        server.areaScript = { request ->
            // Bounded: a source that kept asking would load the hour
            if (exhausted && server.areaRequests.size <= 3) {
                val untilReset = (period - clock.now().toEpochMilli()) / 1000
                throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429, retryAfterSeconds = untilReset)
            }
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
        }
        val (source, _, replay) = session()
        source.problem.value shouldBe ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        server.areaRequests.size shouldBe 1

        // The client learns of the period the refusal was for
        access.value = allowance(resetsAt = period)
        runCurrent()

        server.areaRequests.size shouldBe 1
        source.problem.value shouldBe ReplaySource.Problem.ALLOWANCE_EXHAUSTED

        exhausted = false
        access.value = allowance(resetsAt = period + 24 * HOUR)
        runCurrent()

        source.problem.value shouldBe ReplaySource.Problem.NONE
        replay.load(h5) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `a used up allowance whose hint ends away from midnight holds loading under the allowance it went out under`() = runTest {
        // In force until the next UTC midnight; the hint ends an hour from now
        access.value = allowance(resetsAt = 1_794_787_200_000L)
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        server.areaScript = { request ->
            // Bounded: a source that kept asking would load the hour
            if (server.areaRequests.size <= 3) {
                throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429, retryAfterSeconds = 3_600)
            }
            server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
        }
        val (source, _, replay) = session()

        source.problem.value shouldBe ReplaySource.Problem.ALLOWANCE_EXHAUSTED
        server.areaRequests.size shouldBe 1
        replay.load(h5) shouldBe HourState.FAILED
    }

    @Test
    fun `playing within a day loads the next hour as well`() = runTest {
        server.fly("AAAAAA", h5 + 10 * MINUTE)
        val (_, frames, replay) = session()
        server.areaRequests.map { it.hour }.toSet() shouldBe setOf(h5 - HOUR, h5)

        frames.setPlaying(replay, true)
        runCurrent()

        server.areaRequests.map { it.hour }.toSet() shouldBe setOf(h5 - HOUR, h5, h5 + HOUR)
    }

    @Test
    fun `the hour before the cursor's loads with it while paused`() = runTest {
        server.fly("AAAAAA", h5 - HOUR + 10 * MINUTE)
        val (_, _, replay) = session()

        replay.state.value.playing shouldBe false
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR)
        replay.load(h5) shouldBe HourState.LOADED
        replay.load(h5 - HOUR) shouldBe HourState.LOADED
        replay.snapshot.value.tracks.keys shouldBe setOf("AAAAAA")
    }

    @Test
    fun `at a middle day's first hour no hour of the day before loads, also not with Whole day`() = runTest {
        val middle = ReplayDay.of(Instant.ofEpochMilli(TODAY).atZone(zone).toLocalDate().minusDays(3), zone)
        val (_, frames, replay) = session(cursor = middle.start + 10 * MINUTE)

        (middle.start - HOUR in WINDOW) shouldBe true
        server.areaRequests.map { it.hour } shouldBe listOf(middle.start)

        frames.setWholeDay(replay, true)
        runCurrent()

        server.areaRequests.map { it.hour } shouldBe (0 until 24).map { middle.start + it * HOUR }
    }

    @Test
    fun `Whole day turned on while paused and idle loads the rest of the shown day, later hours first`() = runTest {
        val (_, frames, replay) = session()
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR)
        val state = replay.state.value

        frames.setWholeDay(replay, true)
        runCurrent()

        server.areaRequests.map { it.hour } shouldBe listOf(5, 4, 6, 7, 8, 9, 10, 3, 2, 1, 0).map { TODAY + it * HOUR }
        (0..10).forEach { replay.load(TODAY + it * HOUR) shouldBe HourState.LOADED }
        // Neither a seek nor playback
        replay.state.value shouldBe state
    }

    @Test
    fun `Whole day turned off while a page of the rest of the day is out drops it and loads no more of the day`() = runTest {
        server.gated = true
        val (_, frames, replay) = session()
        server.permit()
        server.permit()
        runCurrent()
        replay.load(h5 - HOUR) shouldBe HourState.LOADED

        frames.setWholeDay(replay, true)
        runCurrent()
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR, h5 + HOUR)
        replay.load(h5 + HOUR) shouldBe HourState.LOADING

        frames.setWholeDay(replay, false)
        runCurrent()
        // Dropped while its answer is still held back
        replay.load(h5 + HOUR) shouldBe HourState.UNKNOWN

        // Nothing waits for the dropped page: another hour is asked for at once
        frames.seek(replay, h5 + 3 * HOUR)
        runCurrent()
        server.areaRequests.map { it.hour } shouldBe listOf(h5, h5 - HOUR, h5 + HOUR, h5 + 3 * HOUR)

        server.open()
        runCurrent()

        server.areaRequests.count { it.hour == h5 + HOUR } shouldBe 1
        replay.load(h5 + HOUR) shouldBe HourState.UNKNOWN
    }

    @Test
    fun `playing through a middle day's last hour does not load the next day's first hour`() = runTest {
        val middle = ReplayDay.of(Instant.ofEpochMilli(TODAY).atZone(zone).toLocalDate().minusDays(3), zone)
        val lastHour = middle.end - HOUR
        server.fly("AAAAAA", lastHour + 10 * MINUTE)
        val (_, frames, replay) = session(cursor = lastHour + 5 * MINUTE)
        backgroundScope.launch { frames.frames.collect {} }
        runCurrent()
        replay.load(lastHour) shouldBe HourState.LOADED

        frames.setPlaying(replay, true)
        runCurrent()
        replay.state.value.playing shouldBe true
        advanceTimeBy(60_000)
        runCurrent()

        replay.state.value.playing shouldBe false
        replay.state.value.day shouldBe middle.date
        (middle.end in WINDOW) shouldBe true
        server.areaRequests.map { it.hour }.toSet() shouldBe setOf(lastHour - HOUR, lastHour)
    }

    @Test
    fun `playing through a middle day's last hour with a track crossing midnight does not load the next day's first hour`() = runTest {
        val middle = ReplayDay.of(Instant.ofEpochMilli(TODAY).atZone(zone).toLocalDate().minusDays(3), zone)
        val lastHour = middle.end - HOUR
        // Observed until a minute before midnight; the point a minute after it comes along as the hour's neighbour
        val points = listOf(-3, -2, -1, 1).map { TrailPoint(50.0, 8.0, 35_000.0, middle.end + it * MINUTE) }
        server.areaScript = { request ->
            val aircraft = if (request.hour == lastHour) {
                listOf(HistoryTrackAircraft(aircraftId = "aaaaaa", runs = emptyList(), segments = listOf(HistoryTrackSegment(points))))
            } else {
                emptyList()
            }
            server.response(listOf(server.hour(request.hour, emptyList()).copy(aircraft = aircraft)))
        }
        val (_, frames, replay) = session(cursor = lastHour + 50 * MINUTE)
        backgroundScope.launch { frames.frames.collect {} }
        runCurrent()
        replay.load(lastHour) shouldBe HourState.LOADED
        // The trigger: the aircraft's stretch is clipped to end exactly at the day's end
        replay.snapshot.value.tracks.getValue("AAAAAA").day(middle.date).stretches.last().end shouldBe middle.end

        frames.setPlaying(replay, true)
        runCurrent()
        replay.state.value.playing shouldBe true
        advanceTimeBy(60_000)
        runCurrent()

        withClue("lastHour=$lastHour, next day's first hour=${middle.end}, state=${replay.state.value}") {
            server.areaRequests.map { it.hour }.toSet() shouldBe setOf(lastHour - HOUR, lastHour)
            replay.state.value.buffering shouldBe false
            replay.state.value.cursor shouldBe middle.end - 1
            replay.state.value.playing shouldBe false
            replay.state.value.day shouldBe middle.date
        }
    }

    companion object {
        private const val INSTALLATION = "installation-1"

        private val IDENTITY = WatchServerIdentity(
            localId = "local-1",
            serverWatchId = "w-9",
            revision = 4,
            installationId = INSTALLATION,
        )
    }
}

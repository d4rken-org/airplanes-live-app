package eu.darken.apl.map.ui

import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftSourceTest.Companion.MINUTE
import eu.darken.apl.map.core.AircraftSourceTest.Companion.NOW
import eu.darken.apl.map.core.AircraftSourceTest.Companion.TODAY
import eu.darken.apl.map.core.AircraftSourceTest.Companion.WINDOW
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.HistoryTrackAssembly
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Regressions of history loading on demand in [openAircraftSessionChecked]. */
class AircraftHistorySessionsRegressionTest : BaseTest() {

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
            every { it.resetsAt } returns Instant.ofEpochMilli(1_794_787_200_000L)
            every { it.tier } returns AccessState.Tier.FREE
            every { it.allowanceScope } returns "principal"
        }
    )
    private val accessRepo = mockk<AccessRepo>().also { every { it.state } returns access }

    private val live = MapAircraftProvider.Frame(
        traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
        selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
        tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
    )

    /** Collected as the screen does, every session it publishes recorded with its cursor then. */
    private fun TestScope.collectedFrames(published: MutableList<Pair<MapFrames.Replay, Long>>): MapFrames {
        virtualTime = { testScheduler.currentTime }
        val provider = mockk<MapAircraftProvider>(relaxed = true) {
            every { frames } returns flow {
                emit(live)
                awaitCancellation()
            }
        }
        val frames = MapFrames(provider, clock, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { frames.frames.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            frames.replay.filterNotNull().collect { published += it to it.state.value.cursor }
        }
        runCurrent()
        return frames
    }

    private fun source() = AircraftSource(
        hexes = listOf("AAAAAA"),
        highlight = "AAAAAA",
        window = WINDOW,
        zone = utc,
        clip = HistoryTrackAssembly.Clip.AIRCRAFT,
        repo = server.repo,
        store = store,
        accessRepo = accessRepo,
        serverClock = clock,
    )

    // Positions at 00:10, 00:11 and 00:12, the flight departs at 23:40 the day before
    private val leg = TODAY + 10 * MINUTE..TODAY + 12 * MINUTE
    private val departure = TODAY - 20 * MINUTE

    @Test
    fun `a check throwing a CancellationException ends the opening and releases the map`() = runTest {
        server.fly("AAAAAA", TODAY + 10 * MINUTE)
        val published = mutableListOf<Pair<MapFrames.Replay, Long>>()
        val frames = collectedFrames(published)
        var checked = false

        val result = withTimeoutOrNull(5.minutes) {
            openAircraftSessionChecked(frames, source(), "AAAAAA", 30.seconds, departure, leg, check = {
                checked = true
                throw CancellationException("check timed out")
            })
        }
        runCurrent()

        withClue("precondition: the positions loaded and the check ran") { checked shouldBe true }
        withClue("openAircraftSessionChecked didn't return within 5 virtual minutes after the check threw") {
            result.shouldNotBeNull()
        }
        result shouldBe CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        frames.opening.value shouldBe false
        published shouldBe emptyList()
    }
}

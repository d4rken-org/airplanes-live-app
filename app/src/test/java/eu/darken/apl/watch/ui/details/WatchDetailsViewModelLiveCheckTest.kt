package eu.darken.apl.watch.ui.details

import android.location.Location
import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.query.WatchOutcome
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.watch.core.WatchLiveCheck
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.db.types.LocationWatchEntity
import eu.darken.apl.watch.core.history.WatchCheck
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.server.WatchServerStatus
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.LiveNow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Duration
import java.time.Instant

// Location watches and aircraft carry android.location.Location
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDetailsViewModelLiveCheckTest {

    private val watchRepo = mockk<WatchRepo>(relaxed = true)
    private val liveCheck = mockk<WatchLiveCheck>()
    private val statuses = MutableStateFlow<List<Watch.Status>>(emptyList())

    @Before
    fun setup() {
        // viewModelScope is built on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { watchRepo.status } returns statuses
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private val viewModels = mutableListOf<WatchDetailsViewModel>()

    /** The ViewModel's clock ticks forever on the test's scheduler, it ends with the test. */
    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    /** With [dispatcher] the ViewModel's own scope runs on the test's virtual time, e.g. for the state's stop timeout. */
    private fun createViewModel(
        dispatcher: CoroutineDispatcher? = null,
        historyRepo: WatchHistoryRepo = mockk(relaxed = true),
    ) = WatchDetailsViewModel(
        dispatcherProvider = TestDispatcherProvider(dispatcher),
        watchRepo = watchRepo,
        searchRepo = mockk(relaxed = true),
        aircraftRepo = mockk(relaxed = true),
        locationManager2 = mockk { every { state } returns MutableStateFlow<LocationManager2.State>(LocationManager2.State.Waiting) },
        flightRepo = mockk(relaxed = true),
        historyRepo = historyRepo,
        webpageTool = mockk(relaxed = true),
        serverClock = mockk<ServerClock> { every { now() } returns NOW },
        liveCheck = liveCheck,
        hourAircraftRepo = mockk(relaxed = true),
        accessRepo = mockk<AccessRepo> { every { state } returns MutableStateFlow(null) },
        serverMode = mockk { every { state } returns flowOf(WatchServerMode.State(access = null, isActive = true)) },
        backfillFollowUp = mockk { every { period } returns flowOf(null) },
    ).apply {
        init(WATCH_ID)
        viewModels.add(this)
    }

    @Test
    fun `a held area with aircraft lists what a check finds now`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Matched(
            aircraft = listOf(FakeAircraft(hex = "3C65A3"), FakeAircraft(hex = "3C6752")),
            totalMatching = 7,
            capped = true,
            expiresAt = NOW.plusSeconds(60),
        )

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe LiveNow(count = 7)
        val matches = state.matches!!
        matches.aircraft.map { it.aircraft.hex }.toSet() shouldBe setOf("3C65A3", "3C6752")
        matches.total shouldBe 7
        matches.checkAt shouldBe NOW
        matches.checkFailed shouldBe false
    }

    @Test
    fun `an aircraft whose position is outdated gets no distance and sorts last`() = vmTest {
        fun at(latitude: Double) = Location("test").apply {
            this.latitude = latitude
            longitude = 13.4
        }
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Matched(
            aircraft = listOf(
                FakeAircraft(
                    hex = "3C65A3",
                    location = at(52.5),
                    messageSeenAt = NOW,
                    positionSeenAt = NOW.minus(Duration.ofHours(2)),
                ),
                FakeAircraft(hex = "3C6752", location = at(52.6), messageSeenAt = NOW, positionSeenAt = NOW),
            ),
            totalMatching = 2,
            capped = false,
            expiresAt = NOW.plusSeconds(60),
        )

        val matches = createViewModel().state.first { it.matches?.checking == false }.matches!!

        matches.aircraft.map { it.aircraft.hex } shouldBe listOf("3C6752", "3C65A3")
        matches.aircraft[0].distanceInMeter shouldNotBe null
        matches.aircraft[1].distanceInMeter shouldBe null
    }

    @Test
    fun `a failed check keeps the server's presence and says so`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } throws IOException("offline")

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe LiveNow(count = null)
        state.matches!!.checkFailed shouldBe true
    }

    @Test
    fun `a check that finds nothing ends the active state`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe null
        state.matches!!.total shouldBe 0
    }

    @Test
    fun `an area the server finds empty is not checked`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.ABSENT))

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe null
        coVerify(exactly = 0) { liveCheck.check(any()) }
    }

    @Test
    fun `the same definition is checked once, an edited one again`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val vm = createViewModel()
        vm.state.first { it.matches?.checking == false }

        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT, note = "edited"))
        vm.state.first { it.matches?.checking == false }
        coVerify(exactly = 1) { liveCheck.check(any()) }

        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT, revision = 2))
        vm.state.first { it.matches?.checking == false }
        coVerify(exactly = 2) { liveCheck.check(any()) }
    }

    @Test
    fun `a capped answer without a total shows its aircraft but no count`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Matched(
            aircraft = listOf(FakeAircraft(hex = "3C65A3")),
            totalMatching = null,
            capped = true,
            expiresAt = NOW.plusSeconds(60),
        )

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe LiveNow(count = null)
        val matches = state.matches!!
        matches.aircraft.size shouldBe 1
        matches.total shouldBe null
    }

    @Test
    fun `an expired answer no longer decides what is there now`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.minusSeconds(1))

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe LiveNow(count = null)
        state.matches!!.checkAt shouldBe NOW
    }

    @Test
    fun `an answer for the definition before an edit is not shown`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        val first = CompletableDeferred<WatchOutcome>()
        coEvery { liveCheck.check(match { it.definitionRevision == 1L }) } coAnswers { first.await() }
        coEvery { liveCheck.check(match { it.definitionRevision == 2L }) } returns
            WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val vm = createViewModel()
        vm.state.first { it.matches?.checking == true }

        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT, revision = 2))
        first.complete(
            WatchOutcome.Matched(listOf(FakeAircraft(hex = "3C65A3")), totalMatching = 1, capped = false, expiresAt = NOW.plusSeconds(60))
        )

        val state = vm.state.first { it.matches?.checking == false }
        state.matches!!.aircraft shouldBe emptyList()
        state.live shouldBe null
    }

    @Test
    fun `a screen subscribing again after its state stopped does not check again`() = vmTest {
        // The state stops 5s after its last subscriber, as for a sheet left in the background
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val vm = createViewModel(UnconfinedTestDispatcher(testScheduler))

        vm.state.first { it.matches?.checking == false }
        advanceTimeBy(10_000)
        vm.state.first { it.matches?.checking == false }

        coVerify(exactly = 1) { liveCheck.check(any()) }
    }

    @Test
    fun `aircraft leaving and coming back while the sheet is open spend no second check`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val vm = createViewModel()
        vm.state.first { it.matches?.checking == false }

        statuses.value = listOf(status(presence = WatchServerStatus.Presence.ABSENT))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        vm.state.first { it.matches?.checking == false }

        coVerify(exactly = 1) { liveCheck.check(any()) }
    }

    @Test
    fun `nothing is checked while no screen shows the sheet`() = vmTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.ABSENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val vm = createViewModel(UnconfinedTestDispatcher(testScheduler))
        vm.state.first()
        advanceTimeBy(10_000)

        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        advanceTimeBy(10_000)

        coVerify(exactly = 0) { liveCheck.check(any()) }
    }

    @Test
    fun `a check stuck behind the request gate gives up`() = vmTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } coAnswers { awaitCancellation() }
        val vm = createViewModel(UnconfinedTestDispatcher(testScheduler))
        backgroundScope.launch { vm.state.collect {} }
        vm.state.first { it.matches?.checking == true }

        advanceTimeBy(21_000)

        vm.state.first().matches!!.checkFailed shouldBe true
    }

    @Test
    fun `a failed check is not repeated for a screen coming back`() = vmTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } throws IOException("offline")
        val vm = createViewModel(UnconfinedTestDispatcher(testScheduler))

        vm.state.first { it.matches?.checkFailed == true }
        advanceTimeBy(10_000)
        vm.state.first { it.matches?.checkFailed == true }

        coVerify(exactly = 1) { liveCheck.check(any()) }
    }

    @Test
    fun `without a live answer the matches are the server's last match`() = vmTest {
        val match = WatchCheck(WATCH_ID, NOW.minusSeconds(600), aircraftCount = 3, seenHexes = setOf("3C65A3"))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT, lastMatch = match))
        coEvery { liveCheck.check(any()) } throws IOException("offline")

        val matches = createViewModel().state.first { it.matches?.checkFailed == true }.matches!!

        matches.checkAt shouldBe match.checkAt
        matches.total shouldBe 3
    }

    @Test
    fun `a check refused by the daily limit says so and keeps the server's last match`() = vmTest {
        val match = WatchCheck(WATCH_ID, NOW.minusSeconds(600), aircraftCount = 3, seenHexes = setOf("3C65A3"))
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT, lastMatch = match))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Rejected(ServerCodes.DAILY_ALLOWANCE_EXHAUSTED)

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.live shouldBe LiveNow(count = null)
        val matches = state.matches!!
        matches.checkLimitReached shouldBe true
        matches.checkFailed shouldBe false
        matches.checkAt shouldBe match.checkAt
        matches.total shouldBe 3
    }

    @Test
    fun `a check refused for another reason is a failed check`() = vmTest {
        statuses.value = listOf(status(presence = WatchServerStatus.Presence.PRESENT))
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Rejected(ServerCodes.TIER_RESTRICTED)

        val matches = createViewModel().state.first { it.matches?.checking == false }.matches!!

        matches.checkFailed shouldBe true
        matches.checkLimitReached shouldBe false
    }

    @Test
    fun `last seen follows the server, not a cached aircraft heard from later`() = vmTest {
        val match = WatchCheck(WATCH_ID, NOW.minusSeconds(600), aircraftCount = 1, seenHexes = setOf("3C65A3"))
        // The cached aircraft's last message can be from a flight the watch never matched
        val cached = FakeAircraft(hex = "3C65A3", messageSeenAt = NOW.minusSeconds(5))
        statuses.value = listOf(
            status(presence = WatchServerStatus.Presence.PRESENT, lastMatch = match, tracked = setOf(cached))
        )
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))
        val historyRepo = mockk<WatchHistoryRepo>(relaxed = true) {
            every { historyLastSeen } returns flowOf(mapOf(WATCH_ID to NOW.minusSeconds(300)))
        }

        val state = createViewModel(historyRepo = historyRepo).state
            .first { it.lastSeenAt != null && it.lastSeenAt != match.checkAt }

        state.lastSeenAt shouldBe NOW.minusSeconds(300)
    }

    @Test
    fun `without a history sighting last seen is the server's last match`() = vmTest {
        val match = WatchCheck(WATCH_ID, NOW.minusSeconds(600), aircraftCount = 1, seenHexes = setOf("3C65A3"))
        val cached = FakeAircraft(hex = "3C65A3", messageSeenAt = NOW.minusSeconds(5))
        statuses.value = listOf(
            status(presence = WatchServerStatus.Presence.PRESENT, lastMatch = match, tracked = setOf(cached))
        )
        coEvery { liveCheck.check(any()) } returns WatchOutcome.Absent(expiresAt = NOW.plusSeconds(60))

        val state = createViewModel().state.first { it.matches?.checking == false }

        state.lastSeenAt shouldBe match.checkAt
    }

    private fun status(
        presence: WatchServerStatus.Presence,
        revision: Long = 1,
        note: String = "",
        lastMatch: WatchCheck? = null,
        tracked: Set<Aircraft> = emptySet(),
    ) = LocationWatch.Status(
        watch = LocationWatch(
            BaseWatchEntity(
                id = WATCH_ID,
                watchType = LocationWatchEntity.TYPE_KEY,
                latitude = 52.5,
                longitude = 13.4,
                radius = 25_000f,
                definitionRevision = revision,
                userNote = note,
            ),
            LocationWatchEntity(id = WATCH_ID, label = "Berlin"),
        ),
        lastHit = lastMatch,
        tracked = tracked,
        server = WatchServerStatus(
            isHeld = true,
            status = WatchServerStatus.Status.ACTIVE,
            pauseReason = null,
            rejection = null,
            presence = presence,
            lastMatch = lastMatch,
        ),
    )

    companion object {
        private const val WATCH_ID = "location-1"
        private val NOW = Instant.ofEpochSecond(1_700_000_000)
    }
}

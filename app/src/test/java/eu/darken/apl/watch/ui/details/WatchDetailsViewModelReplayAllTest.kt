package eu.darken.apl.watch.ui.details

import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.db.types.LocationWatchEntity
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.history.WatchHourAircraftRepo
import eu.darken.apl.watch.core.history.WatchServerIdentity
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.LocationWatch
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.TimeZone

// Location watches carry android.location.Location
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDetailsViewModelReplayAllTest {

    private val watchRepo = mockk<WatchRepo>(relaxed = true)
    private val historyRepo = mockk<WatchHistoryRepo>(relaxed = true)
    private val hourRepo = mockk<WatchHourAircraftRepo>()
    private val access = MutableStateFlow<AccessState?>(null)
    private val revisionIdentity = MutableStateFlow<WatchServerIdentity?>(IDENTITY)
    private var now = NOW
    private val zoneBefore = TimeZone.getDefault()

    @Before
    fun setup() {
        // viewModelScope is built on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE))
        every { watchRepo.status } returns MutableStateFlow(listOf(status()))
        every { historyRepo.serverIdentity(WATCH_ID) } returns MutableStateFlow(IDENTITY)
        every { historyRepo.serverIdentity(WATCH_ID, DEFINITION_REVISION) } returns revisionIdentity
        access.value = accessState(lists = false, hasArea = true, offersArea = true)
    }

    @After
    fun teardown() {
        TimeZone.setDefault(zoneBefore)
        Dispatchers.resetMain()
    }

    private val viewModels = mutableListOf<WatchDetailsViewModel>()

    /** The ViewModel's clocks tick forever, they end with the test. */
    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private fun createViewModel() = WatchDetailsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        watchRepo = watchRepo,
        searchRepo = mockk(relaxed = true),
        aircraftRepo = mockk(relaxed = true),
        locationManager2 = mockk { every { state } returns MutableStateFlow<LocationManager2.State>(LocationManager2.State.Waiting) },
        flightRepo = mockk(relaxed = true),
        historyRepo = historyRepo,
        webpageTool = mockk(relaxed = true),
        serverClock = mockk<ServerClock> { every { now() } answers { now } },
        liveCheck = mockk(relaxed = true),
        hourAircraftRepo = hourRepo,
        accessRepo = mockk<AccessRepo> { every { state } returns access },
        serverMode = mockk { every { state } returns flowOf(WatchServerMode.State(access = null, isActive = true)) },
        backfillFollowUp = mockk { every { period } returns flowOf(null) },
    ).apply {
        init(WATCH_ID)
        viewModels.add(this)
    }

    private suspend fun WatchDetailsViewModel.awaitPicked(vararg hours: Instant): WatchDetailsViewModel.HourSelection =
        state.first { it.hourSelection?.selected == hours.toList() }.hourSelection!!

    /** A tap that did nothing leaves the navigation queue empty, so the next navigation is this one. */
    private suspend fun WatchDetailsViewModel.shouldHaveOpenedNothing() {
        goUpgrade()
        navEvents.first() shouldBe NavEvent.GoTo(DestinationUpgrade)
    }

    private fun areaReplay(hours: List<Instant>, at: Instant) = MapOptions.AreaReplay(
        hours = hours.map { it.toEpochMilli() },
        at = at.toEpochMilli(),
        localId = WATCH_ID,
        serverWatchId = "server-1",
        revision = 4,
        installationId = "install-1",
        zone = ZONE,
        latitude = 52.5,
        longitude = 13.4,
        radiusMeters = 25_000f,
    )

    private fun opened(hours: List<Instant>, at: Instant) =
        NavEvent.GoTo(DestinationMap(mapOptions = MapOptions(areaReplay = areaReplay(hours, at))))

    @Test
    fun `with area tracks alone an hour is picked for Replay all, without listing its aircraft`() = vmTest {
        val vm = createViewModel()

        vm.selectHourSlot(slot(HOUR))

        val selection = vm.awaitPicked(HOUR)
        selection.replayAll shouldBe true
        selection.canReplayAll shouldBe true
        selection.listsAircraft shouldBe false
        selection.aircraft shouldBe null
        verify(exactly = 0) { hourRepo.load(any(), any()) }
    }

    @Test
    fun `with the hour list as well a pick lists its aircraft and offers Replay all`() = vmTest {
        access.value = accessState(lists = true, hasArea = true, offersArea = true)
        every { hourRepo.load(IDENTITY, HOUR) } returns flowOf(HourAircraftState.Complete(emptyList(), false, HourCoverage.FULL))
        val vm = createViewModel()

        vm.selectHourSlot(slot(HOUR))

        val selection = vm.state.first { it.hourSelection?.aircraft is HourAircraftState.Complete }.hourSelection!!
        selection.replayAll shouldBe true
        selection.listsAircraft shouldBe true
    }

    @Test
    fun `without area tracks Replay all is not offered and opens nothing`() = vmTest {
        access.value = accessState(lists = true, hasArea = false, offersArea = false)
        every { hourRepo.load(any(), any()) } returns flowOf(HourAircraftState.Complete(emptyList(), false, HourCoverage.FULL))
        val vm = createViewModel()
        vm.selectHourSlot(slot(HOUR))

        val selection = vm.awaitPicked(HOUR)
        selection.replayAll shouldBe false
        selection.canReplayAll shouldBe false

        vm.replayAll()

        vm.shouldHaveOpenedNothing()
    }

    @Test
    fun `without area tracks or the hour list nothing can be picked`() = vmTest {
        access.value = accessState(lists = false, hasArea = false, offersArea = false)
        val vm = createViewModel()

        vm.selectHourSlot(slot(HOUR))

        vm.state.first().hourSelection shouldBe null
    }

    @Test
    fun `Replay all opens the picked hour on the map with the watch, the zone and its circle`() = vmTest {
        val vm = createViewModel()
        vm.selectHourSlot(slot(HOUR))
        vm.awaitPicked(HOUR)

        vm.replayAll()

        vm.navEvents.first() shouldBe opened(listOf(HOUR), at = HOUR)
    }

    @Test
    fun `without area replay in the tier Replay all offers the upgrade instead`() = vmTest {
        access.value = accessState(lists = false, hasArea = true, offersArea = false)
        val vm = createViewModel()
        vm.selectHourSlot(slot(HOUR))
        vm.awaitPicked(HOUR).replayAll shouldBe true

        vm.replayAll()

        vm.events.first() shouldBe WatchDetailsEvents.HistoryUpsell
        vm.shouldHaveOpenedNothing()
    }

    @Test
    fun `a pick that aged out of the kept hours can't replay`() = vmTest {
        val vm = createViewModel()
        vm.selectHourSlot(slot(OLDEST))
        vm.awaitPicked(OLDEST).canReplayAll shouldBe true

        now = NOW.plus(HOUR_STEP)
        vm.replayAll()

        vm.shouldHaveOpenedNothing()
        WatchDetailsViewModel.HourSelection(
            range = WatchDetailsViewModel.HourSelection.rangeAt(now),
            selected = listOf(OLDEST),
            replayAll = true,
        ).canReplayAll shouldBe false
    }

    @Test
    fun `while the server holds another definition than the one read Replay all opens nothing`() = vmTest {
        revisionIdentity.value = null
        val vm = createViewModel()
        vm.selectHourSlot(slot(HOUR))
        vm.awaitPicked(HOUR)

        vm.replayAll()

        vm.shouldHaveOpenedNothing()
    }

    @Test
    fun `the repeated hour of a fall-back night opens at its first instance`() = vmTest {
        // 02:00-03:00 in Berlin twice on 2026-10-25: first in summer time, then in winter time
        val summer = Instant.parse("2026-10-25T00:00:00Z")
        val winter = Instant.parse("2026-10-25T01:00:00Z")
        now = Instant.parse("2026-10-26T12:20:00Z")
        val vm = createViewModel()
        vm.selectHourSlot(slot(summer, winter))
        vm.awaitPicked(summer, winter)

        vm.replayAll()

        vm.navEvents.first() shouldBe opened(listOf(summer, winter), at = summer)
    }

    @Test
    fun `a repeated hour whose first instance aged out opens at the second`() = vmTest {
        val summer = Instant.parse("2026-10-25T00:00:00Z")
        val winter = Instant.parse("2026-10-25T01:00:00Z")
        now = Instant.parse("2026-10-26T12:20:00Z")
        val vm = createViewModel()
        vm.selectHourSlot(slot(summer, winter))
        vm.awaitPicked(summer, winter)

        // The kept hours now start with the winter instance
        now = Instant.parse("2026-11-01T01:20:00Z")
        vm.replayAll()

        vm.navEvents.first() shouldBe opened(listOf(summer, winter), at = winter)
    }

    @Test
    fun `an hour of a spring-forward day opens at that instant`() = vmTest {
        // 03:00 summer time in Berlin, the hour after the skipped 02:00
        val afterJump = Instant.parse("2026-03-29T01:00:00Z")
        now = Instant.parse("2026-03-30T12:20:00Z")
        val vm = createViewModel()
        vm.selectHourSlot(slot(afterJump))
        vm.awaitPicked(afterJump)

        vm.replayAll()

        vm.navEvents.first() shouldBe opened(listOf(afterJump), at = afterJump)
    }

    private fun accessState(lists: Boolean, hasArea: Boolean, offersArea: Boolean) = mockk<AccessState> {
        every { offersWatchHourAircraft } returns lists
        every { maxLocationWatchRadiusKm } returns 25
        every { hasAircraftHistory } returns false
        every { offersAircraftHistory } returns false
        every { hasHistoryTracks } returns false
        every { offersHistoryTracks } returns false
        every { hasHistoryAreaTracks } returns hasArea
        every { offersHistoryAreaTracks } returns offersArea
    }

    private fun slot(vararg hours: Instant) = WatchActivityGrid.Slot(WatchActivityGrid.State.ACTIVE, 1, hours.toList())

    private fun status() = LocationWatch.Status(
        watch = LocationWatch(
            BaseWatchEntity(
                id = WATCH_ID,
                watchType = LocationWatchEntity.TYPE_KEY,
                latitude = 52.5,
                longitude = 13.4,
                radius = 25_000f,
                definitionRevision = DEFINITION_REVISION,
            ),
            LocationWatchEntity(id = WATCH_ID, label = "Berlin"),
        ),
        lastHit = null,
    )

    companion object {
        private const val WATCH_ID = "location-1"
        private const val ZONE = "Europe/Berlin"
        private const val DEFINITION_REVISION = 2L
        private val NOW = Instant.parse("2026-11-09T12:20:00Z")
        private val HOUR_STEP = Duration.ofHours(1)
        private val CURRENT = NOW.truncatedTo(ChronoUnit.HOURS)
        private val OLDEST = CURRENT.minus(Duration.ofDays(7))
        private val HOUR = CURRENT.minus(Duration.ofHours(3))
        private val IDENTITY = WatchServerIdentity(WATCH_ID, "server-1", revision = 4, installationId = "install-1")
    }
}

package eu.darken.apl.watch.ui.details

import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.access.replayPolicy
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.history.HourAircraft
import eu.darken.apl.watch.core.history.HourAircraftState
import eu.darken.apl.watch.core.history.HourCoverage
import eu.darken.apl.watch.core.history.WatchActivityGrid
import eu.darken.apl.watch.core.history.WatchActivityTimeline
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.history.WatchHourAircraftRepo
import eu.darken.apl.watch.core.history.WatchServerIdentity
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.Watch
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
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch
import testhelper.watch.locationWatch
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

// Location watches carry android.location.Location
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchDetailsViewModelHourReplayTest {

    private val watchRepo = mockk<WatchRepo>(relaxed = true)
    private val statuses = MutableStateFlow<List<Watch.Status>>(emptyList())
    private val access = MutableStateFlow<AccessState?>(null)
    private val historyRepo = mockk<WatchHistoryRepo>(relaxed = true)
    private val hourRepo = mockk<WatchHourAircraftRepo>(relaxed = true)

    @Before
    fun setup() {
        // viewModelScope is built on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { watchRepo.status } returns statuses
        statuses.value = listOf(aircraftStatus())
        access.value = accessState(hasHistory = true, offersHistory = true)
    }

    @After
    fun teardown() {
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

    private fun createViewModel(watchId: String = AIRCRAFT_ID) = WatchDetailsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        watchRepo = watchRepo,
        searchRepo = mockk(relaxed = true),
        aircraftRepo = mockk<AircraftRepo> { every { cache } returns flowOf(emptyMap()) },
        locationManager2 = mockk { every { state } returns MutableStateFlow<LocationManager2.State>(LocationManager2.State.Waiting) },
        flightRepo = mockk(relaxed = true),
        historyRepo = historyRepo,
        webpageTool = mockk(relaxed = true),
        serverClock = mockk<ServerClock> { every { now() } returns NOW },
        liveCheck = mockk(relaxed = true),
        hourAircraftRepo = hourRepo,
        accessRepo = mockk<AccessRepo> { every { state } returns access },
        serverMode = mockk { every { state } returns flowOf(WatchServerMode.State(access = null, isActive = true)) },
        backfillFollowUp = mockk { every { period } returns flowOf(null) },
    ).apply {
        init(watchId)
        viewModels.add(this)
    }

    /** A tap that did nothing leaves both queues empty, so the next navigation and event are these. */
    private suspend fun WatchDetailsViewModel.shouldHaveDoneNothing(watchId: String = AIRCRAFT_ID) {
        navUp()
        navEvents.first() shouldBe NavEvent.Up
        removeAlert()
        events.first() shouldBe WatchDetailsEvents.RemovalConfirmation(watchId)
    }

    @Test
    fun `an aircraft watch with history opens its seen hours on the map`() = vmTest {
        createViewModel().state.first().hourReplay shouldBe true
    }

    @Test
    fun `a seen hour opens the aircraft's history at that hour`() = vmTest {
        val vm = createViewModel()

        vm.replayHourSlot(slot(HOUR))

        vm.navEvents.first() shouldBe NavEvent.GoTo(
            DestinationMap(
                mapOptions = MapOptions.focus(HEX).copy(
                    follow = true,
                    replayWindow = MapOptions.ReplayWindow(
                        from = HOUR.toEpochMilli(),
                        until = HOUR.plus(HOUR_STEP).toEpochMilli(),
                    ),
                )
            )
        )
    }

    @Test
    fun `a seen two-hour slot opens both of its hours`() = vmTest {
        val vm = createViewModel()
        val second = HOUR.plus(HOUR_STEP)

        vm.replayHourSlot(slot(HOUR, second))

        vm.navEvents.first() shouldBe NavEvent.GoTo(
            DestinationMap(
                mapOptions = MapOptions.focus(HEX).copy(
                    follow = true,
                    replayWindow = MapOptions.ReplayWindow(
                        from = HOUR.toEpochMilli(),
                        until = second.plus(HOUR_STEP).toEpochMilli(),
                    ),
                )
            )
        )
    }

    @Test
    fun `quiet, unknown and later hours open nothing`() = vmTest {
        val vm = createViewModel()

        vm.replayHourSlot(slot(HOUR, state = WatchActivityGrid.State.INACTIVE))
        vm.replayHourSlot(slot(HOUR, state = WatchActivityGrid.State.UNKNOWN))
        vm.replayHourSlot(slot(HOUR, state = WatchActivityGrid.State.NOT_YET))

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `without replay in the tier a seen hour offers the upgrade instead`() = vmTest {
        access.value = accessState(hasHistory = true, offersHistory = false)
        val vm = createViewModel()
        vm.state.first().hourReplay shouldBe true

        vm.replayHourSlot(slot(HOUR))

        vm.events.first() shouldBe WatchDetailsEvents.HistoryUpsell
        vm.goUpgrade()
        vm.navEvents.first() shouldBe NavEvent.GoTo(DestinationUpgrade)
    }

    @Test
    fun `without aircraft history hours do not open`() = vmTest {
        access.value = accessState(hasHistory = false, offersHistory = false)
        val vm = createViewModel()
        vm.state.first().hourReplay shouldBe false

        vm.replayHourSlot(slot(HOUR))

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `a policy listing history_aircraft but no history tracks opens no hours and offers no upgrade`() = vmTest {
        access.value = replayPolicy("map", "history_aircraft")
        val vm = createViewModel()
        vm.state.first().hourReplay shouldBe false

        vm.replayHourSlot(slot(HOUR))

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `without access state hours do not open`() = vmTest {
        access.value = null
        val vm = createViewModel()
        vm.state.first().hourReplay shouldBe false

        vm.replayHourSlot(slot(HOUR))

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `a location watch does not open hours on the map`() = vmTest {
        statuses.value = listOf(locationStatus())
        val vm = createViewModel(watchId = LOCATION_ID)
        vm.state.first().hourReplay shouldBe false

        vm.replayHourSlot(slot(HOUR))

        vm.shouldHaveDoneNothing(watchId = LOCATION_ID)
    }

    @Test
    fun `with only history tracks offered a seen hour opens the aircraft's history`() = vmTest {
        access.value = mockk<AccessState> {
            every { offersWatchHourAircraft } returns false
            every { offersWatchHourAircraftAll } returns false
            every { maxLocationWatchRadiusKm } returns 25
            every { hasHistoryTracks } returns true
            every { offersHistoryTracks } returns true
            every { hasHistoryAreaTracks } returns false
            every { offersHistoryAreaTracks } returns false
        }
        val vm = createViewModel()
        vm.state.first().hourReplay shouldBe true

        vm.replayHourSlot(slot(HOUR))

        withTimeout(1_000) { vm.navEvents.first() } shouldBe NavEvent.GoTo(
            DestinationMap(
                mapOptions = MapOptions.focus(HEX).copy(
                    follow = true,
                    replayWindow = MapOptions.ReplayWindow(from = HOUR.toEpochMilli(), until = HOUR.plus(HOUR_STEP).toEpochMilli()),
                )
            )
        )
    }

    private fun listHours() {
        every { historyRepo.serverIdentity(AIRCRAFT_ID) } returns flowOf(IDENTITY)
        every { hourRepo.load(IDENTITY, any()) } returns flowOf(
            HourAircraftState.Complete(emptyList(), provisional = false, coverage = HourCoverage.FULL)
        )
    }

    private suspend fun WatchDetailsViewModel.pick(vararg hours: Instant) {
        selectHourSlot(slot(*hours))
        state.first { it.hourSelection?.selected == hours.toList() }
    }

    /** The grid's timeline, [seen] active and every other hour unknown. */
    private fun seenIn(vararg seen: Instant) {
        every { historyRepo.activity(AIRCRAFT_ID, any(), any()) } answers {
            val from = WatchActivityTimeline.hourOf(secondArg())
            val until = WatchActivityTimeline.hourOf(thirdArg())
            val active = List(Duration.between(from, until).toHours().toInt() + 1) {
                from.plus(HOUR_STEP.multipliedBy(it.toLong())) in seen
            }
            flowOf(
                WatchActivityTimeline(
                    from = from,
                    cells = active.map { if (it) WatchActivityTimeline.Cell.ACTIVE else WatchActivityTimeline.Cell.UNKNOWN },
                    counts = active.map { if (it) 1 else 0 },
                )
            )
        }
    }

    private fun listed(vararg aircraft: HourAircraft) =
        HourAircraftState.Complete(aircraft.toList(), provisional = false, coverage = HourCoverage.FULL)

    @Test
    fun `with the hour list a picked hour's card replays the aircraft's history over exactly the picked hours`() = vmTest {
        val second = HOUR.plus(HOUR_STEP)
        seenIn(HOUR)
        every { historyRepo.serverIdentity(AIRCRAFT_ID) } returns flowOf(IDENTITY)
        every { hourRepo.load(IDENTITY, HOUR) } returns flowOf(listed(HourAircraft(HEX, HOUR.plusSeconds(600))))
        every { hourRepo.load(IDENTITY, second) } returns flowOf(listed(HourAircraft(HEX, second.plusSeconds(300))))
        access.value = accessState(hasHistory = true, offersHistory = true, listsAll = true)
        val vm = createViewModel()
        vm.state.first { it.hourSelection != null }.apply {
            hourReplay shouldBe true
            hourSelection!!.listsAircraft shouldBe true
            hourSelection!!.replayHours shouldBe true
            hourSelection!!.replayAll shouldBe false
        }

        vm.pick(HOUR, second)

        vm.state.first { it.hourSelection?.aircraft is HourAircraftState.Complete }.hourSelection!!.apply {
            // Seen in both hours, listed once with its later sighting
            aircraft shouldBe listed(HourAircraft(HEX, second.plusSeconds(300)))
            selectedSlot shouldBe WatchActivityGrid.Slot(WatchActivityGrid.State.ACTIVE, 1, listOf(HOUR))
            canReplayHours shouldBe true
            replayAll shouldBe false
        }
        verify(exactly = 1) { hourRepo.load(IDENTITY, HOUR) }
        verify(exactly = 1) { hourRepo.load(IDENTITY, second) }
        verify(exactly = 2) { hourRepo.load(any(), any()) }

        vm.replayPickedHours()

        vm.navEvents.first() shouldBe NavEvent.GoTo(
            DestinationMap(
                mapOptions = MapOptions.focus(HEX).copy(
                    follow = true,
                    replayWindow = MapOptions.ReplayWindow(
                        from = HOUR.toEpochMilli(),
                        until = second.plus(HOUR_STEP).toEpochMilli(),
                    ),
                )
            )
        )
    }

    @Test
    fun `with the hour list a filter watch's picked hour lists its aircraft and opens no map`() = vmTest {
        statuses.value = listOf(FilterWatch.Status(watch = filterWatch(id = FILTER_ID), lastHit = null))
        every { historyRepo.serverIdentity(FILTER_ID) } returns flowOf(FILTER_IDENTITY)
        val aircraft = listed(HourAircraft("4B1805", HOUR.plusSeconds(900)))
        every { hourRepo.load(FILTER_IDENTITY, HOUR) } returns flowOf(aircraft)
        access.value = accessState(hasHistory = true, offersHistory = true, listsAll = true)
        val vm = createViewModel(watchId = FILTER_ID)

        vm.pick(HOUR)

        vm.state.first { it.hourSelection?.aircraft is HourAircraftState.Complete }.apply {
            hourReplay shouldBe false
            hourSelection!!.aircraft shouldBe aircraft
            hourSelection!!.listsAircraft shouldBe true
            hourSelection!!.canReplayHours shouldBe false
            hourSelection!!.canReplayAll shouldBe false
        }
    }

    @Test
    fun `with the hour list and without replay in the tier a picked hour's card offers the upgrade`() = vmTest {
        listHours()
        access.value = accessState(hasHistory = true, offersHistory = false, listsAll = true)
        val vm = createViewModel()

        vm.pick(HOUR)
        vm.replayPickedHours()

        vm.events.first() shouldBe WatchDetailsEvents.HistoryUpsell
    }

    @Test
    fun `with the hour list and without aircraft history a picked hour's card replays nothing`() = vmTest {
        listHours()
        access.value = accessState(hasHistory = false, offersHistory = false, listsAll = true)
        val vm = createViewModel()
        vm.state.first { it.hourSelection != null }.hourSelection!!.replayHours shouldBe false

        vm.pick(HOUR)
        vm.replayPickedHours()

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `without a picked hour the card's replay does nothing`() = vmTest {
        listHours()
        access.value = accessState(hasHistory = true, offersHistory = true, listsAll = true)
        val vm = createViewModel()
        vm.state.first { it.hourSelection != null }

        vm.replayPickedHours()

        vm.shouldHaveDoneNothing()
    }

    @Test
    fun `upgrading opens the upgrade screen`() = vmTest {
        val vm = createViewModel()

        vm.goUpgrade()

        vm.navEvents.first() shouldBe NavEvent.GoTo(DestinationUpgrade)
    }

    private fun accessState(hasHistory: Boolean, offersHistory: Boolean, listsAll: Boolean = false) = mockk<AccessState> {
        every { offersWatchHourAircraft } returns false
        every { offersWatchHourAircraftAll } returns listsAll
        every { maxLocationWatchRadiusKm } returns 25
        every { hasHistoryTracks } returns hasHistory
        every { offersHistoryTracks } returns offersHistory
        every { hasHistoryAreaTracks } returns false
        every { offersHistoryAreaTracks } returns false
    }

    private fun slot(vararg hours: Instant, state: WatchActivityGrid.State = WatchActivityGrid.State.ACTIVE) =
        WatchActivityGrid.Slot(state, 1, hours.toList())

    private fun aircraftStatus() = AircraftWatch.Status(
        watch = aircraftWatch(id = AIRCRAFT_ID, hex = HEX),
        lastHit = null,
    )

    private fun locationStatus() = LocationWatch.Status(
        watch = locationWatch(
            id = LOCATION_ID,
            latitude = 52.5,
            longitude = 13.4,
            radiusInMeters = 25_000f,
            label = "Berlin",
        ),
        lastHit = null,
    )

    companion object {
        private const val AIRCRAFT_ID = "aircraft-1"
        private const val LOCATION_ID = "location-1"
        private const val FILTER_ID = "filter-1"
        private const val HEX = "3C65A3"
        private val NOW = Instant.parse("2026-11-09T12:20:00Z")
        private val HOUR_STEP = Duration.ofHours(1)
        private val HOUR = NOW.truncatedTo(ChronoUnit.HOURS).minus(Duration.ofHours(3))
        private val IDENTITY = WatchServerIdentity(AIRCRAFT_ID, "server-1", revision = 1, installationId = "install-1")
        private val FILTER_IDENTITY = WatchServerIdentity(FILTER_ID, "server-2", revision = 1, installationId = "install-1")
    }
}

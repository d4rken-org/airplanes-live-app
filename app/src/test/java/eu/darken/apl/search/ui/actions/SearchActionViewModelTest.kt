package eu.darken.apl.search.ui.actions

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.location.LocationManager2
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.legs.ui.DestinationAircraftFlights
import eu.darken.apl.legs.ui.RecentFlightsLoader
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.WatchLimitReachedException
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.DestinationCreateAircraftWatch
import eu.darken.apl.watch.ui.DestinationWatchDetails
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch

class SearchActionViewModelTest : BaseTest() {

    private val storedWatches = MutableStateFlow<List<Watch>>(emptyList())
    private val watchRepo = mockk<WatchRepo>(relaxed = true) {
        every { watches } returns storedWatches
    }
    private val aircraftCache = MutableStateFlow<Map<String, Aircraft>>(emptyMap())
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true) {
        every { cache } returns aircraftCache
    }
    // Every source of the state combine has to emit, a relaxed mock's flow never does
    private val locationManager2 = mockk<LocationManager2>(relaxed = true) {
        every { state } returns MutableStateFlow<LocationManager2.State>(LocationManager2.State.Waiting)
    }
    private val flightRepo = mockk<FlightRepo>(relaxed = true) {
        every { getByHex(any()) } returns flowOf(null)
    }

    private val access = MutableStateFlow<AccessState?>(null)
    private val legsRepo = mockk<FlightLegsRepo> {
        every { cachedLegs(any()) } returns flowOf(null)
        every { listRefused(any()) } returns flowOf(false)
        coEvery { legs(any()) } returns LegsResult.Ready(
            serverTime = 0L,
            cutoff = 0L,
            revision = "r1",
            legs = emptyList(),
            receivedAtElapsed = 0L,
        )
    }

    private val viewModels = mutableListOf<SearchActionViewModel>()

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 0L
    }

    @AfterEach
    fun teardown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun createViewModel(hex: String = HEX) = SearchActionViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        aircraftRepo = aircraftRepo,
        watchRepo = watchRepo,
        locationManager2 = locationManager2,
        flightRepo = flightRepo,
        serverClock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = 0L
        }),
        webpageTool = mockk(relaxed = true),
        recentFlightsLoaders = RecentFlightsLoader.Factory(
            legsRepo,
            mockk<AccessRepo> { every { state } returns access },
            object : MonotonicClock {
                override fun elapsed(): Long = 0L
            },
        ),
    ).apply {
        init(hex)
        viewModels.add(this)
    }

    private fun watch(hex: String = HEX) = aircraftWatch(id = "id-$hex", hex = hex)

    @Test
    fun `the eye on an unwatched aircraft adds it and names it by its registration first`() = runTest {
        aircraftCache.value = mapOf(HEX to FakeAircraft(hex = HEX, registration = "D-AIUA", callsign = "DLH4AB"))
        coEvery { watchRepo.addAircraft(HEX) } returns WatchRepo.AircraftAdd.Created(watch())
        val viewModel = createViewModel()

        viewModel.onWatchAction()

        coVerify(exactly = 1) { watchRepo.addAircraft(HEX) }
        viewModel.events.first() shouldBe SearchActionEvents.WatchAdded(watchId = "id-$HEX", label = "D-AIUA")
    }

    @Test
    fun `an added aircraft without registration is named by its callsign, without data by its hex`() = runTest {
        aircraftCache.value = mapOf(HEX to FakeAircraft(hex = HEX, registration = null, callsign = "DLH4AB"))
        coEvery { watchRepo.addAircraft(HEX) } returns WatchRepo.AircraftAdd.Created(watch())
        val viewModel = createViewModel()

        viewModel.onWatchAction()
        viewModel.events.first() shouldBe SearchActionEvents.WatchAdded(watchId = "id-$HEX", label = "DLH4AB")

        aircraftCache.value = emptyMap()
        viewModel.onWatchAction()
        viewModel.events.first() shouldBe SearchActionEvents.WatchAdded(watchId = "id-$HEX", label = HEX)
    }

    @Test
    fun `undo deletes exactly the added watch`() = runTest {
        coEvery { watchRepo.addAircraft(HEX) } returns WatchRepo.AircraftAdd.Created(watch())
        val viewModel = createViewModel()
        viewModel.onWatchAction()
        val added = viewModel.events.first() as SearchActionEvents.WatchAdded

        viewModel.undoWatch(added.watchId)

        coVerify(exactly = 1) { watchRepo.delete("id-$HEX") }
        coVerify(exactly = 1) { watchRepo.delete(any()) }
    }

    @Test
    fun `the eye on a watched aircraft opens its watch`() = runTest {
        coEvery { watchRepo.addAircraft(HEX) } returns WatchRepo.AircraftAdd.Existing(watch())
        val viewModel = createViewModel()

        viewModel.onWatchAction()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationWatchDetails(watchId = "id-$HEX"))
    }

    @Test
    fun `the eye at the watch limit says so`() = runTest {
        val error = WatchLimitReachedException(max = 3)
        coEvery { watchRepo.addAircraft(HEX) } throws error
        val viewModel = createViewModel()

        viewModel.onWatchAction()

        viewModel.events.first() shouldBe SearchActionEvents.WatchLimitReached(error)
    }

    @Test
    fun `the add button on an unwatched aircraft opens the create dialog`() = runTest {
        val viewModel = createViewModel()

        viewModel.showWatch()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationCreateAircraftWatch(hex = HEX))
        coVerify(exactly = 0) { watchRepo.addAircraft(any()) }
    }

    @Test
    fun `a filter with the hex and more does not watch the aircraft`() = runTest {
        storedWatches.value = listOf(
            filterWatch(id = "hex-squawk", filter = """{"hex":["$HEX"],"squawk":["7700"]}"""),
            filterWatch(id = "two-hexes", filter = """{"hex":["$HEX","4B1805"]}"""),
        )
        val viewModel = createViewModel()

        viewModel.state.first().watch shouldBe null
        viewModel.showWatch()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationCreateAircraftWatch(hex = HEX))
    }

    @Test
    fun `a watch of the hex alone watches the aircraft`() = runTest {
        val watched = watch()
        storedWatches.value = listOf(
            filterWatch(id = "hex-squawk", filter = """{"hex":["$HEX"],"squawk":["7700"]}"""),
            watched,
        )
        val viewModel = createViewModel(hex = HEX.lowercase())

        viewModel.state.first().watch shouldBe watched
        viewModel.showWatch()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationWatchDetails(watchId = watched.id))
    }

    @Test
    fun `the expanded sheet asks for the aircraft's flights once, the half-open one doesn't`() = runTest {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryLegs } returns true
            every { offersHistoryLegs } returns true
        }
        val viewModel = createViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.recentFlights.collect {} }
        viewModel.onRecentFlightsVisible(false)
        coVerify(exactly = 0) { legsRepo.legs(any()) }

        viewModel.onRecentFlightsVisible(true)

        coVerify(exactly = 1) { legsRepo.legs(any()) }
        coVerify(exactly = 1) { legsRepo.legs(HEX) }
        viewModel.recentFlights.value shouldBe RecentFlightsUiState.Empty
    }

    @Test
    fun `the locked flights row opens the upgrade`() = runTest {
        val viewModel = createViewModel()

        viewModel.upgradeForFlights()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationUpgrade)
    }

    @Test
    fun `all flights opens the aircraft's flights, named by its registration first`() = runTest {
        aircraftCache.value = mapOf(HEX to FakeAircraft(hex = HEX, registration = "D-AIUA", callsign = "DLH4AB"))
        val viewModel = createViewModel()

        viewModel.openAllFlights()

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationAircraftFlights(hex = HEX, label = "D-AIUA"))
    }

    @Test
    fun `all flights of an aircraft without registration is named by its callsign, without data by nothing`() = runTest {
        aircraftCache.value = mapOf(HEX to FakeAircraft(hex = HEX, registration = null, callsign = "DLH4AB"))
        val viewModel = createViewModel()

        viewModel.openAllFlights()
        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationAircraftFlights(hex = HEX, label = "DLH4AB"))

        aircraftCache.value = emptyMap()
        viewModel.openAllFlights()
        viewModel.navEvents.first() shouldBe NavEvent.GoTo(DestinationAircraftFlights(hex = HEX, label = null))
    }

    @Test
    fun `a flight row opens that flight's history on the map, with the revision it was shown from`() = runTest {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryLegs } returns true
            every { offersHistoryLegs } returns true
        }
        val leg = FlightLeg(
            firstAt = 1_000_000L,
            lastAt = 4_600_000L,
            pointCount = 120,
            ongoing = false,
            departure = LegEnd(LegEvidence.OBSERVED, 940_000L, null),
            arrival = LegEnd(LegEvidence.OBSERVED, 4_660_000L, null),
            censoredStart = false,
            provisional = false,
            callsign = "DLH4AB",
        )
        coEvery { legsRepo.legs(HEX) } returns LegsResult.Ready(
            serverTime = 0L,
            cutoff = 0L,
            revision = "r1",
            legs = listOf(leg),
            receivedAtElapsed = 0L,
        )
        val viewModel = createViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.recentFlights.collect {} }
        viewModel.onRecentFlightsVisible(true)
        val shown = viewModel.recentFlights.value as RecentFlightsUiState.Flights
        val target = MapOptions.ReplayLeg.of(shown.hex, shown.revision, shown.legs.single())
        val r1Target = MapOptions.ReplayLeg(
            hex = HEX,
            revision = "r1",
            firstAt = 1_000_000L,
            lastAt = 4_600_000L,
            pointCount = 120,
            departureAt = 940_000L,
        )
        target shouldBe r1Target

        // Asked again before the tap: the row keeps what it was shown from
        val refreshed = leg.copy(firstAt = 1_060_000L, lastAt = 4_700_000L, pointCount = 125)
        coEvery { legsRepo.legs(HEX) } returns LegsResult.Ready(
            serverTime = 0L,
            cutoff = 0L,
            revision = "r2",
            legs = listOf(refreshed),
            receivedAtElapsed = 0L,
        )
        viewModel.retryRecentFlights()
        viewModel.recentFlights.value shouldBe RecentFlightsUiState.Flights(HEX, listOf(refreshed), revision = "r2", hasMore = false)

        viewModel.openFlight(target)

        viewModel.navEvents.first() shouldBe NavEvent.GoTo(
            DestinationMap(mapOptions = MapOptions.focus(HEX).copy(replayLeg = r1Target))
        )
    }

    companion object {
        private const val HEX = "3C6444"
    }
}

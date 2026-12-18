package eu.darken.apl.map.ui

import android.content.Context
import android.location.Location
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.Airport
import eu.darken.apl.airport.core.AirportFlightsOperation
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.airport.core.AirportFlightsResult
import eu.darken.apl.airport.core.AirportRef
import eu.darken.apl.airport.core.AirportRepo
import eu.darken.apl.airport.core.AirportSearch
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.airport.core.airportFlightsFixture
import eu.darken.apl.airport.core.toAirport
import eu.darken.apl.airport.core.toAirportRef
import eu.darken.apl.airport.ui.AirportDetailsDisplay
import eu.darken.apl.airport.ui.AirportDetailsState
import eu.darken.apl.airport.ui.flights.AirportFlightsDisplay
import eu.darken.apl.airport.ui.flights.AirportFlightsUiState
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.MapSidebarData
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.Sighting
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.Selected
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.AirportFlightsRequest
import eu.darken.apl.server.api.AirportSearchResultDto
import eu.darken.apl.server.api.AirportSearchResultDto.Companion.STATUS_ANSWERED
import eu.darken.apl.server.api.AirportSummaryDto
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.watch.core.LocationWatchCreator
import eu.darken.apl.watch.core.WatchLimit
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import eu.darken.apl.watch.ui.DestinationWatchDetails
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.Instant
import kotlin.time.Duration.Companion.seconds
import eu.darken.apl.common.flight.Airport as RouteAirport

class NativeMapViewModelAirportTest : BaseTest() {

    private fun frame(selectedHex: String? = null) = MapAircraftProvider.Frame(
        traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = selectedHex, selected = null,
        selectedDetails = null, selectedMissing = selectedHex, selectedTrail = emptyList(), selectedTrailHead = null,
        tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
    )

    private val providerFrames = MutableStateFlow(frame())
    private val mapRequests = MapRequests()
    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns providerFrames
        every { state } returns MutableStateFlow(null)
    }
    private val storedWatches = MutableStateFlow<List<Watch>>(emptyList())
    private val watchRepo = mockk<WatchRepo>(relaxed = true) {
        every { watches } returns storedWatches
        every { limit } returns flowOf(WatchLimit(count = 0, max = null))
    }
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true) {
        every { cache } returns MutableStateFlow(emptyMap())
        every { cachedByHex(any()) } returns flowOf(null)
    }
    private val access = MutableStateFlow<AccessState?>(null)
    private val accessRepo = mockk<AccessRepo>(relaxed = true) {
        every { state } returns access
    }
    private val creator = mockk<LocationWatchCreator>(relaxed = true) {
        every { isAllowedNow() } returns true
        every { maxRadiusKm } returns flowOf(250)
        coEvery { labelFor(any(), any()) } returns "Aachen, DE"
    }
    private val airportRepo = mockk<AirportRepo>()
    private val flightRepo = mockk<FlightRepo>(relaxed = true)

    private val upgrade = MutableStateFlow<UpgradeRepo.Info>(mockk(relaxed = true))

    /** Airport ids, one per new load. */
    private val newLoads = mutableListOf<String>()
    private val sentLoads = mutableListOf<String>()
    private val cancelledSends = mutableListOf<String>()
    private val airportFlightsRepo = mockk<AirportFlightsRepo> {
        every { pass } returns MutableStateFlow(null)
        every { newLoad(any()) } answers {
            val airportId = firstArg<String>()
            newLoads += airportId
            AirportFlightsOperation(
                kind = AirportFlightsOperation.Kind.Load(airportId),
                request = AirportFlightsRequest(operationId = "load-${newLoads.size}", airportId = airportId),
            )
        }
        coEvery { send(any(), any()) } coAnswers {
            sentLoads += firstArg<AirportFlightsOperation>().operationId
            try {
                awaitCancellation()
            } finally {
                cancelledSends += firstArg<AirportFlightsOperation>().request.airportId!!
            }
        }
    }

    /** Free, so a controller waits for Show flights and nothing loads on its own. */
    private fun settleFree() {
        upgrade.value = mockk(relaxed = true) {
            every { isSettled } returns true
            every { isPro } returns false
        }
    }

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val militaryOnly = MutableStateFlow(false)
    private val militaryOnlySetting = mockk<DataStoreValue<Boolean>> { every { flow } returns militaryOnly }
    private val chosenKinds = MutableStateFlow(emptySet<AircraftKind>())
    private val kindsSetting = mockk<DataStoreValue<Set<AircraftKind>>> { every { flow } returns chosenKinds }

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { labelFields } returns flowOf(MapLabelFields())
        every { isAllTracksEnabled } returns setting(false)
        every { isPredictedPathEnabled } returns setting(false)
        every { isMilitaryHighlightEnabled } returns setting(true)
        every { isWatchHighlightEnabled } returns setting(true)
        every { enabledOverlays } returns setting(emptySet())
        every { isRestoreLastViewEnabled } returns setting(false)
        every { isMilitaryOnlyEnabled } returns militaryOnlySetting
        every { aircraftKinds } returns kindsSetting
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { radarOpacity } returns setting(0.7f)
    }

    private val context = mockk<Context>(relaxed = true) {
        every { resources.getStringArray(any()) } returns arrayOf("tagline")
    }

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 0L
        coEvery { airportRepo.search(any()) } returns nothingFound
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun createViewModel(
        requests: MapRequests = mapRequests,
        dispatcherProvider: TestDispatcherProvider = TestDispatcherProvider(),
    ) = NativeMapViewModel(
        dispatcherProvider = dispatcherProvider,
        context = context,
        sensorManager = mockk(relaxed = true),
        mapSettings = mapSettings,
        webpageTool = mockk(relaxed = true),
        watchRepo = watchRepo,
        aircraftRepo = aircraftRepo,
        flightRepo = flightRepo,
        locationManager2 = mockk(relaxed = true),
        provider = provider,
        accessRepo = accessRepo,
        serverClock = history.serverClock,
        mapRequests = requests,
        locationWatchCreator = creator,
        airportRepo = airportRepo,
        sessionManager = mockk<SessionManager> { every { state } returns MutableStateFlow(SessionState.Unknown) },
        shapesRepo = mockk(relaxed = true),
        upgradeRepo = mockk<UpgradeRepo> {
            every { upgradeInfo } returns upgrade
        },
        compatibility = mockk<AppCompatibility> {
            every { state } returns MutableStateFlow(CompatState.Ok)
        },
        overlayRepo = mockk<OverlayRepo> {
            every { state } returns MutableStateFlow(OverlayState())
        },
        serverEndpoint = mockk(relaxed = true),
        airportFlightsRepo = airportFlightsRepo,
        monotonicClock = object : MonotonicClock {
            override fun elapsed(): Long = 0L
        },
        aircraftSources = history.aircraftSources,
        watchAreaSources = mockk(relaxed = true),
        requestCoordinator = mockk(relaxed = true),
        predictedPathRepo = mockk(relaxed = true),
        recentFlightsLoaders = mockk(relaxed = true),
        flightLegsRepo = mockk(relaxed = true),
        statsLegsLoaders = FakeStatsLegs().factory,
        serverStatusTracker = mockk<ServerStatusTracker> {
            every { status } returns MutableStateFlow(ServerStatus.Ok)
        },
    ).also { createdViewModels += it }

    /** Started with the screen collecting its state, as it shows the map. */
    private fun TestScope.shownViewModel(
        requests: MapRequests = mapRequests,
        dispatcherProvider: TestDispatcherProvider = TestDispatcherProvider(),
    ): NativeMapViewModel =
        createViewModel(requests, dispatcherProvider).also { vm ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
            vm.init()
        }

    private val createdViewModels = mutableListOf<NativeMapViewModel>()

    /** Its own scope on the test's virtual time, so its waits run out; [timedTest] ends it. */
    private fun TestScope.timedViewModel(requests: MapRequests = mapRequests): NativeMapViewModel =
        shownViewModel(requests, TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)))

    // The camera sampling and the flights' ticks never end on their own, the test's end would wait for them
    private fun timedTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            createdViewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private val NativeMapViewModel.selection: Selected?
        get() = state.value.shouldNotBeNull().selection

    private val frankfurt = AirportTarget.Full(
        Airport(
            id = "oa:2212",
            name = "Frankfurt am Main Airport",
            type = "large",
            ident = "EDDF",
            latitude = 50.0333,
            longitude = 8.5706,
            icao = "EDDF",
            iata = "FRA",
        )
    )
    private val munich = AirportTarget.Full(
        Airport(
            id = "oa:2513",
            name = "Munich Airport",
            type = "large",
            ident = "EDDM",
            latitude = 48.3538,
            longitude = 11.7861,
            icao = "EDDM",
            iata = "MUC",
        )
    )
    private val hamburgFromRoute = AirportTarget.Partial(
        AirportRef.create(icao = "EDDH", iata = "HAM", name = "Hamburg Airport", latitude = 53.6304, longitude = 9.98823)!!
    )

    private val hamburgRoute = RouteAirport(
        icaoCode = "EDDH",
        iataCode = "HAM",
        name = "Hamburg Airport",
        countryName = "Germany",
        latitude = 53.6304,
        longitude = 9.98823,
    )
    private val hamburgRouteTarget = AirportTarget.Partial(hamburgRoute.toAirportRef()!!)

    /** As a route without positions knows it. */
    private val hamburgCodeOnly = AirportTarget.Partial(AirportRef.create(icao = "EDDH", iata = "HAM")!!)

    private val hamburgDto = AirportSummaryDto(
        id = "oa:2245",
        name = "Hamburg Helmut Schmidt Airport",
        type = AirportSummaryDto.TYPE_LARGE,
        ident = "EDDH",
        latitude = 53.630402,
        longitude = 9.988228,
        municipality = "Hamburg",
        icao = "EDDH",
        iata = "HAM",
        matchedCode = "EDDH",
        website = "https://www.hamburg-airport.de/",
    )
    private val hamburg = hamburgDto.toAirport()
    private val hamburgFound = AirportSearch.Answered(
        listOf(AirportSearchResultDto(0, STATUS_ANSWERED, listOf(hamburgDto)))
    )
    private val nothingFound = AirportSearch.Answered(
        listOf(AirportSearchResultDto(0, STATUS_ANSWERED, emptyList()))
    )

    private val before = MapOptions.Camera(lat = 48.1, lon = 11.5, zoom = 8.0)

    private fun showAirport(airport: AirportTarget) = MapOptions(
        camera = MapOptions.Camera(lat = airport.latitude!!, lon = airport.longitude!!, zoom = 12.0),
        airport = airport,
    )

    private fun watch(hex: String) = mockk<AircraftWatch>(relaxed = true) {
        every { this@mockk.hex } returns hex
    }

    private fun lastFilter(): MapAircraftProvider.Filter {
        val filters = mutableListOf<MapAircraftProvider.Filter>()
        verify { provider.setFilter(capture(filters)) }
        return filters.last()
    }

    private fun TestScope.navEventsOf(vm: NativeMapViewModel): List<NavEvent> {
        val events = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navEvents.toList(events) }
        return events
    }

    private fun TestScope.camerasOf(vm: NativeMapViewModel): List<MapOptions.Camera> {
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return object : AbstractList<MapOptions.Camera>() {
            private val moves get() = events.filterIsInstance<NativeMapEvents.MoveCamera>().map { it.camera }
            override val size: Int get() = moves.size
            override fun get(index: Int) = moves[index]
        }
    }

    private fun pinCalls(): List<List<String>> {
        val pins = mutableListOf<List<String>>()
        verify(atLeast = 0) { provider.pin(capture(pins)) }
        return pins
    }

    private val history = HistoryTracksFixture(accessRepo, now = System.currentTimeMillis())

    private fun withHistory(hex: String) {
        access.value = history.offering()
        history.server.fly(hex, history.now - 2 * 3_600_000)
    }

    /** With the screen collecting its state, which runs a history's opening, and the history shown. */
    private fun TestScope.historyViewModel(): NativeMapViewModel = createViewModel().also { vm ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        vm.init()
    }

    // Requests

    @Test
    fun `a plain start selects no airport`() = runTest {
        val viewModel = shownViewModel()

        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
        verify(exactly = 0) { provider.select(any()) }
    }

    @Test
    fun `an airport asked for when the map opens is selected there`() = runTest {
        mapRequests.publish(showAirport(frankfurt))

        val viewModel = shownViewModel()

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
        viewModel.airportSheet.value.shouldNotBeNull().best shouldBe frankfurt
        viewModel.initialCamera.value shouldBe MapOptions.Camera(lat = 50.0333, lon = 8.5706, zoom = 12.0)
    }

    @Test
    fun `an airport asked for while the map runs is selected there`() = runTest {
        val viewModel = shownViewModel()

        mapRequests.publish(showAirport(frankfurt))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
        viewModel.initialCamera.value shouldBe MapOptions.Camera(lat = 50.0333, lon = 8.5706, zoom = 12.0)
    }

    @Test
    fun `an airport in a request wins over the aircraft it names`() = runTest {
        val viewModel = shownViewModel()

        mapRequests.publish(showAirport(frankfurt).copy(filter = MapOptions.Filter(selected = setOf("3C65A3"))))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
        verify(exactly = 0) { provider.select("3C65A3") }
    }

    @Test
    fun `the next airport replaces the selected one`() = runTest {
        val viewModel = shownViewModel()
        mapRequests.publish(showAirport(frankfurt))

        mapRequests.publish(showAirport(munich))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe munich
    }

    @Test
    fun `a request without an airport ends its selection`() = runTest {
        mapRequests.publish(showAirport(frankfurt))
        val viewModel = shownViewModel()

        mapRequests.publish(MapOptions.focus("CCCCCC"))

        viewModel.selection shouldBe Selected.Aircraft("CCCCCC")
        viewModel.airportSheet.value.shouldBeNull()

        mapRequests.publish(showAirport(frankfurt))
        mapRequests.publish(MapOptions(camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)))

        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `an airport the map opens for clears the list's search and watched filter`() = runTest {
        storedWatches.value = listOf(watch("AAAAAA"))
        val viewModel = createViewModel()
        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()
        mapRequests.publish(showAirport(frankfurt))

        viewModel.init()

        viewModel.listControls.value shouldBe MapSidebarData.Controls()
        lastFilter().query shouldBe ""
        lastFilter().watches shouldBe null
    }

    @Test
    fun `an airport asked for while the map runs clears the list's search and watched filter, not its sort`() = runTest {
        storedWatches.value = listOf(watch("AAAAAA"))
        val viewModel = createViewModel().apply { init() }
        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()
        viewModel.setListSort(MapSidebarData.SortField.ALTITUDE)

        mapRequests.publish(showAirport(frankfurt))

        viewModel.listControls.value shouldBe MapSidebarData.Controls(sort = MapSidebarData.SortField.ALTITUDE)
        lastFilter().query shouldBe ""
        lastFilter().watches shouldBe null
    }

    @Test
    fun `an airport keeps military-only and the chosen kinds`() = runTest {
        militaryOnly.value = true
        chosenKinds.value = setOf(AircraftKind.HELICOPTER)
        mapRequests.publish(showAirport(frankfurt))
        val viewModel = shownViewModel()

        mapRequests.publish(showAirport(munich))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe munich
        coVerify(exactly = 0) { militaryOnlySetting.update(any()) }
        coVerify(exactly = 0) { kindsSetting.update(any()) }
        coVerify(exactly = 0) { mapSettings.toggleAircraftKind(any()) }
        coVerify(exactly = 0) { mapSettings.showAllAircraftKinds() }
        lastFilter().militaryOnly shouldBe true
        lastFilter().kinds shouldBe setOf(AircraftKind.HELICOPTER)
    }

    @Test
    fun `an airport replaces the selection, keeps the pins and ends isolating them`() = runTest {
        val viewModel = shownViewModel()
        mapRequests.publish(MapOptions.focus(listOf("AAAAAA", "BBBBBB")))
        viewModel.onAircraftTapped("CCCCCC")
        lastFilter().isolated shouldBe setOf("AAAAAA", "BBBBBB", "CCCCCC")

        mapRequests.publish(showAirport(frankfurt))

        verifyOrder {
            provider.pin(listOf("AAAAAA", "BBBBBB"))
            provider.select("CCCCCC")
            provider.select(null)
        }
        pinCalls() shouldBe listOf(listOf("AAAAAA", "BBBBBB"))
        viewModel.state.value.shouldNotBeNull().pinned shouldBe listOf("AAAAAA", "BBBBBB")
        viewModel.state.value.shouldNotBeNull().toggles.isolate shouldBe false
        lastFilter().isolated shouldBe null
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
    }

    /** With AAAAAA pinned by a long-press and isolated, [request] keeps the pin and ends isolation. */
    private fun TestScope.shouldKeepPinAndEndIsolation(request: MapOptions): NativeMapViewModel {
        val viewModel = shownViewModel()
        viewModel.onSidebarAircraftLongClicked("AAAAAA")
        viewModel.toggleIsolate()
        lastFilter().isolated shouldBe setOf("AAAAAA")

        mapRequests.publish(request)

        viewModel.state.value.shouldNotBeNull().pinned shouldBe listOf("AAAAAA")
        viewModel.state.value.shouldNotBeNull().toggles.isolate shouldBe false
        pinCalls() shouldBe listOf(listOf("AAAAAA"))
        lastFilter().isolated shouldBe null
        return viewModel
    }

    @Test
    fun `an airport keeps long-pressed pins and ends isolating them`() = runTest {
        val viewModel = shouldKeepPinAndEndIsolation(showAirport(frankfurt))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
    }

    @Test
    fun `a place without an airport keeps long-pressed pins and ends isolating them`() = runTest {
        val viewModel = shouldKeepPinAndEndIsolation(MapOptions(camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)))

        viewModel.selection.shouldBeNull()
    }

    @Test
    fun `an airport that also names aircraft to pin neither pins nor fits them`() = runTest {
        every { aircraftRepo.cache } returns MutableStateFlow(
            listOf("BBBBBB" to (50.0 to 8.0), "CCCCCC" to (52.0 to 9.0)).associate { (hex, at) ->
                hex to FakeAircraft(
                    hex = hex,
                    location = mockk<Location> {
                        every { latitude } returns at.first
                        every { longitude } returns at.second
                    },
                )
            }
        )
        val viewModel = shownViewModel()
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.toList(events) }
        viewModel.onSidebarAircraftLongClicked("AAAAAA")
        val request = showAirport(frankfurt).copy(filter = MapOptions.Filter(filtered = setOf("BBBBBB", "CCCCCC")))

        mapRequests.publish(request)

        viewModel.state.value.shouldNotBeNull().pinned shouldBe listOf("AAAAAA")
        pinCalls() shouldBe listOf(listOf("AAAAAA"))
        events.filterIsInstance<NativeMapEvents.FitBounds>() shouldBe emptyList()
        events.filterIsInstance<NativeMapEvents.MoveCamera>().map { it.camera } shouldBe listOf(request.camera)
        events.filterIsInstance<NativeMapEvents.PinnedTruncated>() shouldBe emptyList()
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
    }

    @Test
    fun `an airport ends an open history`() = runTest {
        withHistory("3C65A3")
        val viewModel = historyViewModel()
        viewModel.onAircraftTapped("3C65A3")
        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull()

        mapRequests.publish(showAirport(frankfurt))

        viewModel.historyView.value.shouldBeNull()
        verify { provider.select(null) }
        viewModel.airportSheet.value.shouldNotBeNull().target shouldBe frankfurt
    }

    @Test
    fun `an airport closes an open area editor`() = runTest {
        val viewModel = createViewModel().apply { init() }
        viewModel.onMapLongPressed(50.77, 6.08)
        viewModel.areaDraft.value.shouldNotBeNull()

        mapRequests.publish(showAirport(frankfurt))

        viewModel.areaDraft.value.shouldBeNull()
        viewModel.airportSheet.value.shouldNotBeNull().target shouldBe frankfurt
    }

    // Taps

    @Test
    fun `tapping a map airport selects it in the map's sheet`() = runTest {
        val viewModel = shownViewModel()
        val events = navEventsOf(viewModel)

        viewModel.onAirportTapped(frankfurt)

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
        viewModel.airportSheet.value shouldBe AirportDetailsState.of(frankfurt)
        events shouldBe emptyList()
    }

    @Test
    fun `tapping an aircraft after an airport selects the aircraft`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.onAircraftTapped("3C65A3")

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `clicking an aircraft in the list after an airport selects the aircraft`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.onSidebarAircraftClicked("3C65A3", docked = true)

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `tapping an airport after an aircraft selects the airport`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAircraftTapped("3C65A3")
        viewModel.toggleFollow()

        viewModel.onAirportTapped(frankfurt)

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
        viewModel.state.value.shouldNotBeNull().apply {
            selectedHex.shouldBeNull()
            toggles.follow shouldBe false
        }
        verifyOrder {
            provider.select("3C65A3")
            provider.select(null)
        }
    }

    @Test
    fun `a switch between aircraft and airport never shows nothing selected`() = runTest {
        val viewModel = createViewModel()
        val seen = mutableListOf<Selected?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.state.collect { seen += it?.selection }
        }
        viewModel.init()
        viewModel.onAircraftTapped("3C65A3")

        viewModel.onAirportTapped(frankfurt)
        viewModel.onAircraftTapped("4B1814")

        seen.dropWhile { it == null }.distinct().map { (it as? Selected.Airport)?.target ?: it } shouldBe listOf(
            Selected.Aircraft("3C65A3"),
            frankfurt,
            Selected.Aircraft("4B1814"),
        )
    }

    @Test
    fun `tapping the empty map ends the airport selection`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.onMapTapped()

        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `tapping the empty map ends the airport selection while pinning too`() = runTest {
        val viewModel = shownViewModel()
        viewModel.toggleMultiSelect()
        viewModel.onAircraftTapped("AAAAAA")
        viewModel.onAirportTapped(frankfurt)

        viewModel.onMapTapped()

        viewModel.selection.shouldBeNull()
        pinCalls().last() shouldBe listOf("AAAAAA")
    }

    @Test
    fun `tapping an airport while pinning keeps the pins`() = runTest {
        val viewModel = shownViewModel()
        viewModel.toggleMultiSelect()
        viewModel.onAircraftTapped("AAAAAA")
        val pinsBefore = pinCalls()
        pinsBefore.last() shouldBe listOf("AAAAAA")

        viewModel.onAirportTapped(hamburgFromRoute)

        pinCalls() shouldBe pinsBefore
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgFromRoute
    }

    @Test
    fun `tapping an aircraft while pinning pins it and keeps the airport`() = runTest {
        val viewModel = shownViewModel()
        viewModel.toggleMultiSelect()
        viewModel.onAirportTapped(frankfurt)

        viewModel.onAircraftTapped("AAAAAA")

        pinCalls().last() shouldBe listOf("AAAAAA")
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
    }

    @Test
    fun `tapping an airport while the area editor is open does nothing`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onMapLongPressed(50.77, 6.08)
        viewModel.areaDraft.value.shouldNotBeNull()

        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.selection.shouldBeNull()
        viewModel.areaDraft.value.shouldNotBeNull()
    }

    @Test
    fun `opening the area editor ends the airport selection`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.onMapLongPressed(50.77, 6.08)

        viewModel.areaDraft.value.shouldNotBeNull()
        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `resetting the map ends the airport selection`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.reset()

        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
    }

    @Test
    fun `tapping an airport during a history does nothing`() = runTest {
        withHistory("3C65A3")
        val viewModel = historyViewModel()
        viewModel.onAircraftTapped("3C65A3")
        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull()

        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.airportSheet.value.shouldBeNull()
        viewModel.historyView.value.shouldNotBeNull()
    }

    @Test
    fun `tapping a watch zone opens that watch and keeps the selection`() = runTest {
        val viewModel = shownViewModel()
        val events = navEventsOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")

        viewModel.onWatchZoneTapped("l1")

        events shouldBe listOf(NavEvent.GoTo(DestinationWatchDetails(watchId = "l1")))
        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
    }

    @Test
    fun `tapping a watch zone keeps a selected airport`() = runTest {
        val viewModel = shownViewModel()
        val events = navEventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)

        viewModel.onWatchZoneTapped("l1")

        events shouldBe listOf(NavEvent.GoTo(DestinationWatchDetails(watchId = "l1")))
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe frankfurt
    }

    @Test
    fun `tapping a watch zone while the area editor is open does nothing`() = runTest {
        val viewModel = shownViewModel()
        val events = navEventsOf(viewModel)
        viewModel.onMapLongPressed(50.77, 6.08)
        viewModel.areaDraft.value.shouldNotBeNull()

        viewModel.onWatchZoneTapped("l1")

        events shouldBe emptyList()
        viewModel.areaDraft.value.shouldNotBeNull()
    }

    @Test
    fun `tapping a watch zone during a history does nothing`() = runTest {
        withHistory("3C65A3")
        val viewModel = historyViewModel()
        val events = navEventsOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")
        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull()

        viewModel.onWatchZoneTapped("l1")

        events.filterIsInstance<NavEvent.GoTo>().filter { it.destination is DestinationWatchDetails } shouldBe emptyList()
        viewModel.historyView.value.shouldNotBeNull()
    }

    @Test
    fun `an open history shows no height above the route's airport`() = runTest {
        withHistory("3C65A3")
        val munichRoute = RouteAirport(
            icaoCode = "EDDM",
            iataCode = "MUC",
            name = "Munich Airport",
            countryName = "Germany",
            latitude = 48.3538,
            longitude = 11.7861,
            elevationFt = 1_487,
        )
        every { flightRepo.getByHex("3C65A3") } returns flowOf(
            FlightRoute(callsign = "DLH2AB", origin = hamburgRoute, destination = munichRoute, seenAt = Instant.now())
        )
        val viewModel = historyViewModel()
        val shown = mutableListOf<NativeMapViewModel.RouteDisplay?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.routeDisplay.toList(shown) }
        viewModel.onAircraftTapped("3C65A3")
        // About 2 nm north of Munich on its final approach, seen just now
        providerFrames.value = frame(selectedHex = "3C65A3").copy(
            selectedDetails = FakeAircraft(
                hex = "3C65A3",
                callsign = "DLH2AB",
                altitudeFt = 2_600,
                onGround = false,
                location = mockk<Location> {
                    every { latitude } returns 48.3871
                    every { longitude } returns 11.7861
                },
                positionSeenAt = Instant.now(),
            ),
            selectedMissing = null,
        )
        shown.last().shouldBeInstanceOf<NativeMapViewModel.RouteDisplay.Result>()
            .heightAboveAirport.shouldNotBeNull().heightFt shouldBe 1_113

        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull()

        (shown.last() as? NativeMapViewModel.RouteDisplay.Result)?.heightAboveAirport.shouldBeNull()
    }

    @Test
    fun `deselecting ends the airport selection`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)

        viewModel.deselect()

        viewModel.selection.shouldBeNull()
        viewModel.airportSheet.value.shouldBeNull()
    }

    // The route's airport and back

    @Test
    fun `a route's airport is selected and the map moves to it`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")

        viewModel.showAirport(hamburgRoute, before)

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgRouteTarget
        cameras shouldBe listOf(MapOptions.Camera(lat = 53.6304, lon = 9.98823, zoom = 12.0))
    }

    @Test
    fun `back from a route's airport returns to the aircraft where the map was`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")
        viewModel.showAirport(hamburgRoute, before)

        viewModel.onBack()

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.airportSheet.value.shouldBeNull()
        cameras.last() shouldBe before
        viewModel.state.value.shouldNotBeNull().toggles.follow shouldBe false
    }

    @Test
    fun `without the map's camera back returns to where the map last reported`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        val reported = MapOptions.Camera(lat = 47.0, lon = 10.0, zoom = 7.0)
        viewModel.onCameraIdle(mockk(relaxed = true), reported)
        viewModel.onAircraftTapped("3C65A3")
        viewModel.showAirport(hamburgRoute, currentCamera = null)

        viewModel.onBack()

        cameras.last() shouldBe reported
    }

    @Test
    fun `back from a route's airport follows the aircraft again`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")
        providerFrames.value = frame(selectedHex = "3C65A3")
        viewModel.toggleFollow()
        viewModel.showAirport(hamburgRoute, before)
        viewModel.state.value.shouldNotBeNull().toggles.follow shouldBe false

        viewModel.onBack()

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.state.value.shouldNotBeNull().toggles.follow shouldBe true
        cameras shouldBe listOf(MapOptions.Camera(lat = 53.6304, lon = 9.98823, zoom = 12.0))
    }

    @Test
    fun `back returns only once`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAircraftTapped("3C65A3")
        viewModel.showAirport(hamburgRoute, before)
        viewModel.onBack()

        viewModel.onBack()

        viewModel.selection.shouldBeNull()
    }

    @Test
    fun `back to an aircraft that left the live data keeps its last details`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAircraftTapped("3C65A3")
        providerFrames.value = frame(selectedHex = "3C65A3").copy(
            selectedDetails = FakeAircraft(hex = "3C65A3", callsign = "DLH4AB"),
            selectedMissing = null,
        )
        viewModel.state.value!!.details!!.apply {
            callsign shouldBe "DLH4AB"
            isPartial shouldBe false
        }

        viewModel.showAirport(hamburgRoute, before)
        // The airport deselects the aircraft in the provider
        providerFrames.value = frame(selectedHex = null)

        viewModel.onBack()
        // Reselected, the provider starts over and the aircraft is no longer in the answers
        providerFrames.value = frame(selectedHex = "3C65A3")
        advanceUntilIdle()

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.state.value!!.details!!.apply {
            callsign shouldBe "DLH4AB"
            isPartial shouldBe false
        }
    }

    @Test
    fun `selecting again after going back forgets the aircraft's last details`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAircraftTapped("3C65A3")
        providerFrames.value = frame(selectedHex = "3C65A3").copy(
            selectedDetails = FakeAircraft(hex = "3C65A3", callsign = "DLH4AB"),
            selectedMissing = null,
        )
        viewModel.showAirport(hamburgRoute, before)
        providerFrames.value = frame(selectedHex = null)
        viewModel.onBack()
        providerFrames.value = frame(selectedHex = "3C65A3")

        viewModel.onAircraftTapped("4B1814")
        providerFrames.value = frame(selectedHex = "4B1814")
        viewModel.onAircraftTapped("3C65A3")
        providerFrames.value = frame(selectedHex = "3C65A3")
        advanceUntilIdle()

        viewModel.selection shouldBe Selected.Aircraft("3C65A3")
        viewModel.state.value!!.details!!.apply {
            callsign.shouldBeNull()
            isPartial shouldBe true
        }
    }

    @Test
    fun `back from an airport tapped on the map ends the selection`() = runTest {
        val viewModel = shownViewModel()
        viewModel.onAircraftTapped("3C65A3")
        viewModel.onAirportTapped(frankfurt)

        viewModel.onBack()

        viewModel.selection.shouldBeNull()
    }

    @Test
    fun `any other selection forgets where back returns to`() = runTest {
        val changes: List<(NativeMapViewModel, MapRequests) -> Unit> = listOf(
            { vm, _ -> vm.onAirportTapped(frankfurt) },
            { vm, _ -> vm.onAircraftTapped("4B1814") },
            { vm, _ -> vm.onSidebarAircraftClicked("4B1814", docked = true) },
            { _, requests -> requests.publish(showAirport(munich)) },
            { vm, _ ->
                vm.onMapLongPressed(50.77, 6.08)
                vm.cancelAreaDraft()
            },
            { vm, _ -> vm.reset() },
            { vm, _ -> vm.deselect() },
            { vm, _ -> vm.onMapTapped() },
        )
        changes.forEach { change ->
            // Its own requests, the view models before it still take theirs
            val requests = MapRequests()
            val viewModel = shownViewModel(requests)
            viewModel.onAircraftTapped("3C65A3")
            viewModel.showAirport(hamburgRoute, before)
            change(viewModel, requests)
            viewModel.onAirportTapped(hamburgFromRoute)

            viewModel.onBack()

            viewModel.selection.shouldBeNull()
        }
    }

    @Test
    fun `a route's airport without a position is selected without moving the map`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAircraftTapped("3C65A3")

        viewModel.showAirport(hamburgRoute.copy(latitude = null, longitude = null), before)

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe
            AirportTarget.Partial(AirportRef.create(icao = "EDDH", iata = "HAM", name = "Hamburg Airport", countryName = "Germany")!!)
        cameras shouldBe emptyList()
    }

    // Centering

    @Test
    fun `centering moves the map to the selected airport`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAirportTapped(frankfurt)

        viewModel.centerOnAirport()

        cameras shouldBe listOf(MapOptions.Camera(lat = 50.0333, lon = 8.5706, zoom = 11.0))
    }

    @Test
    fun `centering a partial airport uses the airport the lookup found`() = runTest {
        coEvery { airportRepo.search(any()) } returns hamburgFound
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.centerOnAirport()

        cameras shouldBe listOf(MapOptions.Camera(lat = 53.630402, lon = 9.988228, zoom = 11.0))
    }

    @Test
    fun `centering a partial airport nothing was found for uses its own position`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.centerOnAirport()

        cameras shouldBe listOf(MapOptions.Camera(lat = 53.6304, lon = 9.98823, zoom = 12.0))
    }

    @Test
    fun `centering an airport without a position does nothing`() = runTest {
        val viewModel = shownViewModel()
        val cameras = camerasOf(viewModel)
        viewModel.onAirportTapped(hamburgCodeOnly)

        viewModel.centerOnAirport()

        cameras shouldBe emptyList()
    }

    // The lookup

    @Test
    fun `a partial airport is looked up once and fills in the sheet`() = runTest {
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(any()) } coAnswers { answer.await() }
        val viewModel = shownViewModel()

        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.airportSheet.value.shouldNotBeNull().apply {
            lookingUp shouldBe true
            display shouldBe AirportDetailsDisplay.from(hamburgFromRoute)
        }

        answer.complete(hamburgFound)

        viewModel.airportSheet.value.shouldNotBeNull().apply {
            lookingUp shouldBe false
            resolved shouldBe hamburg
            display shouldBe AirportDetailsDisplay.from(hamburgFromRoute, hamburg)
        }
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgFromRoute
        coVerify(exactly = 1) { airportRepo.search(listOf("EDDH")) }
    }

    @Test
    fun `a full airport is never looked up`() = runTest {
        val viewModel = shownViewModel()

        viewModel.onAirportTapped(frankfurt)

        coVerify(exactly = 0) { airportRepo.search(any()) }
    }

    @Test
    fun `a lookup finishing after another airport was selected leaves that airport's sheet`() = runTest {
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(listOf("EDDH")) } coAnswers { answer.await() }
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.onAirportTapped(frankfurt)
        answer.complete(hamburgFound)

        viewModel.airportSheet.value.shouldNotBeNull().apply {
            target shouldBe frankfurt
            resolved.shouldBeNull()
        }
    }

    @Test
    fun `deselecting during the lookup leaves nothing selected`() = runTest {
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(any()) } coAnswers { answer.await() }
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.deselect()
        answer.complete(hamburgFound)

        viewModel.airportSheet.value.shouldBeNull()
        viewModel.selection.shouldBeNull()
    }

    @Test
    fun `a failed lookup keeps what the airport itself knows`() = runTest {
        coEvery { airportRepo.search(any()) } throws IllegalStateException("boom")
        val viewModel = shownViewModel()
        val errors = mutableListOf<Throwable>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.errorEvents.toList(errors) }

        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.airportSheet.value.shouldNotBeNull().apply {
            lookingUp shouldBe false
            resolved.shouldBeNull()
            display shouldBe AirportDetailsDisplay.from(hamburgFromRoute)
        }
        errors shouldBe emptyList()
    }

    @Test
    fun `the screen stopping and starting does not look up again`() = runTest {
        coEvery { airportRepo.search(any()) } returns hamburgFound
        val viewModel = createViewModel().apply { init() }
        val first = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.airportSheet.collect {} }
        viewModel.onAirportTapped(hamburgFromRoute)

        first.cancel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.airportSheet.collect {} }

        viewModel.airportSheet.value.shouldNotBeNull().resolved shouldBe hamburg
        coVerify(exactly = 1) { airportRepo.search(any()) }
    }

    @Test
    fun `tapping the selected airport again keeps its sheet`() = runTest {
        coEvery { airportRepo.search(any()) } returns hamburgFound
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.onAirportTapped(AirportTarget.Full(hamburg))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgFromRoute
        coVerify(exactly = 1) { airportRepo.search(any()) }
    }

    @Test
    fun `a route's airport without a position is drawn once the lookup found it`() = runTest {
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(any()) } coAnswers { answer.await() }
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(hamburgCodeOnly)

        viewModel.airportSheet.value.shouldNotBeNull().best shouldBe hamburgCodeOnly

        answer.complete(hamburgFound)

        viewModel.airportSheet.value.shouldNotBeNull().best shouldBe AirportTarget.Full(hamburg)
        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgCodeOnly
    }

    @Test
    fun `the same partial airport requested again finishes its lookup`() = runTest {
        coEvery { airportRepo.search(any()) } returns hamburgFound
        val viewModel = shownViewModel()
        mapRequests.publish(showAirport(hamburgFromRoute))
        viewModel.airportSheet.value.shouldNotBeNull().apply {
            lookingUp shouldBe false
            resolved shouldBe hamburg
        }

        mapRequests.publish(showAirport(hamburgFromRoute))

        viewModel.selection.shouldBeInstanceOf<Selected.Airport>().target shouldBe hamburgFromRoute
        coVerify(exactly = 2) { airportRepo.search(listOf("EDDH")) }
        viewModel.airportSheet.value.shouldNotBeNull().apply {
            lookingUp shouldBe false
            resolved shouldBe hamburg
        }
    }

    // Flights

    @Test
    fun `a selected airport gets its flights section`() = runTest {
        settleFree()
        val viewModel = shownViewModel()
        viewModel.airportFlights.value.shouldBeNull()

        viewModel.onAirportTapped(frankfurt)

        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready
        viewModel.showAirportFlights()
        newLoads shouldBe listOf("oa:2212")
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading
    }

    @Test
    fun `the next airport closes the previous one's flights and gets its own`() = runTest {
        settleFree()
        val viewModel = shownViewModel()
        viewModel.setAirportFlightsVisible(true)
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()
        sentLoads shouldBe listOf("load-1")

        viewModel.onAirportTapped(munich)

        cancelledSends shouldBe listOf("oa:2212")
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready
        viewModel.showAirportFlights()
        newLoads shouldBe listOf("oa:2212", "oa:2513")
        // Still visible, so the new airport's load goes out right away
        sentLoads shouldBe listOf("load-1", "load-2")
        viewModel.setAirportFlightsVisible(false)
    }

    @Test
    fun `an airport selected again starts its flights over`() = runTest {
        settleFree()
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading

        viewModel.onAirportTapped(munich)
        viewModel.onAirportTapped(frankfurt)
        viewModel.setAirportFlightsVisible(true)

        // The first selection's load, still waiting for the sheet to show, is not sent
        sentLoads shouldBe emptyList()
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready
        viewModel.showAirportFlights()
        newLoads shouldBe listOf("oa:2212", "oa:2212")
        sentLoads shouldBe listOf("load-2")
        viewModel.setAirportFlightsVisible(false)
    }

    @Test
    fun `ending the airport selection drops its flights`() = runTest {
        settleFree()
        val viewModel = shownViewModel()
        viewModel.setAirportFlightsVisible(true)
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()

        viewModel.onMapTapped()

        viewModel.airportFlights.value.shouldBeNull()
        cancelledSends shouldBe listOf("oa:2212")
        viewModel.setAirportFlightsVisible(false)
    }

    @Test
    fun `a request without an airport or aircraft drops the airport's flights`() = runTest {
        settleFree()
        mapRequests.publish(showAirport(frankfurt))
        val viewModel = shownViewModel()
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready

        mapRequests.publish(MapOptions(camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)))

        viewModel.airportFlights.value.shouldBeNull()
    }

    @Test
    fun `a tapped airport gets its flights once the lookup finds its id`() = runTest {
        settleFree()
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(any()) } coAnswers { answer.await() }
        val viewModel = shownViewModel()

        viewModel.onAirportTapped(hamburgFromRoute)
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Resolving

        answer.complete(hamburgFound)

        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready
        viewModel.showAirportFlights()
        newLoads shouldBe listOf("oa:2245")
    }

    @Test
    fun `a tapped airport the lookup does not find has no flight list`() = runTest {
        settleFree()
        val viewModel = shownViewModel()

        viewModel.onAirportTapped(hamburgFromRoute)

        viewModel.airportFlights.value shouldBe AirportFlightsUiState.NoList
        verify(exactly = 0) { airportFlightsRepo.newLoad(any()) }
    }

    @Test
    fun `a lookup confirming the id the airport came with keeps its flights`() = runTest {
        settleFree()
        val answer = CompletableDeferred<AirportSearch>()
        coEvery { airportRepo.search(any()) } coAnswers { answer.await() }
        val hamburgWithId = AirportTarget.Partial(
            AirportRef.create(icao = "EDDH", iata = "HAM", name = "Hamburg Airport", id = "oa:2245")!!
        )
        val viewModel = shownViewModel()
        viewModel.onAirportTapped(hamburgWithId)
        viewModel.showAirportFlights()
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading

        answer.complete(hamburgFound)

        viewModel.airportSheet.value.shouldNotBeNull().resolved shouldBe hamburg
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading
        newLoads shouldBe listOf("oa:2245")
    }

    @Test
    fun `choosing a section of the airport's flights shows it`() = runTest {
        settleFree()
        coEvery { airportFlightsRepo.send(any(), any()) } coAnswers {
            val op = firstArg<AirportFlightsOperation>()
            AirportFlightsResult.Answered(airportFlightsFixture("answered-load.json").copy(operationId = op.operationId))
        }
        val viewModel = shownViewModel()
        viewModel.setAirportFlightsVisible(true)
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()
        viewModel.airportFlights.value.shouldBeInstanceOf<AirportFlightsUiState.Loaded>().selected shouldBe
            AirportFlightsDisplay.SectionKind.ARRIVALS

        viewModel.selectAirportFlightsSection(AirportFlightsDisplay.SectionKind.DEPARTURES)

        viewModel.airportFlights.value.shouldBeInstanceOf<AirportFlightsUiState.Loaded>().selected shouldBe
            AirportFlightsDisplay.SectionKind.DEPARTURES
        viewModel.setAirportFlightsVisible(false)
    }

    // An aircraft from the airport's flights and back

    private fun TestScope.eventsOf(vm: NativeMapViewModel): List<NativeMapEvents> {
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return events
    }

    private fun List<NativeMapEvents>.cameras() = filterIsInstance<NativeMapEvents.MoveCamera>().map { it.camera }

    private val NativeMapViewModel.following: Boolean
        get() = state.value.shouldNotBeNull().toggles.follow

    private fun cachedAt(hex: String, lat: Double, lon: Double, observedAt: Long) {
        every { aircraftRepo.cache } returns MutableStateFlow(
            mapOf(
                hex to FakeAircraft(
                    hex = hex,
                    location = mockk<Location> {
                        every { latitude } returns lat
                        every { longitude } returns lon
                    },
                    positionSeenAt = Instant.ofEpochMilli(observedAt),
                )
            )
        )
    }

    private fun plane(hex: String) = MapPlane(
        hex = hex,
        latitude = 50.3,
        longitude = 8.9,
        trackDegrees = null,
        altitudeFt = 30_000,
        groundSpeedKnots = 450,
        onGround = false,
        callsign = null,
        squawk = null,
        aircraftType = null,
        category = null,
        military = false,
        opacity = 1f,
    )

    /** Selected anew, the provider has no answer for it yet. */
    private fun unanswered(hex: String) = frame(selectedHex = hex).copy(selectedMissing = null)

    private val listPosition = SheetListPosition(index = 7, offset = 120)

    @Test
    fun `an aircraft opened from the airport's flights is selected, followed and lowered to the peek`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)

        viewModel.openFlightAircraft("3c6444", before, listPosition)

        val selected = viewModel.selection.shouldBeInstanceOf<Selected.Aircraft>()
        selected shouldBe Selected.Aircraft("3C6444")
        viewModel.following shouldBe true
        viewModel.airportFlights.value.shouldBeNull()
        events.filterIsInstance<NativeMapEvents.PeekSheet>().single().selection shouldBeSameInstanceAs selected
        events.cameras() shouldBe emptyList()
    }

    @Test
    fun `an aircraft opened from the airport's flights waits for the server before going where it was last seen`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", before, listPosition)

        providerFrames.value = unanswered("3C6444")
        advanceTimeBy(2.seconds)

        events.cameras() shouldBe emptyList()

        providerFrames.value = frame(selectedHex = "3C6444").copy(
            selectedLastSeen = Sighting(50.2, 8.7, SEEN_AT + 60_000, 90f),
        )
        advanceTimeBy(20.seconds)

        events.cameras() shouldBe listOf(MapOptions.Camera(lat = 50.2, lon = 8.7, zoom = 9.0))
        val selected = viewModel.selection.shouldBeInstanceOf<Selected.Aircraft>()
        events.filterIsInstance<NativeMapEvents.MoveCamera>().single().followJumpOf shouldBeSameInstanceAs selected
        viewModel.following shouldBe true
    }

    @Test
    fun `a follow jump stays current until the aircraft is no longer followed`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val changes: List<(NativeMapViewModel) -> Unit> = listOf(
            { it.deselect() },
            { it.onAircraftTapped("4B1814") },
            { it.toggleFollow() },
        )
        changes.forEach { change ->
            val viewModel = timedViewModel(MapRequests())
            val events = eventsOf(viewModel)
            viewModel.onAirportTapped(frankfurt)
            viewModel.openFlightAircraft("3C6444", before, listPosition)
            providerFrames.value = frame(selectedHex = "3C6444").copy(
                selectedLastSeen = Sighting(50.2, 8.7, SEEN_AT + 60_000, 90f),
            )
            advanceTimeBy(20.seconds)
            val jump = events.filterIsInstance<NativeMapEvents.MoveCamera>().single().followJumpOf.shouldNotBeNull()

            viewModel.isFollowJumpCurrent(jump) shouldBe true

            change(viewModel)

            viewModel.isFollowJumpCurrent(jump) shouldBe false
            providerFrames.value = frame()
        }
    }

    @Test
    fun `an aircraft the server misses goes to its cached position when that is newer`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT + 60_000)
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", before, listPosition)

        providerFrames.value = frame(selectedHex = "3C6444").copy(selectedLastSeen = Sighting(50.2, 8.7, SEEN_AT))

        events.cameras() shouldBe listOf(MapOptions.Camera(lat = 50.1, lon = 8.6, zoom = 9.0))
    }

    @Test
    fun `an aircraft opened from the airport's flights that is drawn is left to following`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onCameraIdle(mockk(relaxed = true), MapOptions.Camera(lat = 50.0, lon = 8.6, zoom = 10.0))
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", before, listPosition)

        providerFrames.value = frame(selectedHex = "3C6444").copy(selected = plane("3C6444"), selectedMissing = null)
        advanceTimeBy(20.seconds)

        events.cameras() shouldBe emptyList()
        viewModel.following shouldBe true
    }

    /** Follows the drawn 3C6444 by hand, with the map last reported at [zoom]. */
    private fun TestScope.followDrawnAt(zoom: Double): Pair<NativeMapViewModel, List<NativeMapEvents>> {
        val viewModel = timedViewModel(MapRequests())
        val events = eventsOf(viewModel)
        viewModel.onCameraIdle(mockk(relaxed = true), MapOptions.Camera(lat = 47.0, lon = 10.0, zoom = zoom))
        viewModel.onAircraftTapped("3C6444")
        providerFrames.value = frame(selectedHex = "3C6444").copy(selected = plane("3C6444"), selectedMissing = null)

        viewModel.toggleFollow()
        advanceTimeBy(20.seconds)
        return viewModel to events
    }

    @Test
    fun `following a drawn aircraft from far out zooms in on it`() = timedTest {
        val (viewModel, events) = followDrawnAt(5.0)

        val move = events.filterIsInstance<NativeMapEvents.MoveCamera>().single()
        move.camera shouldBe MapOptions.Camera(lat = 50.3, lon = 8.9, zoom = 9.0)
        move.keepZoom shouldBe false
        move.zoomAtLeast shouldBe true
        move.followJumpOf shouldBeSameInstanceAs viewModel.selection.shouldBeInstanceOf<Selected.Aircraft>()
        viewModel.following shouldBe true
    }

    @Test
    fun `following a drawn aircraft zoomed in far enough keeps the zoom`() = timedTest {
        listOf(9.0, 11.0).forEach { zoom ->
            val (viewModel, events) = followDrawnAt(zoom)

            events.cameras() shouldBe emptyList()
            viewModel.following shouldBe true
            providerFrames.value = frame()
        }
    }

    @Test
    fun `following a drawn aircraft before the map reported its camera zooms in from where it starts`() = timedTest {
        settleFree()
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.initialCamera.value.shouldNotBeNull().zoom shouldBeLessThan 9.0
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", currentCamera = null, listPosition)

        providerFrames.value = frame(selectedHex = "3C6444").copy(selected = plane("3C6444"), selectedMissing = null)
        advanceTimeBy(20.seconds)

        val move = events.filterIsInstance<NativeMapEvents.MoveCamera>().single()
        move.camera shouldBe MapOptions.Camera(lat = 50.3, lon = 8.9, zoom = 9.0)
        move.zoomAtLeast shouldBe true
        move.followJumpOf shouldBeSameInstanceAs viewModel.selection.shouldBeInstanceOf<Selected.Aircraft>()
    }

    @Test
    fun `an aircraft opened from the airport's flights without anything known is only selected and followed`() = timedTest {
        settleFree()
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", before, listPosition)

        providerFrames.value = frame(selectedHex = "3C6444")
        advanceTimeBy(20.seconds)

        viewModel.selection shouldBe Selected.Aircraft("3C6444")
        viewModel.following shouldBe true
        events.cameras() shouldBe emptyList()
    }

    @Test
    fun `an answer later than the wait moves nothing`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.onAirportTapped(frankfurt)
        viewModel.openFlightAircraft("3C6444", before, listPosition)
        providerFrames.value = unanswered("3C6444")

        advanceTimeBy(30.seconds)
        providerFrames.value = frame(selectedHex = "3C6444")
        advanceTimeBy(20.seconds)

        events.cameras() shouldBe emptyList()
        viewModel.following shouldBe true
    }

    @Test
    fun `a selection change while waiting for the answer moves nothing later`() = timedTest {
        settleFree()
        cachedAt("3C6444", lat = 50.1, lon = 8.6, observedAt = SEEN_AT)
        val changes: List<(NativeMapViewModel) -> Unit> = listOf(
            { it.deselect() },
            { it.onAircraftTapped("4B1814") },
            { it.onAirportTapped(munich) },
        )
        changes.forEach { change ->
            val viewModel = timedViewModel(MapRequests())
            val events = eventsOf(viewModel)
            viewModel.onAirportTapped(frankfurt)
            viewModel.openFlightAircraft("3C6444", before, listPosition)
            providerFrames.value = unanswered("3C6444")

            change(viewModel)
            providerFrames.value = frame(selectedHex = "3C6444")
            advanceTimeBy(20.seconds)

            events.cameras() shouldBe emptyList()
            providerFrames.value = frame()
        }
    }

    @Test
    fun `back from an aircraft opened from a looked up airport's flights returns to them as they were`() = timedTest {
        settleFree()
        coEvery { airportRepo.search(any()) } returns hamburgFound
        coEvery { airportFlightsRepo.send(any(), any()) } coAnswers {
            val op = firstArg<AirportFlightsOperation>()
            sentLoads += op.operationId
            AirportFlightsResult.Answered(airportFlightsFixture("answered-load.json").copy(operationId = op.operationId))
        }
        val viewModel = timedViewModel()
        val events = eventsOf(viewModel)
        viewModel.setAirportFlightsVisible(true)
        viewModel.onAirportTapped(hamburgFromRoute)
        viewModel.showAirportFlights()
        viewModel.selectAirportFlightsSection(AirportFlightsDisplay.SectionKind.DEPARTURES)
        val airport = viewModel.selection.shouldBeInstanceOf<Selected.Airport>()
        val details = viewModel.airportSheet.value.shouldNotBeNull()
        details.resolved shouldBe hamburg
        val flights = viewModel.airportFlights.value.shouldBeInstanceOf<AirportFlightsUiState.Loaded>()
        flights.selected shouldBe AirportFlightsDisplay.SectionKind.DEPARTURES

        viewModel.openFlightAircraft("3C6444", before, listPosition)
        // The airport's sheet is gone
        viewModel.setAirportFlightsVisible(false)
        viewModel.airportFlights.value.shouldBeNull()

        viewModel.onBack()
        viewModel.setAirportFlightsVisible(true)

        viewModel.selection shouldBeSameInstanceAs airport
        viewModel.airportSheet.value shouldBe details
        coVerify(exactly = 1) { airportRepo.search(any()) }
        newLoads shouldBe listOf("oa:2245")
        viewModel.airportFlights.value shouldBe flights
        viewModel.following shouldBe false
        events.cameras().last() shouldBe before
        events.filterIsInstance<NativeMapEvents.MoveCamera>().last().followJumpOf shouldBe null
        events.filterIsInstance<NativeMapEvents.ExpandSheet>().single().apply {
            selection shouldBeSameInstanceAs airport
            listPosition shouldBe SheetListPosition(index = 7, offset = 120)
        }
        viewModel.setAirportFlightsVisible(false)
    }

    @Test
    fun `back from an aircraft opened during an airport's load sends that load again`() = timedTest {
        settleFree()
        val viewModel = timedViewModel()
        viewModel.setAirportFlightsVisible(true)
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()
        sentLoads shouldBe listOf("load-1")

        viewModel.openFlightAircraft("3C6444", before, listPosition)
        viewModel.setAirportFlightsVisible(false)
        cancelledSends shouldBe listOf("oa:2212")

        viewModel.onBack()
        viewModel.setAirportFlightsVisible(true)

        newLoads shouldBe listOf("oa:2212")
        sentLoads shouldBe listOf("load-1", "load-1")
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading
        viewModel.setAirportFlightsVisible(false)
    }

    @Test
    fun `any other selection after an aircraft opened from the airport's flights ends the way back`() = timedTest {
        settleFree()
        val changes: List<(NativeMapViewModel, MapRequests) -> Unit> = listOf(
            { vm, _ -> vm.onAircraftTapped("4B1814") },
            { vm, _ -> vm.onSidebarAircraftClicked("4B1814", docked = true) },
            { vm, _ -> vm.onAirportTapped(munich) },
            { vm, _ -> vm.deselect() },
            { vm, _ -> vm.onMapTapped() },
            { _, requests -> requests.publish(MapOptions.focus("4B1814")) },
        )
        changes.forEach { change ->
            // Its own requests, the view models before it still take theirs
            val requests = MapRequests()
            val viewModel = timedViewModel(requests)
            viewModel.onAirportTapped(frankfurt)
            viewModel.showAirportFlights()
            viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading
            viewModel.openFlightAircraft("3C6444", before, listPosition)

            change(viewModel, requests)
            viewModel.onBack()

            viewModel.selection.shouldBeNull()
            // The held flights were closed, the airport's start over
            viewModel.onAirportTapped(frankfurt)
            viewModel.airportFlights.value shouldBe AirportFlightsUiState.Ready
        }
    }

    @Test
    fun `selecting the opened aircraft again keeps the way back`() = timedTest {
        settleFree()
        val viewModel = timedViewModel()
        viewModel.onAirportTapped(frankfurt)
        viewModel.showAirportFlights()
        val airport = viewModel.selection.shouldBeInstanceOf<Selected.Airport>()
        viewModel.openFlightAircraft("3C6444", before, listPosition)

        viewModel.onAircraftTapped("3C6444")
        viewModel.onSidebarAircraftClicked("3C6444", docked = true)
        viewModel.selection shouldBe Selected.Aircraft("3C6444")
        viewModel.onBack()

        viewModel.selection shouldBeSameInstanceAs airport
        viewModel.airportFlights.value shouldBe AirportFlightsUiState.Loading
        newLoads shouldBe listOf("oa:2212")
    }

    companion object {
        private const val SEEN_AT = 1_791_972_000_000L
    }
}

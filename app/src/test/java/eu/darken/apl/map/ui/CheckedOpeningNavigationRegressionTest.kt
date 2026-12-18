package eu.darken.apl.map.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.Airport
import eu.darken.apl.airport.core.AirportFlightsOperation
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.airport.core.AirportFlightsResult
import eu.darken.apl.airport.core.AirportRepo
import eu.darken.apl.airport.core.AirportSearch
import eu.darken.apl.airport.core.AirportTarget
import eu.darken.apl.airport.core.airportFlightsFixture
import eu.darken.apl.airport.ui.flights.AirportFlightsUiState
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.Selected
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.AirportFlightsRequest
import eu.darken.apl.server.api.AirportSearchResultDto
import eu.darken.apl.server.api.AirportSearchResultDto.Companion.STATUS_ANSWERED
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.watch.core.WatchLimit
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.time.LocalDate
import java.time.ZoneId

/**
 * Navigation around [NativeMapViewModel.openAircraftHistory]. Fakes as in [NativeMapViewModelRegressionTest], the
 * airport's flights as in [NativeMapViewModelAirportTest].
 */
class CheckedOpeningNavigationRegressionTest : BaseTest() {

    private val zone = ZoneId.systemDefault()
    private val earlierDay = LocalDate.of(2026, 10, 1)
    private val newestDay = earlierDay.plusDays(1)

    private fun noonOf(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private val now = noonOf(newestDay) + 2 * HOUR

    /** The hour picked on the watch, the one holding noon of the newest day. */
    private val picked = ReplayLoad.hourOf(noonOf(newestDay))

    private val serverClock = ServerClock(object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }).apply { noteServerTime(now) }

    private val mapRequests = MapRequests()
    private val providerFrames = MutableStateFlow(
        MapAircraftProvider.Frame(
            traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
            selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
            tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
        )
    )
    private var liveActive = 0
    private var selections = 0L
    private val viewing = MutableStateFlow<AircraftRepo.MapViewingState?>(null)
    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns flow {
            liveActive++
            try {
                emitAll(providerFrames)
            } finally {
                liveActive--
            }
        }
        every { select(any()) } answers { ++selections }
        every { state } returns viewing
    }
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true) {
        every { cache } returns MutableStateFlow(emptyMap())
        every { cachedByHex(any()) } returns flowOf(null)
    }
    private val watchRepo = mockk<WatchRepo>(relaxed = true) {
        every { watches } returns MutableStateFlow(emptyList())
        every { limit } returns flowOf(WatchLimit(count = 0, max = null))
    }

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { isRestoreLastViewEnabled } returns setting(false)
        every { isMilitaryOnlyEnabled } returns setting(false)
        every { aircraftKinds } returns setting(emptySet<AircraftKind>())
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { radarOpacity } returns setting(0.7f)
        every { nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { labelFields } returns flowOf(MapLabelFields())
        every { isAllTracksEnabled } returns setting(false)
        every { isPredictedPathEnabled } returns setting(false)
        every { isMilitaryHighlightEnabled } returns setting(true)
        every { isWatchHighlightEnabled } returns setting(true)
        every { enabledOverlays } returns setting(emptySet())
    }

    private val context = mockk<Context>(relaxed = true) {
        every { resources.getStringArray(any()) } returns arrayOf("tagline")
    }

    private val access = MutableStateFlow<AccessState?>(null)
    private val accessRepo = mockk<AccessRepo>(relaxed = true) {
        every { state } returns access
    }
    private val sessionManager = mockk<SessionManager> { every { state } returns MutableStateFlow(SessionState.Unknown) }

    private val server = FakeTracksServer()
    private val store = HistoryStore(serverClock)
    private val realSources = AircraftSource.Factory(server.repo, store, accessRepo, serverClock)
    private val aircraftSources = mockk<AircraftSource.Factory> {
        every { create(any(), any(), any(), any(), any()) } answers {
            realSources.create(firstArg(), secondArg(), thirdArg(), arg(3), arg(4))
        }
    }
    private val currentIdentity by lazy { MutableStateFlow<WatchServerIdentity?>(identity) }
    private val realAreaSources = WatchAreaSource.Factory(
        server.repo, store, accessRepo, sessionManager, serverClock, mockk(relaxed = true), mockk(relaxed = true),
        mockk<WatchHistoryRepo> { every { serverIdentity(any()) } answers { currentIdentity } },
    )
    private val watchAreaSources = mockk<WatchAreaSource.Factory> {
        every { create(any(), any(), any()) } answers {
            realAreaSources.create(firstArg(), secondArg(), thirdArg())
        }
    }

    // Airport and its flights

    private val nothingFound = AirportSearch.Answered(
        listOf(AirportSearchResultDto(0, STATUS_ANSWERED, emptyList()))
    )
    private val airportRepo = mockk<AirportRepo>()

    private val upgrade = MutableStateFlow<UpgradeRepo.Info>(mockk(relaxed = true))

    /** Airport ids, one per new load. */
    private val newLoads = mutableListOf<String>()
    private val sentLoads = mutableListOf<String>()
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
            awaitCancellation()
        }
    }

    /** Free, so a controller waits for Show flights and nothing loads on its own. */
    private fun settleFree() {
        upgrade.value = mockk(relaxed = true) {
            every { isSettled } returns true
            every { isPro } returns false
        }
    }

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

    private val before = MapOptions.Camera(lat = 48.1, lon = 11.5, zoom = 8.0)
    private val listPosition = SheetListPosition(index = 7, offset = 120)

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

    /** The area replay and aircraft history with history tracks. */
    private fun offering() {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryAreaTracks } returns true
            every { offersHistoryAreaTracks } returns true
            every { hasAircraftHistory } returns true
            every { offersAircraftHistory } returns true
            every { hasHistoryTracks } returns true
            every { offersHistoryTracks } returns true
        }
    }

    private val viewModels = mutableListOf<NativeMapViewModel>()

    private fun TestScope.viewModel(): NativeMapViewModel {
        val vm = NativeMapViewModel(
            dispatcherProvider = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)),
            context = context,
            sensorManager = mockk(relaxed = true),
            mapSettings = mapSettings,
            webpageTool = mockk(relaxed = true),
            watchRepo = watchRepo,
            aircraftRepo = aircraftRepo,
            flightRepo = mockk(relaxed = true),
            locationManager2 = mockk(relaxed = true),
            provider = provider,
            accessRepo = accessRepo,
            serverClock = serverClock,
            mapRequests = mapRequests,
            locationWatchCreator = mockk(relaxed = true),
            airportRepo = airportRepo,
            sessionManager = sessionManager,
            shapesRepo = mockk(relaxed = true),
            upgradeRepo = mockk<UpgradeRepo> { every { upgradeInfo } returns upgrade },
            compatibility = mockk<AppCompatibility> { every { state } returns MutableStateFlow(CompatState.Ok) },
            overlayRepo = mockk<OverlayRepo> { every { state } returns MutableStateFlow(OverlayState()) },
            serverEndpoint = mockk(relaxed = true),
            airportFlightsRepo = airportFlightsRepo,
            monotonicClock = object : MonotonicClock {
                override fun elapsed(): Long = 0L
            },
            serverStatusTracker = mockk<ServerStatusTracker> { every { status } returns MutableStateFlow(ServerStatus.Ok) },
            aircraftSources = aircraftSources,
            watchAreaSources = watchAreaSources,
            requestCoordinator = mockk(relaxed = true),
            predictedPathRepo = mockk(relaxed = true),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = mockk(relaxed = true),
            statsLegsLoaders = FakeStatsLegs().factory,
        )
        viewModels += vm
        // The screen: its state, which collects the frames, and the history's overlays
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        return vm
    }

    // The camera sampling and the flights' ticks never end on their own, the test's end would wait for them
    private fun historyTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private val NativeMapViewModel.current: NativeMapViewModel.State
        get() = state.value.shouldNotBeNull()

    private val identity = WatchServerIdentity("location-1", "server-1", revision = 3, installationId = "install-1")

    private fun areaRequest(at: Long = picked) = MapOptions(
        areaReplay = MapOptions.AreaReplay(
            hours = listOf(at),
            at = at,
            localId = identity.localId,
            serverWatchId = identity.serverWatchId,
            revision = identity.revision,
            installationId = identity.installationId,
            zone = zone.id,
            latitude = 52.0,
            longitude = 8.0,
            radiusMeters = 25_000f,
        )
    )

    private fun TestScope.loadAll() {
        repeat(20) { server.permit() }
        runCurrent()
    }

    // Full flight

    private val camera = MapOptions.Camera(lat = 51.0, lon = 7.0, zoom = 8.0)

    /** AAAAAA flew through the circle from ten past [picked] for two minutes. */
    private val flownAt = picked + 10 * MINUTE

    /** An area replay with AAAAAA highlighted and the cursor at [cursor], over a live selection of CCCCCC and a pin. */
    private fun TestScope.highlightedArea(cursor: Long = flownAt + MINUTE): NativeMapViewModel {
        server.fly("AAAAAA", flownAt, latitude = 52.1)
        val vm = viewModel()
        vm.init()
        vm.onSidebarAircraftLongClicked("BBBBBB")
        vm.onAircraftTapped("CCCCCC")
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        mapRequests.publish(areaRequest())
        runCurrent()
        vm.onAircraftTapped("AAAAAA")
        vm.seekHistory(cursor)
        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        return vm
    }

    private fun NativeMapViewModel.shouldShowArea(cursor: Long) {
        val history = historyView.value.shouldNotBeNull()
        history.airborneOnly shouldBe true
        history.day.date shouldBe newestDay
        history.cursor shouldBe cursor
        history.playing shouldBe false
        history.hex shouldBe "AAAAAA"
        current.selection shouldBe Selected.Aircraft("CCCCCC")
        current.pinned shouldBe listOf("BBBBBB")
    }

    @Test
    fun `back during a checked opening over a shown Full flight cancels the opening`() = historyTest {
        offering()
        val vm = highlightedArea()
        vm.openFullFlight(camera)
        runCurrent()
        withClue("precondition: the Full flight is shown") {
            val flight = vm.historyView.value.shouldNotBeNull()
            flight.airborneOnly shouldBe false
            flight.hex shouldBe "AAAAAA"
        }

        server.fly("DDDDDD", flownAt, latitude = 50.0)
        server.gated = true
        // In the background scope, so a hanging opening can't keep the test from ending
        val opening = backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
            vm.openAircraftHistory("DDDDDD", flownAt, flownAt..flownAt + 2 * MINUTE) { true }
        }
        runCurrent()
        withClue("precondition: the checked opening is held by the gated server") {
            vm.historyOpening.value shouldBe true
            opening.isCompleted shouldBe false
        }

        vm.historyBack()
        runCurrent()
        server.open()
        loadAll()

        withClue("Back while the checked opening was held didn't cancel it") {
            opening.isCompleted shouldBe true
            opening.await() shouldBe CheckedSessionOpening.Dropped
        }
        withClue("the cancelled opening's aircraft was shown or selected") {
            vm.historyView.value?.hex shouldNotBe "DDDDDD"
            vm.current.selection shouldNotBe Selected.Aircraft("DDDDDD")
        }
        withClue("Back during the opening didn't leave the Full flight shown") {
            val shown = vm.historyView.value.shouldNotBeNull()
            shown.airborneOnly shouldBe false
            shown.hex shouldBe "AAAAAA"
        }

        vm.historyBack()
        runCurrent()

        withClue("Back from the Full flight after the cancelled opening didn't return to the area replay") {
            vm.shouldShowArea(cursor = flownAt + MINUTE)
        }
    }

    @Test
    fun `a checked opening for the aircraft opened from an airport's flights keeps the way back to the airport`() = historyTest {
        offering()
        settleFree()
        coEvery { airportFlightsRepo.send(any(), any()) } coAnswers {
            val op = firstArg<AirportFlightsOperation>()
            sentLoads += op.operationId
            AirportFlightsResult.Answered(airportFlightsFixture("answered-load.json").copy(operationId = op.operationId))
        }
        val departure = noonOf(newestDay)
        server.fly("3C6444", departure)
        val vm = viewModel()
        vm.init()
        vm.setAirportFlightsVisible(true)
        vm.onAirportTapped(frankfurt)
        vm.showAirportFlights()
        runCurrent()
        val airport = vm.current.selection.shouldBeInstanceOf<Selected.Airport>()
        val details = vm.airportSheet.value.shouldNotBeNull()
        val flights = vm.airportFlights.value.shouldBeInstanceOf<AirportFlightsUiState.Loaded>()

        vm.openFlightAircraft("3C6444", before, listPosition)
        // The airport's sheet is gone
        vm.setAirportFlightsVisible(false)
        vm.current.selection shouldBe Selected.Aircraft("3C6444")

        withClue("precondition: the flight's history opens") {
            vm.openAircraftHistory("3C6444", departure, departure..departure + 2 * MINUTE) { true }
                .shouldBeInstanceOf<CheckedSessionOpening.Opened>()
        }
        runCurrent()
        withClue("precondition: the flight's history is shown for the same aircraft") {
            vm.historyView.value.shouldNotBeNull().hex shouldBe "3C6444"
            vm.current.selection shouldBe Selected.Aircraft("3C6444")
        }

        vm.closeHistory()
        runCurrent()
        withClue("precondition: the history is closed and the aircraft still selected") {
            vm.historyView.value shouldBe null
            vm.current.selection shouldBe Selected.Aircraft("3C6444")
        }

        vm.onBack()
        vm.setAirportFlightsVisible(true)
        runCurrent()

        withClue("Back after the flight's history didn't return to the airport") {
            vm.current.selection shouldBeSameInstanceAs airport
        }
        vm.airportSheet.value shouldBe details
        withClue("the airport's flights were loaded again instead of kept") {
            newLoads shouldBe listOf("oa:2212")
            vm.airportFlights.value shouldBe flights
        }
        vm.setAirportFlightsVisible(false)
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
    }
}

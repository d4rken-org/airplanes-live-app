package eu.darken.apl.map.ui

import android.content.Context
import android.os.SystemClock
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.CapAltitude
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider

class NativeMapViewModelCapTest : BaseTest() {

    private fun aboveFeet(cutoffFeet: Double?, capped: Boolean = true): Int? =
        NativeMapViewModel.capAltitude(capped, cutoffFeet, shownCount = 2000, totalMatching = 5000)?.aboveFeet

    @Test
    fun `a cutoff between thousands rounds down to the thousand below`() {
        aboveFeet(24_125.0) shouldBe 24_000
    }

    @Test
    fun `a cutoff on a whole thousand rounds down to the thousand below it`() {
        aboveFeet(24_000.0) shouldBe 23_000
    }

    @Test
    fun `a cutoff just above 1,000 ft shows 1,000 ft`() {
        aboveFeet(1_000.5) shouldBe 1_000
    }

    @Test
    fun `a cutoff of exactly 1,000 ft gives no altitude`() {
        aboveFeet(1_000.0) shouldBe null
    }

    @Test
    fun `a cutoff below 1,000 ft gives no altitude`() {
        aboveFeet(999.0) shouldBe null
    }

    @Test
    fun `no cutoff gives no altitude`() {
        aboveFeet(null) shouldBe null
    }

    @Test
    fun `an answer that is not capped gives no altitude`() {
        aboveFeet(24_125.0, capped = false) shouldBe null
    }

    @Test
    fun `the altitude carries the counts it was given`() {
        NativeMapViewModel.capAltitude(
            capped = true,
            cutoffFeet = 24_125.0,
            shownCount = 2000,
            totalMatching = 5000,
        ) shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 2000, totalMatching = 5000)
    }

    @Test
    fun `an unknown total stays unknown`() {
        NativeMapViewModel.capAltitude(
            capped = true,
            cutoffFeet = 24_125.0,
            shownCount = 2000,
            totalMatching = null,
        ) shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 2000, totalMatching = null)
    }

    private fun plane(hex: String) = MapPlane(
        hex = hex,
        latitude = 51.0,
        longitude = 10.0,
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

    // A capped answer of 2,000 out of 5,000, of which 3 are drawn besides the selection
    private fun frame(selected: MapPlane? = null, selectedInDrawnArea: Boolean = false) = MapAircraftProvider.Frame(
        traffic = listOf(plane("AAAAAA"), plane("BBBBBB"), plane("CCCCCC")),
        trafficVersion = 1,
        fades = emptyMap(),
        selectedHex = selected?.hex,
        selected = selected,
        selectedDetails = null,
        selectedMissing = null,
        selectedTrail = emptyList(),
        selectedTrailHead = null,
        tracks = null,
        viewport = null,
        onScreen = emptyList(),
        shownCount = 2000,
        capped = true,
        totalMatching = 5000,
        cutoffAltitudeFeet = 24_125.0,
        selectedInDrawnArea = selectedInDrawnArea,
    )

    private val providerFrames = MutableStateFlow(frame())

    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns providerFrames
        every { state } returns MutableStateFlow(null)
    }

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { labelFields } returns flowOf(MapLabelFields())
        every { isAllTracksEnabled } returns setting(false)
        every { isPredictedPathEnabled } returns setting(false)
        every { isMilitaryOnlyEnabled } returns setting(false)
        every { isMilitaryHighlightEnabled } returns setting(true)
        every { isWatchHighlightEnabled } returns setting(true)
        every { isRestoreLastViewEnabled } returns setting(false)
        every { aircraftKinds } returns setting(emptySet())
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { radarOpacity } returns setting(0.7f)
        every { enabledOverlays } returns setting(emptySet())
    }

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 0L
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun createViewModel() = NativeMapViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        context = mockk<Context>(relaxed = true) {
            every { resources.getStringArray(any()) } returns arrayOf("tagline")
        },
        sensorManager = mockk(relaxed = true),
        mapSettings = mapSettings,
        webpageTool = mockk(relaxed = true),
        watchRepo = mockk(relaxed = true),
        aircraftRepo = mockk<AircraftRepo>(relaxed = true),
        flightRepo = mockk(relaxed = true),
        locationManager2 = mockk(relaxed = true),
        provider = provider,
        accessRepo = mockk<AccessRepo>(relaxed = true) {
            every { state } returns MutableStateFlow(null)
        },
        serverClock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = 0L
        }),
        mapRequests = MapRequests(),
        locationWatchCreator = mockk(relaxed = true),
        airportRepo = mockk(relaxed = true),
        sessionManager = mockk<SessionManager> { every { state } returns MutableStateFlow(SessionState.Unknown) },
        shapesRepo = mockk(relaxed = true),
        upgradeRepo = mockk<UpgradeRepo> {
            every { upgradeInfo } returns flowOf(mockk<UpgradeRepo.Info>(relaxed = true))
        },
        compatibility = mockk<AppCompatibility> {
            every { state } returns MutableStateFlow(CompatState.Ok)
        },
        overlayRepo = mockk<OverlayRepo> {
            every { state } returns MutableStateFlow(OverlayState())
        },
        serverEndpoint = mockk(relaxed = true),
        airportFlightsRepo = mockk<AirportFlightsRepo> { every { pass } returns MutableStateFlow(null) },
        monotonicClock = object : MonotonicClock {
            override fun elapsed(): Long = 0L
        },
        aircraftSources = mockk(relaxed = true),
        watchAreaSources = mockk(relaxed = true),
        requestCoordinator = mockk(relaxed = true),
        predictedPathRepo = mockk(relaxed = true),
        recentFlightsLoaders = mockk(relaxed = true),
        flightLegsRepo = mockk(relaxed = true),
        statsLegsLoaders = FakeStatsLegs().factory,
        serverStatusTracker = mockk<ServerStatusTracker> {
            every { status } returns MutableStateFlow(ServerStatus.Ok)
        },
    )

    @Test
    fun `while the list filters the map, the counts are of what is drawn and the server total is left out`() = runTest {
        val viewModel = createViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }

        fun counts() = viewModel.state.value!!.let { it.shownCount to it.totalMatching }
        counts() shouldBe (2000 to 5000)

        viewModel.setListQuery("aaa")
        counts() shouldBe (3 to null)
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 3, totalMatching = null)

        viewModel.setListQuery(" ")
        counts() shouldBe (2000 to 5000)
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 2000, totalMatching = 5000)

        viewModel.toggleListWatchedOnly()
        counts() shouldBe (3 to null)
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 3, totalMatching = null)
    }

    private fun TestScope.listFiltered(): NativeMapViewModel {
        val viewModel = createViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        viewModel.setListQuery("aaa")
        return viewModel
    }

    @Test
    fun `while the list filters the map, a selected aircraft outside the drawn area is not counted`() = runTest {
        val viewModel = listFiltered()

        providerFrames.value = frame(selected = plane("AAA111"), selectedInDrawnArea = false)

        viewModel.state.value!!.shownCount shouldBe 3
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 3, totalMatching = null)
    }

    @Test
    fun `while the list filters the map, a selected aircraft inside the drawn area is counted once`() = runTest {
        val viewModel = listFiltered()

        providerFrames.value = frame(selected = plane("AAA111"), selectedInDrawnArea = true)

        viewModel.state.value!!.shownCount shouldBe 4
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 4, totalMatching = null)
    }

    @Test
    fun `while the list filters the map, a selected aircraft the query does not match is still counted once`() = runTest {
        val viewModel = listFiltered()

        providerFrames.value = frame(selected = plane("DDDDDD"), selectedInDrawnArea = true)

        viewModel.state.value!!.shownCount shouldBe 4
        viewModel.state.value!!.capAltitude shouldBe CapAltitude(aboveFeet = 24_000, shownCount = 4, totalMatching = null)
    }
}

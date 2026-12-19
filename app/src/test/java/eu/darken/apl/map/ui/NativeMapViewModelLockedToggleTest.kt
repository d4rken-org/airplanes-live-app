package eu.darken.apl.map.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.MapLabelField
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.OverlayCatalogResponse
import eu.darken.apl.server.api.OverlayDto
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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

/** Without Pro a locked feature's toggle opens the upgrade and never writes the stored choice; with Pro it switches. */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeMapViewModelLockedToggleTest : BaseTest() {

    private val viewModels = mutableListOf<NativeMapViewModel>()

    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    @BeforeEach
    fun setup() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 0L
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
        unmockkStatic(SystemClock::class)
    }

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val labelFields = MutableStateFlow(MapLabelFields())
    private val enabledOverlays = MutableStateFlow(emptySet<String>())
    private val predictedPath = MutableStateFlow(false)
    private val predictedPathWrites = mutableListOf<Boolean?>()

    private var radarAccess = OverlayDto.ACCESS_UPGRADE_REQUIRED

    /** Radar needs the upgrade unless [radarAccess] allows it. */
    private val overlayState get() = MutableStateFlow(
        OverlayState(
            offered = true,
            catalog = OverlayCatalogResponse(
                generatedAt = 0L,
                overlays = listOf(
                    OverlayDto(
                        id = OverlayDto.ID_RADAR,
                        kind = OverlayDto.KIND_VECTOR,
                        category = OverlayDto.CATEGORY_AIRSPACE,
                        coverage = emptyList(),
                        title = "Radar",
                        forecast = false,
                        attribution = emptyList(),
                        status = OverlayDto.STATUS_AVAILABLE,
                        access = radarAccess,
                        minZoom = 0,
                        maxZoom = 12,
                        tileSize = 512,
                        refreshSeconds = 300,
                    ),
                ),
            ),
        ),
    )

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { labelFields } returns this@NativeMapViewModelLockedToggleTest.labelFields
        every { isAllTracksEnabled } returns setting(false)
        every { isPredictedPathEnabled } returns mockk<DataStoreValue<Boolean>> {
            every { flow } returns predictedPath
            coEvery { update(any()) } answers {
                val old = predictedPath.value
                val new = firstArg<(Boolean) -> Boolean?>()(old)
                predictedPathWrites += new
                predictedPath.value = new ?: false
                DataStoreValue.Updated(old, predictedPath.value)
            }
        }
        every { isMilitaryOnlyEnabled } returns setting(false)
        every { isMilitaryHighlightEnabled } returns setting(true)
        every { isWatchHighlightEnabled } returns setting(true)
        every { isRestoreLastViewEnabled } returns setting(false)
        every { aircraftKinds } returns setting(emptySet())
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { enabledOverlays } returns mockk<DataStoreValue<Set<String>>> {
            every { flow } returns this@NativeMapViewModelLockedToggleTest.enabledOverlays
        }
    }

    /** The server allows none of the Pro label fields unless set. */
    private var allowedLabelFields = emptySet<String>()
    private var isPro = false

    private val TestScope.clock: MonotonicClock
        get() = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }

    private fun TestScope.createViewModel(): NativeMapViewModel {
        val accessRepo = mockk<AccessRepo>(relaxed = true) {
            every { state } returns MutableStateFlow(
                mockk<AccessState>(relaxed = true) { every { mapLabelFields } returns allowedLabelFields },
            )
            coEvery { awaitLoaded() } just Runs
        }
        val sessionManager = mockk<SessionManager> {
            every { state } returns MutableStateFlow(SessionState.Unknown)
        }
        return NativeMapViewModel(
            dispatcherProvider = TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler)),
            context = mockk<Context>(relaxed = true) {
                every { resources.getStringArray(any()) } returns arrayOf("tagline")
            },
            sensorManager = mockk(relaxed = true),
            mapSettings = mapSettings,
            webpageTool = mockk(relaxed = true),
            watchRepo = mockk(relaxed = true),
            aircraftRepo = mockk<AircraftRepo>(relaxed = true) { every { cache } returns flowOf(emptyMap()) },
            flightRepo = mockk(relaxed = true),
            locationManager2 = mockk(relaxed = true),
            provider = mockk(relaxed = true),
            accessRepo = accessRepo,
            serverClock = ServerClock(clock),
            mapRequests = MapRequests(),
            locationWatchCreator = mockk(relaxed = true),
            airportRepo = mockk(relaxed = true),
            sessionManager = sessionManager,
            shapesRepo = mockk(relaxed = true),
            upgradeRepo = mockk<UpgradeRepo> {
                every { upgradeInfo } returns MutableStateFlow(
                    mockk<UpgradeRepo.Info>(relaxed = true) {
                        every { isPro } returns this@NativeMapViewModelLockedToggleTest.isPro
                        every { isSettled } returns true
                    },
                )
            },
            compatibility = mockk<AppCompatibility> {
                every { state } returns MutableStateFlow(CompatState.Ok)
            },
            overlayRepo = mockk<OverlayRepo> {
                every { state } returns overlayState
            },
            serverEndpoint = mockk(relaxed = true),
            airportFlightsRepo = mockk<AirportFlightsRepo> { every { pass } returns MutableStateFlow(null) },
            monotonicClock = clock,
            aircraftSources = mockk(relaxed = true),
            watchAreaSources = mockk(relaxed = true),
            requestCoordinator = mockk(relaxed = true),
            serverStatusTracker = mockk<ServerStatusTracker> {
                every { status } returns MutableStateFlow(ServerStatus.Ok)
            },
            predictedPathRepo = mockk(relaxed = true),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = mockk(relaxed = true),
            statsLegsLoaders = FakeStatsLegs().factory,
        ).also { viewModels.add(it) }
    }

    private fun TestScope.navigationOf(viewModel: NativeMapViewModel): List<NavEvent> {
        val events = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.navEvents.collect { events += it } }
        return events
    }

    @Test
    fun `a Pro label field the server doesn't allow opens the upgrade and keeps its stored choice`() = vmTest {
        labelFields.value = MapLabelFields(flag = true)
        val viewModel = createViewModel()
        val navigation = navigationOf(viewModel)

        viewModel.toggleLabelField(MapLabelField.FLAG)
        runCurrent()

        coVerify(exactly = 0) { mapSettings.setLabelField(any(), any()) }
        navigation shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
    }

    @Test
    fun `a locked overlay opens the upgrade and keeps its stored choice, on or off`() = vmTest {
        val viewModel = createViewModel()
        val navigation = navigationOf(viewModel)

        viewModel.toggleOverlay(OverlayDto.ID_RADAR)
        runCurrent()
        enabledOverlays.value = setOf(OverlayDto.ID_RADAR)
        viewModel.toggleOverlay(OverlayDto.ID_RADAR)
        runCurrent()

        coVerify(exactly = 0) { mapSettings.setOverlayEnabled(any(), any()) }
        navigation shouldBe listOf(NavEvent.GoTo(DestinationUpgrade), NavEvent.GoTo(DestinationUpgrade))
    }

    @Test
    fun `without Pro the predicted path opens the upgrade and keeps its stored choice`() = vmTest {
        predictedPath.value = true
        val viewModel = createViewModel()
        val navigation = navigationOf(viewModel)

        viewModel.togglePredictedPath()
        runCurrent()

        predictedPathWrites shouldBe emptyList()
        predictedPath.value shouldBe true
        navigation shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
    }

    @Test
    fun `with Pro the toggles switch without the upgrade`() = vmTest {
        isPro = true
        allowedLabelFields = setOf(AccessState.LABEL_FIELD_FLAG)
        radarAccess = OverlayDto.ACCESS_ALLOWED
        val viewModel = createViewModel()
        val navigation = navigationOf(viewModel)

        viewModel.toggleLabelField(MapLabelField.FLAG)
        viewModel.toggleOverlay(OverlayDto.ID_RADAR)
        viewModel.togglePredictedPath()
        runCurrent()

        coVerify(exactly = 1) { mapSettings.setLabelField(MapLabelField.FLAG, true) }
        coVerify(exactly = 1) { mapSettings.setOverlayEnabled(OverlayDto.ID_RADAR, true) }
        predictedPathWrites shouldBe listOf(true)
        navigation shouldBe emptyList()
    }
}

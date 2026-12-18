package eu.darken.apl.map.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.HistoryTracksOperation
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayWindow
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryNote
import eu.darken.apl.map.ui.NativeMapViewModel.Selected
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.history.WatchHistoryRepo
import eu.darken.apl.watch.core.history.WatchServerIdentity
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Regressions of history loading on demand in [NativeMapViewModel.openAircraftHistory]. Fakes as in [NativeMapViewModelAreaHistoryTest]. */
class NativeMapViewModelRegressionTest : BaseTest() {

    private val zone = ZoneId.systemDefault()
    private val earlierDay = LocalDate.of(2026, 10, 1)
    private val newestDay = earlierDay.plusDays(1)

    private fun noonOf(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private val now = noonOf(newestDay) + 2 * HOUR

    /** The hour picked on the watch, the one holding noon of the newest day. */
    private val picked = ReplayLoad.hourOf(noonOf(newestDay))

    /** The oldest hour an area replay keeps, the one 7 days before [now]'s. */
    private val kept = ReplayLoad.hourOf(now - 7 * 24 * HOUR)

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
    private var liveCollections = 0
    private var liveActive = 0
    private var selections = 0L
    private val viewing = MutableStateFlow<AircraftRepo.MapViewingState?>(null)
    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns flow {
            liveCollections++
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
    private val sources = mutableListOf<AircraftSource>()
    private val aircraftSources = mockk<AircraftSource.Factory> {
        every { create(any(), any(), any(), any(), any()) } answers {
            realSources.create(firstArg(), secondArg(), thirdArg(), arg(3), arg(4)).also { sources += it }
        }
    }
    private val currentIdentity by lazy { MutableStateFlow<WatchServerIdentity?>(identity) }
    private val realAreaSources = WatchAreaSource.Factory(
        server.repo, store, accessRepo, sessionManager, serverClock, mockk(relaxed = true), mockk(relaxed = true),
        mockk<WatchHistoryRepo> { every { serverIdentity(any()) } answers { currentIdentity } },
    )
    private val areaSources = mutableListOf<WatchAreaSource>()
    private val watchAreaSources = mockk<WatchAreaSource.Factory> {
        every { create(any(), any(), any()) } answers {
            realAreaSources.create(firstArg(), secondArg(), thirdArg()).also { areaSources += it }
        }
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

    /** The area replay, offered or [areaOffered] not; history tracks, aircraft history with [tracks] or without. */
    private fun offering(areaOffered: Boolean = true, tracks: Boolean = true) {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryAreaTracks } returns true
            every { offersHistoryAreaTracks } returns areaOffered
            every { hasAircraftHistory } returns true
            every { offersAircraftHistory } returns true
            every { hasHistoryTracks } returns tracks
            every { offersHistoryTracks } returns tracks
        }
    }

    private val viewModels = mutableListOf<NativeMapViewModel>()

    private fun TestScope.viewModel(
        screen: Boolean = true,
        coordinator: RequestCoordinator = mockk(relaxed = true),
    ): NativeMapViewModel {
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
            airportRepo = mockk(relaxed = true),
            sessionManager = sessionManager,
            shapesRepo = mockk(relaxed = true),
            upgradeRepo = mockk<UpgradeRepo>(relaxed = true) { every { upgradeInfo } returns flowOf(mockk(relaxed = true)) },
            compatibility = mockk<AppCompatibility> { every { state } returns MutableStateFlow(CompatState.Ok) },
            overlayRepo = mockk<OverlayRepo> { every { state } returns MutableStateFlow(OverlayState()) },
            serverEndpoint = mockk(relaxed = true),
            airportFlightsRepo = mockk<AirportFlightsRepo> { every { pass } returns MutableStateFlow(null) },
            monotonicClock = object : MonotonicClock {
                override fun elapsed(): Long = 0L
            },
            serverStatusTracker = mockk<ServerStatusTracker> { every { status } returns MutableStateFlow(ServerStatus.Ok) },
            aircraftSources = aircraftSources,
            watchAreaSources = watchAreaSources,
            requestCoordinator = coordinator,
            predictedPathRepo = mockk(relaxed = true),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = mockk(relaxed = true),
            statsLegsLoaders = FakeStatsLegs().factory,
        )
        viewModels += vm
        if (!screen) return vm
        // The screen: its state, which collects the frames, and the history's overlays
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        return vm
    }

    // The camera sampling never ends on its own, the test's end would wait for it
    private fun historyTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private fun TestScope.eventsOf(vm: NativeMapViewModel): List<NativeMapEvents> {
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return events
    }

    private fun TestScope.navEventsOf(vm: NativeMapViewModel): List<NavEvent> {
        val events = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navEvents.toList(events) }
        return events
    }

    private fun List<NativeMapEvents>.historyNotes() =
        filter { it is NativeMapEvents.HistoryUnavailable || it == NativeMapEvents.HistoryEmpty }

    private fun unavailable(reason: NativeMapEvents.HistoryUnavailable.Reason) = NativeMapEvents.HistoryUnavailable(reason)

    private val NativeMapViewModel.current: NativeMapViewModel.State
        get() = state.value.shouldNotBeNull()

    /** Selected by a tap on the map, with [pins] pinned first. */
    private fun TestScope.selectedViewModel(
        hex: String,
        pins: List<String> = emptyList(),
        coordinator: RequestCoordinator = mockk(relaxed = true),
    ): NativeMapViewModel =
        viewModel(coordinator = coordinator).also { vm ->
            vm.init()
            pins.forEach { vm.onSidebarAircraftLongClicked(it) }
            vm.onAircraftTapped(hex)
            vm.current.selection shouldBe Selected.Aircraft(hex)
        }

    private val identity = WatchServerIdentity("location-1", "server-1", revision = 3, installationId = "install-1")

    private fun areaRequest(at: Long = picked, zoneId: String = zone.id) = MapOptions(
        areaReplay = MapOptions.AreaReplay(
            hours = listOf(at),
            at = at,
            localId = identity.localId,
            serverWatchId = identity.serverWatchId,
            revision = identity.revision,
            installationId = identity.installationId,
            zone = zoneId,
            latitude = 52.0,
            longitude = 8.0,
            radiusMeters = 25_000f,
        )
    )

    private fun TestScope.loadAll() {
        repeat(20) { server.permit() }
        runCurrent()
    }

    private fun List<NativeMapEvents>.circleFits() = filterIsInstance<NativeMapEvents.FitBounds>()
        .filter { it.aroundHistory != null && it.south < 52.0 && it.north > 52.0 && it.west < 8.0 && it.east > 8.0 }

    // Full flight

    private val camera = MapOptions.Camera(lat = 51.0, lon = 7.0, zoom = 8.0)

    /** AAAAAA flew through the circle from ten past [picked] for two minutes. */
    private val flownAt = picked + 10 * MINUTE

    /** An area replay with AAAAAA highlighted and the cursor at [cursor], over a live selection and a pin. */
    private fun TestScope.highlightedArea(cursor: Long = flownAt + MINUTE): NativeMapViewModel {
        server.fly("AAAAAA", flownAt, latitude = 52.1)
        val vm = selectedViewModel("CCCCCC", pins = listOf("BBBBBB"))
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

    private fun List<NativeMapEvents>.lastCamera() = filterIsInstance<NativeMapEvents.MoveCamera>().lastOrNull()?.camera

    @Test
    fun `a flight's history whose check fails over a Full flight keeps Back to the area replay`() = historyTest {
        offering()
        server.fly("AAAAAA", noonOf(earlierDay), latitude = 48.0)
        val vm = highlightedArea()
        vm.openFullFlight(camera)
        runCurrent()
        withClue("precondition: the Full flight is shown") { vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe false }

        vm.openAircraftHistory("DDDDDD", flownAt, flownAt..flownAt + 2 * MINUTE) { false } shouldBe CheckedSessionOpening.Mismatch
        runCurrent()
        withClue("precondition: the Full flight is still shown after the failed check") {
            vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe false
        }

        vm.historyBack()
        runCurrent()

        withClue("Back from the Full flight after the failed check didn't return to the area replay") {
            vm.shouldShowArea(cursor = flownAt + MINUTE)
        }
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
    }
}

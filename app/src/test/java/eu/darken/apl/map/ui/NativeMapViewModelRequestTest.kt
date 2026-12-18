package eu.darken.apl.map.ui

import android.content.Context
import android.location.Location
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.legs.ui.DestinationAircraftFlights
import eu.darken.apl.legs.ui.RecentFlightsLoader
import eu.darken.apl.legs.ui.RecentFlightsUiState
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.MapSidebarData
import eu.darken.apl.map.core.MapWatches
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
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
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class NativeMapViewModelRequestTest : BaseTest() {

    private val mapRequests = MapRequests()
    private val provider = mockk<MapAircraftProvider>(relaxed = true)
    private val storedWatches = MutableStateFlow<List<Watch>>(emptyList())
    private val watchRepo = mockk<WatchRepo>(relaxed = true) {
        every { watches } returns storedWatches
    }
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true) {
        every { cache } returns MutableStateFlow(emptyMap())
    }

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val chosenKinds = MutableStateFlow(emptySet<AircraftKind>())
    private val militaryOnly = MutableStateFlow(false)
    private val storedLabelFields = MutableStateFlow(MapLabelFields())

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { isRestoreLastViewEnabled } returns setting(false)
        every { isMilitaryOnlyEnabled } returns mockk<DataStoreValue<Boolean>> {
            every { flow } returns militaryOnly
            coEvery { update(any()) } answers {
                val old = militaryOnly.value
                militaryOnly.value = firstArg<(Boolean) -> Boolean?>()(old) ?: false
                DataStoreValue.Updated(old, militaryOnly.value)
            }
        }
        every { aircraftKinds } returns mockk<DataStoreValue<Set<AircraftKind>>> { every { flow } returns chosenKinds }
        every { labelFields } returns storedLabelFields
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { radarOpacity } returns setting(0.7f)
        coEvery { showAllAircraftKinds() } answers { chosenKinds.value = emptySet() }
    }

    private val context = mockk<Context>(relaxed = true) {
        every { resources.getStringArray(any()) } returns arrayOf("tagline")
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

    private val upgradeRepo = mockk<UpgradeRepo>(relaxed = true)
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

    private fun createViewModel(dispatcherProvider: TestDispatcherProvider = TestDispatcherProvider()) = NativeMapViewModel(
        dispatcherProvider = dispatcherProvider,
        context = context,
        sensorManager = mockk(relaxed = true),
        mapSettings = mapSettings,
        webpageTool = mockk(relaxed = true),
        watchRepo = watchRepo,
        aircraftRepo = aircraftRepo,
        flightRepo = mockk(relaxed = true),
        locationManager2 = mockk(relaxed = true),
        provider = provider,
        accessRepo = mockk<AccessRepo>(relaxed = true) {
            every { state } returns access
        },
        serverClock = ServerClock(object : MonotonicClock {
            override fun elapsed(): Long = 0L
        }),
        mapRequests = mapRequests,
        locationWatchCreator = mockk(relaxed = true),
        airportRepo = mockk(relaxed = true),
        sessionManager = mockk<SessionManager> { every { state } returns MutableStateFlow(SessionState.Unknown) },
        shapesRepo = mockk(relaxed = true),
        upgradeRepo = upgradeRepo,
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
        recentFlightsLoaders = RecentFlightsLoader.Factory(
            legsRepo,
            mockk<AccessRepo> { every { state } returns access },
            object : MonotonicClock {
                override fun elapsed(): Long = 0L
            },
        ),
        flightLegsRepo = mockk(relaxed = true),
        statsLegsLoaders = FakeStatsLegs().factory,
        serverStatusTracker = mockk<ServerStatusTracker> {
            every { status } returns MutableStateFlow(ServerStatus.Ok)
        },
    )

    @Test
    fun `a plain start shows everything from the default view`() = runTest {
        val viewModel = createViewModel().apply { init() }

        viewModel.initialCamera.value shouldBe MapOptions.Camera(lat = 30.0, lon = 0.0, zoom = 3.0)
        verify(exactly = 0) { provider.pin(any()) }
        verify(exactly = 0) { provider.select(any()) }
    }

    @Test
    fun `chosen kinds reach the map's filter, also when they change`() = runTest {
        chosenKinds.value = setOf(AircraftKind.HELICOPTER)
        createViewModel().init()

        verify { provider.setFilter(match { it.kinds == setOf(AircraftKind.HELICOPTER) }) }

        chosenKinds.value = setOf(AircraftKind.HELICOPTER, AircraftKind.GLIDER)

        verify { provider.setFilter(match { it.kinds == setOf(AircraftKind.HELICOPTER, AircraftKind.GLIDER) }) }
    }

    @Test
    fun `a request replaces what an earlier one pinned`() = runTest {
        createViewModel().init()
        mapRequests.publish(MapOptions.focus(listOf("AAAAAA", "BBBBBB")))

        mapRequests.publish(MapOptions.focus("CCCCCC"))

        verifyOrder {
            provider.pin(listOf("AAAAAA", "BBBBBB"))
            provider.pin(emptyList())
            provider.select("CCCCCC")
        }
    }

    @Test
    fun `a watch added while the map is shown says so`() = runTest {
        coEvery { watchRepo.addAircraft(any()) } returns WatchRepo.AircraftAdd.Created(watch("AAAAAA"))
        val viewModel = createViewModel().apply { onScreenShown() }

        viewModel.onWatchAction("AAAAAA")

        viewModel.events.first().shouldBeInstanceOf<NativeMapEvents.WatchAdded>()
    }

    @Test
    fun `a watch added after leaving and coming back says nothing`() = runTest {
        val added = CompletableDeferred<WatchRepo.AircraftAdd>()
        coEvery { watchRepo.addAircraft(any()) } coAnswers { added.await() }
        val viewModel = createViewModel().apply { onScreenShown() }
        viewModel.onWatchAction("AAAAAA")

        viewModel.onScreenHidden()
        viewModel.onScreenShown()
        added.complete(WatchRepo.AircraftAdd.Created(watch("AAAAAA")))

        withTimeoutOrNull(1_000) { viewModel.events.first() } shouldBe null
    }

    private fun watch(hex: String) = mockk<AircraftWatch>(relaxed = true) {
        every { this@mockk.hex } returns hex
    }

    @Test
    fun `a map opened for a place starts there`() = runTest {
        val camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)
        mapRequests.publish(MapOptions(camera = camera))

        val viewModel = createViewModel().apply { init() }

        viewModel.initialCamera.value shouldBe camera
    }

    @Test
    fun `a place asked for while the map is not shown is where its next view starts`() = runTest {
        val viewModel = createViewModel().apply { init() }
        val camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)

        mapRequests.publish(MapOptions(camera = camera))

        viewModel.initialCamera.value shouldBe camera
    }

    private fun lastFilter(): MapAircraftProvider.Filter {
        val filters = mutableListOf<MapAircraftProvider.Filter>()
        verify { provider.setFilter(capture(filters)) }
        return filters.last()
    }

    @Test
    fun `the list's search and watched filter reach the map while the list is closed`() = runTest {
        storedWatches.value = listOf(watch("AAAAAA"))
        val viewModel = createViewModel().apply { init() }

        viewModel.setListQuery("  dlh ")
        lastFilter() shouldBe MapAircraftProvider.Filter(query = "dlh")

        viewModel.toggleListWatchedOnly()
        lastFilter() shouldBe MapAircraftProvider.Filter(query = "dlh", watches = MapWatches(hexes = setOf("AAAAAA")))
    }

    @Test
    fun `a watch added while only watched aircraft are shown reaches the map`() = runTest {
        val viewModel = createViewModel().apply { init() }
        viewModel.toggleListWatchedOnly()
        lastFilter().watches shouldBe MapWatches()

        storedWatches.value = listOf(watch("AAAAAA"))

        lastFilter().watches shouldBe MapWatches(hexes = setOf("AAAAAA"))
    }

    @Test
    fun `a request for aircraft clears the list's search and watched filter, not its sort`() = runTest {
        val viewModel = createViewModel().apply { init() }
        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()
        viewModel.setListSort(MapSidebarData.SortField.ALTITUDE)

        mapRequests.publish(MapOptions.focus("CCCCCC"))

        viewModel.listControls.value shouldBe MapSidebarData.Controls(sort = MapSidebarData.SortField.ALTITUDE)
        lastFilter().query shouldBe ""
        lastFilter().watches shouldBe null

        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()

        mapRequests.publish(MapOptions.focus(listOf("AAAAAA", "BBBBBB")))

        viewModel.listControls.value shouldBe MapSidebarData.Controls(sort = MapSidebarData.SortField.ALTITUDE)
        lastFilter().query shouldBe ""
        lastFilter().watches shouldBe null
    }

    @Test
    fun `a request for a place keeps the list's search and watched filter`() = runTest {
        val viewModel = createViewModel().apply { init() }
        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()

        mapRequests.publish(MapOptions(camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)))

        viewModel.listControls.value shouldBe MapSidebarData.Controls(query = "dlh", watchedOnly = true)
        lastFilter().query shouldBe "dlh"
        lastFilter().watches shouldBe MapWatches()
    }

    @Test
    fun `clearing all of the list's filters also clears the map's, not the sort`() = runTest {
        militaryOnly.value = true
        chosenKinds.value = setOf(AircraftKind.HELICOPTER)
        val viewModel = createViewModel().apply { init() }
        mapRequests.publish(MapOptions.focus(listOf("AAAAAA", "BBBBBB")))
        viewModel.setListQuery("dlh")
        viewModel.toggleListWatchedOnly()
        viewModel.setListSort(MapSidebarData.SortField.ALTITUDE)
        lastFilter().isolated shouldBe setOf("AAAAAA", "BBBBBB")

        viewModel.clearAllListFilters()

        viewModel.listControls.value shouldBe MapSidebarData.Controls(sort = MapSidebarData.SortField.ALTITUDE)
        militaryOnly.value shouldBe false
        coVerify { mapSettings.showAllAircraftKinds() }
        lastFilter() shouldBe MapAircraftProvider.Filter()
    }

    // Following

    private val providerFrames = MutableStateFlow(
        MapAircraftProvider.Frame(
            traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
            selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
            tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
        )
    )

    private val followableViewModels = mutableListOf<NativeMapViewModel>()

    private val viewing = MutableStateFlow<AircraftRepo.MapViewingState?>(null)

    /** How many selections the provider was asked for, the newest one's generation. */
    private var selections = 0L

    /** With what the map's state is built from, so following shows in it, and its own scope on virtual time. */
    private fun TestScope.followableViewModel(): NativeMapViewModel {
        every { provider.frames } returns providerFrames
        every { provider.select(any()) } answers { ++selections }
        every { provider.state } returns viewing
        every { aircraftRepo.cachedByHex(any()) } returns flowOf(null)
        every { upgradeRepo.upgradeInfo } returns flowOf(mockk(relaxed = true))
        every { mapSettings.nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { mapSettings.labelFields } returns storedLabelFields
        every { mapSettings.isAllTracksEnabled } returns setting(false)
        every { mapSettings.isPredictedPathEnabled } returns setting(false)
        every { mapSettings.isMilitaryHighlightEnabled } returns setting(true)
        every { mapSettings.isWatchHighlightEnabled } returns setting(true)
        every { mapSettings.enabledOverlays } returns setting(emptySet())
        return createViewModel(TestDispatcherProvider(UnconfinedTestDispatcher(testScheduler))).also { vm ->
            followableViewModels += vm
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        }
    }

    // The camera sampling never ends on its own, the test's end would wait for it
    private fun followTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            followableViewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private fun TestScope.eventsOf(vm: NativeMapViewModel): List<NativeMapEvents> {
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return events
    }

    private fun List<NativeMapEvents>.cameras() = filterIsInstance<NativeMapEvents.MoveCamera>().map { it.camera }

    private fun List<NativeMapEvents>.peeks() = filterIsInstance<NativeMapEvents.PeekSheet>()

    private val NativeMapViewModel.following: Boolean
        get() = state.value.shouldNotBeNull().toggles.follow

    private fun cachedAt(hex: String, lat: Double, lon: Double) {
        every { aircraftRepo.cache } returns MutableStateFlow(
            mapOf(
                hex to FakeAircraft(
                    hex = hex,
                    location = mockk<Location> {
                        every { latitude } returns lat
                        every { longitude } returns lon
                    },
                )
            )
        )
    }

    private val cachedCamera = MapOptions.Camera(lat = 50.1, lon = 8.6, zoom = 9.0)

    @Test
    fun `an aircraft to follow when the map opens is followed with its sheet at the peek`() = followTest {
        cachedAt("CCCCCC", lat = 50.1, lon = 8.6)
        mapRequests.publish(MapOptions.focus("CCCCCC").copy(follow = true))
        val viewModel = followableViewModel()
        val events = eventsOf(viewModel)

        viewModel.init()

        viewModel.state.value.shouldNotBeNull().selection shouldBe NativeMapViewModel.Selected.Aircraft("CCCCCC")
        viewModel.following shouldBe true
        events.peeks() shouldBe listOf(NativeMapEvents.PeekSheet(NativeMapViewModel.Selected.Aircraft("CCCCCC")))
        // Where the map opens, not a move
        viewModel.initialCamera.value shouldBe cachedCamera
        events.cameras() shouldBe emptyList()
    }

    @Test
    fun `an aircraft asked for when the map opens without follow is not followed`() = followTest {
        cachedAt("CCCCCC", lat = 50.1, lon = 8.6)
        mapRequests.publish(MapOptions.focus("CCCCCC"))
        val viewModel = followableViewModel()
        val events = eventsOf(viewModel)

        viewModel.init()

        viewModel.following shouldBe false
        events.peeks() shouldBe emptyList()
        viewModel.initialCamera.value shouldBe cachedCamera
    }

    @Test
    fun `an aircraft to follow while the map runs is followed without moving to its cached position`() = followTest {
        cachedAt("CCCCCC", lat = 50.1, lon = 8.6)
        val viewModel = followableViewModel()
        val events = eventsOf(viewModel)
        viewModel.init()

        mapRequests.publish(MapOptions.focus("CCCCCC").copy(follow = true))

        viewModel.following shouldBe true
        events.peeks() shouldBe listOf(NativeMapEvents.PeekSheet(NativeMapViewModel.Selected.Aircraft("CCCCCC")))
        events.cameras() shouldBe emptyList()
    }

    @Test
    fun `a camera in a request to follow is still where the map goes`() = followTest {
        cachedAt("CCCCCC", lat = 50.1, lon = 8.6)
        val viewModel = followableViewModel()
        val events = eventsOf(viewModel)
        viewModel.init()
        val camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 7.0)

        mapRequests.publish(MapOptions.focus("CCCCCC").copy(camera = camera, follow = true))

        events.cameras() shouldBe listOf(camera)
        events.filterIsInstance<NativeMapEvents.MoveCamera>().single().followJumpOf shouldBe null
        viewModel.following shouldBe true
    }

    @Test
    fun `a request without follow while the map runs ends following and moves to the cached position`() = followTest {
        cachedAt("CCCCCC", lat = 50.1, lon = 8.6)
        val viewModel = followableViewModel()
        val events = eventsOf(viewModel)
        viewModel.init()
        mapRequests.publish(MapOptions.focus("CCCCCC").copy(follow = true))

        mapRequests.publish(MapOptions.focus("CCCCCC"))

        viewModel.following shouldBe false
        events.peeks().size shouldBe 1
        events.cameras() shouldBe listOf(cachedCamera)
    }

    // Replaying an aircraft that is not live

    private val zone = ZoneId.systemDefault()
    private val earlierDay = LocalDate.of(2026, 10, 1)
    private val newestDay = earlierDay.plusDays(1)

    private fun noonOf(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private val passedAt = noonOf(earlierDay) + 60_000

    private val replayRequest = MapOptions.focus("CCCCCC").copy(follow = true, replayAt = passedAt)

    /** Seen for two minutes around noon on [earlierDay] at 48° north, and on [newestDay] at 52°. */
    private fun withHistory(hex: String, offered: Boolean = true): AircraftHistoryTracks.Track {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasAircraftHistory } returns true
            every { offersAircraftHistory } returns offered
        }
        val points = listOf(earlierDay to 48.0, newestDay to 52.0).flatMap { (day, latitude) ->
            listOf(0L, 60_000, 120_000).map { TrailPoint(latitude, 8.0, 35_000.0, noonOf(day) + it) }
        }
        val track = AircraftHistoryTracks.Track(
            points = points,
            maxGapMs = 300_000,
            from = noonOf(earlierDay) - 3_600_000,
            until = noonOf(newestDay) + 3_600_000,
        )
        coEvery { provider.loadHistory(hex) } returns track
        return track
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

    /** The provider's answer for the newest selection, or for the one [selectionGeneration] names. */
    private fun answer(hex: String, live: Boolean, selectionGeneration: Long = selections) {
        providerFrames.value = providerFrames.value.copy(
            selectedHex = hex,
            selected = plane(hex).takeIf { live },
            selectedMissing = hex.takeUnless { live },
            selectionGeneration = selectionGeneration,
            selectionAnswered = true,
        )
    }

    /** [options] asked for when the map opens or, [whileRunning], once it runs. */
    private fun TestScope.requestedViewModel(options: MapOptions, whileRunning: Boolean): NativeMapViewModel {
        if (!whileRunning) mapRequests.publish(options)
        val viewModel = followableViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.historyView.collect {} }
        viewModel.init()
        if (whileRunning) mapRequests.publish(options)
        return viewModel
    }

    private fun TestScope.navEventsOf(vm: NativeMapViewModel): List<NavEvent> {
        val events = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navEvents.toList(events) }
        return events
    }

    private fun List<NativeMapEvents>.historyNotes() =
        filter { it is NativeMapEvents.HistoryUnavailable || it == NativeMapEvents.HistoryEmpty }

    private fun NativeMapViewModel.shouldShowPassedHistory(events: List<NativeMapEvents>) {
        val history = historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe passedAt
        history.playing shouldBe false
        // The fit is for the day it passed on, not the newest day
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 48.0
    }

    @Test
    fun `an aircraft to replay when the map opens that is not live opens its history where it passed`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = false)
        val events = eventsOf(viewModel)
        viewModel.historyView.value shouldBe null

        answer("CCCCCC", live = false)

        viewModel.shouldShowPassedHistory(events)
    }

    @Test
    fun `an aircraft to replay while the map runs that is not live opens its history where it passed`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(viewModel)
        viewModel.historyView.value shouldBe null

        answer("CCCCCC", live = false)

        viewModel.shouldShowPassedHistory(events)
    }

    @Test
    fun `a replay time without a position in the history opens it at its newest positions`() = followTest {
        withHistory("CCCCCC")
        val unseenAt = noonOf(earlierDay) + 6 * 3_600_000
        val viewModel = requestedViewModel(replayRequest.copy(replayAt = unseenAt), whileRunning = true)

        answer("CCCCCC", live = false)

        val history = viewModel.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe noonOf(newestDay)
    }

    @Test
    fun `an aircraft to replay when the map opens that is live is followed instead`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = false)

        answer("CCCCCC", live = true)
        // Decided on the first answer, a later one for the same selection changes nothing
        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        viewModel.following shouldBe true
        coVerify(exactly = 0) { provider.loadHistory(any()) }
    }

    @Test
    fun `an aircraft to replay while the map runs that is live is followed instead`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)

        answer("CCCCCC", live = true)

        viewModel.historyView.value shouldBe null
        viewModel.following shouldBe true
        coVerify(exactly = 0) { provider.loadHistory(any()) }
    }

    @Test
    fun `frames before the answer do not open the history`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = false)

        providerFrames.value = providerFrames.value.copy(selectedHex = "CCCCCC", selectionGeneration = selections)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }

        answer("CCCCCC", live = false)

        viewModel.historyView.value.shouldNotBeNull()
    }

    @Test
    fun `auto replay waits for the answer even when old traffic still draws the aircraft`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        // The new selection's first frame: no answer for it yet, the traffic from before still draws the aircraft
        providerFrames.value = providerFrames.value.copy(
            selectedHex = "CCCCCC",
            selected = plane("CCCCCC"),
            selectedDetails = null,
            selectedMissing = null,
            selectionGeneration = selections,
        )
        viewModel.historyView.value shouldBe null

        // The answer for this selection leaves it out
        answer("CCCCCC", live = false)

        viewModel.shouldShowPassedHistory(events)
    }

    @Test
    fun `an answer for an earlier selection of the same aircraft does not open the history`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(MapOptions.focus("CCCCCC").copy(follow = true), whileRunning = true)
        answer("CCCCCC", live = false)

        // The frames still hold the earlier selection's answer
        mapRequests.publish(replayRequest)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }

        answer("CCCCCC", live = false)

        viewModel.historyView.value.shouldNotBeNull()
    }

    @Test
    fun `a request to follow without a replay time opens no history for an aircraft that is not live`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(MapOptions.focus("CCCCCC").copy(follow = true), whileRunning = true)

        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        viewModel.following shouldBe true
        coVerify(exactly = 0) { provider.loadHistory(any()) }
    }

    @Test
    fun `without history access when the map opens nothing opens and no upgrade is offered`() = followTest {
        withHistory("CCCCCC", offered = false)
        val viewModel = requestedViewModel(replayRequest, whileRunning = false)
        val events = eventsOf(viewModel)
        val navEvents = navEventsOf(viewModel)

        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
        navEvents shouldBe emptyList()
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `without history access while the map runs nothing opens and no upgrade is offered`() = followTest {
        withHistory("CCCCCC", offered = false)
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(viewModel)
        val navEvents = navEventsOf(viewModel)

        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
        navEvents shouldBe emptyList()
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `a history that fails to load on its own says nothing`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } throws IOException("offline")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        answer("CCCCCC", live = false)

        coVerify(exactly = 1) { provider.loadHistory("CCCCCC") }
        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `an empty history opened on its own says nothing`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } returns AircraftHistoryTracks.Track(
            points = emptyList(),
            maxGapMs = 300_000,
            from = noonOf(earlierDay),
            until = noonOf(newestDay),
        )
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        answer("CCCCCC", live = false)

        coVerify(exactly = 1) { provider.loadHistory("CCCCCC") }
        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `another request before the answer drops the replay`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        val replaySelection = selections

        mapRequests.publish(MapOptions.focus("CCCCCC").copy(follow = true))
        answer("CCCCCC", live = false, selectionGeneration = replaySelection)
        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
    }

    @Test
    fun `opening the history by hand before the answer drops the replay`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)
        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull().day.date shouldBe newestDay
        viewModel.closeHistory()

        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 1) { provider.loadHistory(any()) }
    }

    @Test
    fun `an answer after the follow's wait does not open the history`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = false)

        advanceTimeBy(8_001)
        answer("CCCCCC", live = false)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
    }

    @Test
    fun `an answer within the follow's wait opens the history`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(replayRequest, whileRunning = true)

        advanceTimeBy(7_900)
        answer("CCCCCC", live = false)

        viewModel.historyView.value.shouldNotBeNull()
    }

    // Replaying a window

    private val earlierWindow = MapOptions.ReplayWindow(from = noonOf(earlierDay) + 90_000, until = noonOf(earlierDay) + 3_600_000)

    private val windowRequest = MapOptions.focus("CCCCCC").copy(follow = true, replayWindow = earlierWindow)

    private fun NativeMapViewModel.shouldShowWindow(events: List<NativeMapEvents>) {
        val history = historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        // Between two kept points, the first time in the window it was seen
        history.cursor shouldBe earlierWindow.from
        history.playing shouldBe false
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 48.0
    }

    @Test
    fun `a window asked for when the map opens shows the history there, also for a live aircraft`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(windowRequest, whileRunning = false)
        val events = eventsOf(viewModel)

        answer("CCCCCC", live = true)

        viewModel.shouldShowWindow(events)
        events.peeks() shouldBe listOf(NativeMapEvents.PeekSheet(NativeMapViewModel.Selected.Aircraft("CCCCCC")))
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `a window asked for while the map runs shows the history there, also for a live aircraft`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        answer("CCCCCC", live = true)

        viewModel.shouldShowWindow(events)
        events.peeks() shouldBe listOf(NativeMapEvents.PeekSheet(NativeMapViewModel.Selected.Aircraft("CCCCCC")))
    }

    @Test
    fun `a window for an aircraft that is not live shows the history there`() = followTest {
        withHistory("CCCCCC")
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        answer("CCCCCC", live = false)

        viewModel.shouldShowWindow(events)
        coVerify(exactly = 1) { provider.loadHistory("CCCCCC") }
    }

    @Test
    fun `a window without positions opens the history at the nearest one`() = followTest {
        withHistory("CCCCCC")
        val unseen = MapOptions.ReplayWindow(from = noonOf(earlierDay) + 3 * 3_600_000, until = noonOf(earlierDay) + 4 * 3_600_000)
        val viewModel = requestedViewModel(windowRequest.copy(replayWindow = unseen), whileRunning = true)

        val history = viewModel.historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe noonOf(earlierDay) + 120_000
    }

    @Test
    fun `a window whose history fails to load says so`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } throws IOException("offline")
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(
            NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.FAILED)
        )
    }

    @Test
    fun `a window whose history is empty says so`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } returns AircraftHistoryTracks.Track(
            points = emptyList(),
            maxGapMs = 300_000,
            from = noonOf(earlierDay),
            until = noonOf(newestDay),
        )
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(NativeMapEvents.HistoryEmpty)
    }

    @Test
    fun `a window with the viewing allowance used up says the limit is reached`() = followTest {
        withHistory("CCCCCC")
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(noonOf(newestDay)))
        )
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
        events.historyNotes() shouldBe listOf(
            NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        )
    }

    @Test
    fun `a window the server refuses for the daily limit says the limit is reached`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } throws
            ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429)
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(
            NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        )
    }

    @Test
    fun `a window the server locks says so`() = followTest {
        withHistory("CCCCCC")
        coEvery { provider.loadHistory("CCCCCC") } throws ServerApiException(code = ServerCodes.TIER_RESTRICTED, status = 403)
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(
            NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)
        )
    }

    @Test
    fun `a window without history access offers the upgrade`() = followTest {
        withHistory("CCCCCC", offered = false)
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)
        val navEvents = navEventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
        navEvents shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `a window without any history offered does nothing`() = followTest {
        withHistory("CCCCCC", offered = false)
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasAircraftHistory } returns false
            every { offersAircraftHistory } returns false
        }
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)
        val navEvents = navEventsOf(viewModel)

        viewModel.historyView.value shouldBe null
        coVerify(exactly = 0) { provider.loadHistory(any()) }
        navEvents shouldBe emptyList()
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `a second window for the same aircraft while the first still loads opens the second`() = followTest {
        val track = withHistory("CCCCCC")
        // Like the provider: no new load for the aircraft until the cancelled one has unwound
        val unwound = CompletableDeferred<Unit>()
        var calls = 0
        var loadOut = false
        coEvery { provider.loadHistory("CCCCCC") } coAnswers {
            calls++
            when {
                calls == 1 -> {
                    loadOut = true
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { unwound.await() }
                        loadOut = false
                    }
                }

                loadOut -> null
                else -> track
            }
        }
        val viewModel = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(viewModel)
        val later = MapOptions.ReplayWindow(from = noonOf(newestDay) + 90_000, until = noonOf(newestDay) + 3_600_000)

        mapRequests.publish(windowRequest.copy(replayWindow = later))
        viewModel.historyView.value shouldBe null
        unwound.complete(Unit)

        val history = viewModel.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe later.from
        events.historyNotes() shouldBe emptyList()
    }

    // Label fields

    private fun labelAccess(vararg allowed: String) = mockk<AccessState>(relaxed = true) {
        every { mapLabelFields } returns allowed.toSet()
    }

    @Test
    fun `label data is asked for only while the server allows the field`() = followTest {
        storedLabelFields.value = MapLabelFields(flag = true, registration = true, airline = true)
        val viewModel = followableViewModel()
        viewModel.init()
        val shown = { viewModel.state.value.shouldNotBeNull().toggles.shownLabelFields }

        lastFilter().labelFields shouldBe emptyList()
        shown() shouldBe MapLabelFields()

        access.value = labelAccess("registration", "airline", "flag")
        lastFilter().labelFields shouldBe listOf("registration", "airline")
        shown() shouldBe MapLabelFields(flag = true, registration = true, airline = true)

        access.value = labelAccess("flag")
        lastFilter().labelFields shouldBe emptyList()
        shown() shouldBe MapLabelFields(flag = true)

        access.value = labelAccess("registration", "airline", "flag")
        lastFilter().labelFields shouldBe listOf("registration", "airline")
        shown() shouldBe MapLabelFields(flag = true, registration = true, airline = true)

        coVerify(exactly = 0) { mapSettings.setLabelField(any(), any()) }
    }

    @Test
    fun `an access update with the same label fields applies no new filter`() = followTest {
        storedLabelFields.value = MapLabelFields(registration = true, airline = true)
        access.value = labelAccess("registration", "airline")
        val viewModel = followableViewModel()
        viewModel.init()
        val filters = mutableListOf<MapAircraftProvider.Filter>()
        verify { provider.setFilter(capture(filters)) }
        val before = filters.size
        filters.last().labelFields shouldBe listOf("registration", "airline")

        // Like a new usage count, the same list in a new policy
        access.value = labelAccess("registration", "airline")

        filters.clear()
        verify { provider.setFilter(capture(filters)) }
        filters.size shouldBe before
        viewModel.state.value.shouldNotBeNull().toggles.shownLabelFields shouldBe MapLabelFields(registration = true, airline = true)
    }

    // Recent flights

    private fun legsAccess(history: Boolean = false) = mockk<AccessState>(relaxed = true) {
        every { hasHistoryLegs } returns true
        every { offersHistoryLegs } returns true
        every { hasAircraftHistory } returns history
        every { offersAircraftHistory } returns history
    }

    @Test
    fun `the expanded sheet of a selected aircraft asks for its flights once`() = followTest {
        access.value = legsAccess()
        val viewModel = followableViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.recentFlights.collect {} }
        viewModel.init()
        mapRequests.publish(MapOptions.focus("CCCCCC"))
        coVerify(exactly = 0) { legsRepo.legs(any()) }

        viewModel.onRecentFlightsVisible(true)

        coVerify(exactly = 1) { legsRepo.legs(any()) }
        coVerify(exactly = 1) { legsRepo.legs("CCCCCC") }
        viewModel.recentFlights.value shouldBe RecentFlightsUiState.Empty
    }

    @Test
    fun `an open history asks for no flights, closing it does`() = followTest {
        withHistory("CCCCCC")
        access.value = legsAccess(history = true)
        val viewModel = requestedViewModel(MapOptions.focus("CCCCCC"), whileRunning = true)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.recentFlights.collect {} }
        viewModel.openHistory()
        viewModel.historyView.value.shouldNotBeNull()

        viewModel.onRecentFlightsVisible(true)

        coVerify(exactly = 0) { legsRepo.legs(any()) }

        viewModel.closeHistory()

        coVerify(exactly = 1) { legsRepo.legs("CCCCCC") }
    }

    @Test
    fun `all flights opens the selected aircraft's flights, named by its registration first`() = followTest {
        access.value = legsAccess()
        val viewModel = followableViewModel()
        val navEvents = navEventsOf(viewModel)
        viewModel.init()
        mapRequests.publish(MapOptions.focus("CCCCCC"))
        answer("CCCCCC", live = true)
        providerFrames.value = providerFrames.value.copy(
            selectedDetails = FakeAircraft(hex = "CCCCCC", registration = "D-AIUA", callsign = "DLH4AB"),
        )
        viewModel.state.value.shouldNotBeNull().details.shouldNotBeNull().registration shouldBe "D-AIUA"

        viewModel.openAllFlights()

        navEvents shouldBe listOf(NavEvent.GoTo(DestinationAircraftFlights(hex = "CCCCCC", label = "D-AIUA")))
    }

    @Test
    fun `all flights of an aircraft without registration is named by its callsign, without either by nothing`() = followTest {
        access.value = legsAccess()
        val viewModel = followableViewModel()
        val navEvents = navEventsOf(viewModel)
        viewModel.init()
        mapRequests.publish(MapOptions.focus("CCCCCC"))
        answer("CCCCCC", live = true)
        providerFrames.value = providerFrames.value.copy(
            selectedDetails = FakeAircraft(hex = "CCCCCC", registration = null, callsign = "DLH4AB"),
        )

        viewModel.openAllFlights()

        providerFrames.value = providerFrames.value.copy(
            selectedDetails = FakeAircraft(hex = "CCCCCC", registration = null, callsign = null),
        )
        viewModel.openAllFlights()

        navEvents shouldBe listOf(
            NavEvent.GoTo(DestinationAircraftFlights(hex = "CCCCCC", label = "DLH4AB")),
            NavEvent.GoTo(DestinationAircraftFlights(hex = "CCCCCC", label = null)),
        )
    }
}

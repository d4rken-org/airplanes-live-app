package eu.darken.apl.map.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.accessField
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryAction
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryView
import eu.darken.apl.map.ui.NativeMapViewModel.Selected
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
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
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.IdentityHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * A flight row's replay, see [NativeMapViewModel.openFlight] and [MapOptions.replayLeg]. Fakes as in
 * [CheckedOpeningNavigationRegressionTest]; [FakeTracksServer.fly] gives three positions a minute apart.
 */
class NativeMapViewModelFlightReplayTest : BaseTest() {

    private val zone = ZoneId.systemDefault()
    private val earlierDay = LocalDate.of(2026, 10, 1)
    private val newestDay = earlierDay.plusDays(1)

    private fun noonOf(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private val now = noonOf(newestDay) + 2 * HOUR

    private val serverClock = ServerClock(object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }).apply { noteServerTime(now) }

    /** The first time the history keeps. */
    private val kept = aircraftHistoryWindow(serverClock.now()).from

    private val flownAt = noonOf(newestDay)

    /** A flight as [FakeTracksServer.fly] flies it from [firstAt] when [points] is 3. */
    private fun leg(
        hex: String = "AAAAAA",
        firstAt: Long = flownAt,
        points: Int = 3,
        departureAt: Long = firstAt - 5 * MINUTE,
        revision: String = "r1",
    ) = MapOptions.ReplayLeg(
        hex = hex,
        revision = revision,
        firstAt = firstAt,
        lastAt = firstAt + 2 * MINUTE,
        pointCount = points,
        departureAt = departureAt,
    )

    private fun request(leg: MapOptions.ReplayLeg, camera: MapOptions.Camera? = null) =
        MapOptions.focus(leg.hex).copy(replayLeg = leg, camera = camera)

    private val mapRequests = MapRequests()
    private val providerFrames = MutableStateFlow(
        MapAircraftProvider.Frame(
            traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selectedHex = null, selected = null,
            selectedDetails = null, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
            tracks = null, viewport = null, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
        )
    )
    private var liveActive = 0
    private var liveStarts = 0
    private var selections = 0L
    private val viewing = MutableStateFlow<AircraftRepo.MapViewingState?>(null)
    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns flow {
            liveActive++
            liveStarts++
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
    private var watchLimit: Flow<WatchLimit> = flowOf(WatchLimit(count = 0, max = null))
    private val watchRepo = mockk<WatchRepo>(relaxed = true) {
        every { watches } returns MutableStateFlow(emptyList())
        every { limit } answers { watchLimit }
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

    private val server = FakeTracksServer()
    private val store = HistoryStore(serverClock)
    private val realSources = AircraftSource.Factory(server.repo, store, accessRepo, serverClock)
    private val aircraftSources = mockk<AircraftSource.Factory> {
        every { create(any(), any(), any(), any(), any()) } answers {
            realSources.create(firstArg(), secondArg(), thirdArg(), arg(3), arg(4))
        }
    }

    private val creator = mockk<LocationWatchCreator>(relaxed = true) {
        every { isAllowedNow() } returns true
        coEvery { labelFor(any(), any()) } returns "Somewhere"
    }

    /** Hex to revision, one per refresh after a mismatch. */
    private val refreshes = mutableListOf<Pair<String, String>>()
    private val refreshAnswer = CompletableDeferred<LegsResult>()
    private val flightLegsRepo = mockk<FlightLegsRepo> {
        coEvery { refreshAfterMismatch(any(), any()) } coAnswers {
            refreshes += firstArg<String>() to secondArg<String>()
            refreshAnswer.await()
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

    private fun accessOf(
        legsListed: Boolean = true,
        legsEntitled: Boolean = true,
        tracksEntitled: Boolean = true,
    ) = mockk<AccessState>(relaxed = true) {
        every { hasAircraftHistory } returns true
        every { offersAircraftHistory } returns true
        every { hasHistoryTracks } returns true
        every { offersHistoryTracks } returns tracksEntitled
        every { hasHistoryLegs } returns legsListed
        every { offersHistoryLegs } returns (legsListed && legsEntitled)
    }

    private fun offering() {
        access.value = accessOf()
    }

    private val viewModels = mutableListOf<NativeMapViewModel>()

    private fun TestScope.viewModel(
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
        shown: Boolean = true,
        requestCoordinator: RequestCoordinator = mockk(relaxed = true),
    ): NativeMapViewModel {
        val vm = NativeMapViewModel(
            dispatcherProvider = TestDispatcherProvider(dispatcher),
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
            locationWatchCreator = creator,
            airportRepo = mockk(relaxed = true),
            sessionManager = mockk<SessionManager> { every { state } returns MutableStateFlow(SessionState.Unknown) },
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
            watchAreaSources = mockk(relaxed = true),
            requestCoordinator = requestCoordinator,
            predictedPathRepo = mockk(relaxed = true),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = flightLegsRepo,
            statsLegsLoaders = FakeStatsLegs().factory,
        )
        viewModels += vm
        publishedReplays.getOrPut(mapFramesOf(vm)) { mutableListOf() }
        if (shown) show(vm)
        return vm
    }

    /** The screen: its state, which collects the frames, and the history's overlays. */
    private fun TestScope.show(vm: NativeMapViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
    }

    // The camera sampling never ends on its own, the test's end would wait for it
    private fun historyTest(body: suspend TestScope.() -> Unit) = runTest {
        // Where the map changes what it shows: the replay StateFlow conflates two replacements into one
        mockkConstructor(MapFrames::class, recordPrivateCalls = true)
        every { anyConstructed<MapFrames>()["show"](allAny<MapFrames.Replay>()) } answers {
            // MockK 1.13.17: self here isn't the constructed MapFrames; each test has one view model
            val frames = mapFramesOf(viewModels.single())
            callOriginal()
            val replay = firstArg<MapFrames.Replay?>()
            val before = lastShown.put(frames, replay)
            if (replay != null && replay !== before) {
                publishedReplays.getOrPut(frames) { mutableListOf() } +=
                    PublishedReplay(replay, replay.hex, replay.state.value.cursor)
            }
            Unit
        }
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
            unmockkConstructor(MapFrames::class)
        }
    }

    private fun TestScope.eventsOf(vm: NativeMapViewModel): List<NativeMapEvents> {
        val events = mutableListOf<NativeMapEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.toList(events) }
        return events
    }

    private fun TestScope.viewsOf(vm: NativeMapViewModel): List<HistoryView?> {
        val views = mutableListOf<HistoryView?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect { views += it } }
        return views
    }

    private fun mapFramesOf(vm: NativeMapViewModel): MapFrames = vm.accessField("mapFrames") as MapFrames

    /** A replay as it was published, [hex] and [cursor] at that moment. */
    private class PublishedReplay(val replay: MapFrames.Replay, val hex: String?, val cursor: Long)

    /**
     * Each map's published replays in order, see [historyTest]. Showing another instance publishes, also with equal
     * hex and cursor; showing the one already shown again doesn't.
     */
    private val publishedReplays = IdentityHashMap<MapFrames, MutableList<PublishedReplay>>()
    private val lastShown = IdentityHashMap<MapFrames, MapFrames.Replay?>()

    private fun List<NativeMapEvents>.unavailable() = filterIsInstance<NativeMapEvents.HistoryUnavailable>().map { it.reason }

    private val NativeMapViewModel.current: NativeMapViewModel.State
        get() = state.value.shouldNotBeNull()

    private fun TestScope.loadAll() {
        repeat(20) { server.permit() }
        runCurrent()
    }

    /** Opened once, paused at [leg]'s departure on that local day, with [leg]'s aircraft highlighted and selected. */
    private fun NativeMapViewModel.shouldShowOnly(leg: MapOptions.ReplayLeg, views: List<HistoryView?>) {
        val shown = historyView.value.shouldNotBeNull()
        shown.hex shouldBe leg.hex
        shown.day.date shouldBe Instant.ofEpochMilli(leg.departureAt).atZone(zone).toLocalDate()
        shown.cursor shouldBe leg.departureAt
        shown.playing shouldBe false
        current.selection shouldBe Selected.Aircraft(leg.hex)
        withClue("another history was published on the way") {
            val replays = publishedReplays[mapFramesOf(this)].shouldNotBeNull()
            replays.map { it.hex to it.cursor } shouldBe listOf(leg.hex to leg.departureAt)
            replays.single().replay shouldBeSameInstanceAs mapFramesOf(this).replay.value
            views.filterNotNull().map { it.hex to it.cursor }.distinct() shouldBe listOf(leg.hex to leg.departureAt)
        }
    }

    // Opening through a map request

    @Test
    fun `a flight row's request opens its history paused at the departure`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        val leg = leg()

        mapRequests.publish(request(leg))
        loadAll()

        vm.shouldShowOnly(leg, views)
        events.unavailable().shouldBeEmpty()
        refreshes.shouldBeEmpty()
    }

    @Test
    fun `a departure on the day before the flight's first position opens on that day`() = historyTest {
        offering()
        val midnight = newestDay.atStartOfDay(zone).toInstant().toEpochMilli()
        server.fly("AAAAAA", midnight + 5 * MINUTE)
        val vm = viewModel()
        vm.init()
        val views = viewsOf(vm)
        val leg = leg(firstAt = midnight + 5 * MINUTE, departureAt = midnight - 10 * MINUTE)

        mapRequests.publish(request(leg))
        loadAll()

        vm.shouldShowOnly(leg, views)
        vm.historyView.value.shouldNotBeNull().day.date shouldBe earlierDay
    }

    @Test
    fun `a flight that changed is said so at once, its list is asked again once, and nothing opens`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        // Flown before the first opening loads, its hour may be the same
        server.fly("AAAAAA", flownAt + 30 * MINUTE)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        // One more position than the server has
        val changed = leg(points = 4, revision = "r1")

        mapRequests.publish(request(changed))
        loadAll()

        withClue("the event waits for the list's refresh") {
            refreshAnswer.isCompleted shouldBe false
            events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        }
        refreshes shouldBe listOf("AAAAAA" to "r1")
        views.filterNotNull().shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
        vm.current.historyAction shouldBe HistoryAction.READY

        // Another of its flights opens meanwhile, from the sheet
        val other = leg(firstAt = flownAt + 30 * MINUTE, revision = "r1")
        vm.openFlight(other)
        loadAll()
        vm.shouldShowOnly(other, views)
        withClue("said after the second opening") {
            events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        }
        val told = events.toList()

        refreshAnswer.complete(LegsResult.NotOffered)
        runCurrent()

        withClue("said after the first refresh completed") {
            events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        }
        events shouldBe told
        refreshes shouldBe listOf("AAAAAA" to "r1")
    }

    @Test
    fun `a flight starting where the history starts opens`() = historyTest {
        offering()
        server.fly("AAAAAA", kept)
        val vm = viewModel()
        vm.init()
        val views = viewsOf(vm)
        val leg = leg(firstAt = kept, departureAt = kept)

        mapRequests.publish(request(leg))
        loadAll()

        vm.shouldShowOnly(leg, views)
    }

    @Test
    fun `a flight starting before what the history keeps is changed without loading anything`() = historyTest {
        offering()
        server.fly("AAAAAA", kept - 1)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)

        mapRequests.publish(request(leg(firstAt = kept - 1, departureAt = kept - 1)))
        loadAll()

        server.requests.shouldBeEmpty()
        views.filterNotNull().shouldBeEmpty()
        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        refreshes shouldBe listOf("AAAAAA" to "r1")
    }

    @Test
    fun `a departure before what the history keeps is changed without loading, also with its positions kept`() = historyTest {
        offering()
        server.fly("AAAAAA", kept + 10 * MINUTE)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)

        mapRequests.publish(request(leg(firstAt = kept + 10 * MINUTE, departureAt = kept - 1)))
        loadAll()

        server.requests.shouldBeEmpty()
        views.filterNotNull().shouldBeEmpty()
        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        refreshes shouldBe listOf("AAAAAA" to "r1")
    }

    @Test
    fun `a first position before what the history keeps is changed without loading, also with a kept departure`() = historyTest {
        offering()
        server.fly("AAAAAA", kept - 1)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        val target = leg(firstAt = kept - 1, departureAt = kept, revision = "r5")
        withClue("precondition: only the first position is before what the history keeps") {
            (target.departureAt >= kept) shouldBe true
            (target.lastAt >= kept) shouldBe true
        }

        mapRequests.publish(request(target))
        loadAll()

        server.requests.shouldBeEmpty()
        verify(exactly = 0) { aircraftSources.create(any(), any(), any(), any(), any()) }
        views.filterNotNull().shouldBeEmpty()
        publishedReplays[mapFramesOf(vm)].shouldNotBeNull().shouldBeEmpty()
        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        refreshes shouldBe listOf("AAAAAA" to "r5")
    }

    @Test
    fun `a used up viewing allowance says so and asks the list nothing`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(now + HOUR))
        )
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)

        mapRequests.publish(request(leg()))
        loadAll()

        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        views.filterNotNull().shouldBeEmpty()
        server.requests.shouldBeEmpty()
        refreshes.shouldBeEmpty()
    }

    @Test
    fun `history tracks not part of the tier say so and ask the list nothing`() = historyTest {
        access.value = accessOf(tracksEntitled = false)
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)

        mapRequests.publish(request(leg()))
        loadAll()

        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)
        views.filterNotNull().shouldBeEmpty()
        refreshes.shouldBeEmpty()
    }

    @Test
    fun `without listed flights the request is dropped, nothing else is shown instead`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        access.value = accessOf(legsListed = false)

        mapRequests.publish(request(leg()))
        loadAll()

        events.shouldBeEmpty()
        views.filterNotNull().shouldBeEmpty()
        server.requests.shouldBeEmpty()
        refreshes.shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.historyAction shouldBe HistoryAction.READY
    }

    @Test
    fun `listed flights not part of the tier say so, nothing else is shown instead`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        access.value = accessOf(legsEntitled = false)

        mapRequests.publish(request(leg()))
        loadAll()

        events shouldBe listOf(NativeMapEvents.HistoryUnavailable(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS))
        views.filterNotNull().shouldBeEmpty()
        server.requests.shouldBeEmpty()
        refreshes.shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    // Ownership

    @Test
    fun `of two flights tapped before the first took its hold only the second opens`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("AAAAAA", flownAt + 30 * MINUTE)
        // Launches wait until the scheduler runs them
        val vm = viewModel(StandardTestDispatcher(testScheduler))
        vm.init()
        runCurrent()
        vm.onAircraftTapped("AAAAAA")
        runCurrent()
        val views = viewsOf(vm)
        val first = leg()
        val second = leg(firstAt = flownAt + 30 * MINUTE)

        vm.openFlight(first)
        vm.openFlight(second)
        runCurrent()
        loadAll()

        vm.shouldShowOnly(second, views)
    }

    @Test
    fun `of two flights requested while the first loads only the second opens`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("DDDDDD", flownAt + 30 * MINUTE)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        server.gated = true
        mapRequests.publish(request(leg()))
        runCurrent()
        withClue("precondition: the first flight's opening holds the map") {
            vm.historyOpening.value shouldBe true
        }

        val second = leg(hex = "DDDDDD", firstAt = flownAt + 30 * MINUTE)
        mapRequests.publish(request(second))
        server.open()
        loadAll()

        vm.shouldShowOnly(second, views)
        events.unavailable().shouldBeEmpty()
    }

    @Test
    fun `a camera request replaces a flight still opening`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        server.gated = true
        mapRequests.publish(request(leg()))
        runCurrent()

        mapRequests.publish(MapOptions(camera = MapOptions.Camera(lat = 48.1, lon = 11.5, zoom = 8.0)))
        server.open()
        loadAll()

        views.filterNotNull().shouldBeEmpty()
        vm.historyOpening.value shouldBe false
        events.unavailable().shouldBeEmpty()
        vm.current.historyAction shouldBe null
    }

    @Test
    fun `a request for several aircraft replaces a flight still opening`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        server.gated = true
        mapRequests.publish(request(leg()))
        runCurrent()

        mapRequests.publish(MapOptions.focus(listOf("BBBBBB", "CCCCCC")))
        server.open()
        loadAll()

        views.filterNotNull().shouldBeEmpty()
        vm.historyOpening.value shouldBe false
        events.unavailable().shouldBeEmpty()
        vm.current.pinned shouldBe listOf("BBBBBB", "CCCCCC")
    }

    @Test
    fun `an open area editor is dropped for the flight`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        val views = viewsOf(vm)
        vm.onMapLongPressed(50.77, 6.08)
        withClue("precondition: the editor is open") { vm.areaDraft.value.shouldNotBeNull() }
        val leg = leg()

        mapRequests.publish(request(leg))
        loadAll()

        vm.areaDraft.value.shouldBeNull()
        vm.shouldShowOnly(leg, views)
    }

    @Test
    fun `an area editor still opening is dropped for the flight`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val limits = MutableSharedFlow<WatchLimit>(extraBufferCapacity = 1)
        watchLimit = limits
        val vm = viewModel()
        vm.init()
        val views = viewsOf(vm)
        vm.onMapLongPressed(50.77, 6.08)
        runCurrent()
        withClue("precondition: the editor waits for its limit lookup") {
            limits.subscriptionCount.value shouldBe 1
            vm.areaDraft.value.shouldBeNull()
        }
        val leg = leg()
        server.gated = true

        mapRequests.publish(request(leg))
        runCurrent()
        withClue("precondition: the flight still opens") {
            vm.historyOpening.value shouldBe true
            vm.historyView.value.shouldBeNull()
        }

        limits.tryEmit(WatchLimit(count = 0, max = null))
        runCurrent()
        withClue("the limit answered while the flight opens") {
            vm.areaDraft.value.shouldBeNull()
            vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
            vm.historyOpening.value shouldBe true
        }

        server.open()
        loadAll()

        vm.areaDraft.value.shouldBeNull()
        vm.shouldShowOnly(leg, views)
    }

    @Test
    fun `the pins stay pinned`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onSidebarAircraftLongClicked("BBBBBB")
        val views = viewsOf(vm)
        val leg = leg()

        mapRequests.publish(request(leg))
        loadAll()

        vm.shouldShowOnly(leg, views)
        vm.current.pinned shouldBe listOf("BBBBBB")
    }

    @Test
    fun `history waits while the flight opens and not after`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        server.gated = true

        mapRequests.publish(request(leg()))
        runCurrent()

        vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
        vm.current.historyAction shouldBe HistoryAction.LOADING

        server.open()
        loadAll()

        vm.historyView.value.shouldNotBeNull()
        vm.closeHistory()
        runCurrent()
        vm.current.historyAction shouldBe HistoryAction.READY
    }

    @Test
    fun `an ordinary history still loading doesn't publish after an expired flight of another aircraft`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("BBBBBB", kept - 1)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        val events = eventsOf(vm)
        val views = viewsOf(vm)
        server.gated = true
        vm.openHistory()
        runCurrent()
        withClue("precondition: A's ordinary history opening holds the map") {
            vm.historyOpening.value shouldBe true
            vm.historyView.value.shouldBeNull()
        }

        mapRequests.publish(request(leg(hex = "BBBBBB", firstAt = kept - 1, departureAt = kept - 1)))
        runCurrent()
        withClue("precondition: B's leg was accepted and failed its retention check") {
            events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
            vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        }
        server.open()
        loadAll()

        withClue("A's ordinary history published after B's expired leg") {
            views.filterNotNull().map { it.hex }.shouldBeEmpty()
        }
    }

    @Test
    fun `a flight of the same aircraft replacing its ordinary history keeps History loading`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        server.gated = true
        vm.openHistory()
        runCurrent()
        withClue("precondition: the ordinary opening loads") {
            vm.historyOpening.value shouldBe true
            vm.current.historyAction shouldBe HistoryAction.LOADING
        }

        vm.openFlight(leg())
        runCurrent()

        withClue("precondition: the flight's opening still holds the map, nothing shown") {
            vm.historyOpening.value shouldBe true
            vm.historyView.value.shouldBeNull()
        }
        withClue("History action while the flight's opening is still gated") {
            vm.current.historyAction shouldBe HistoryAction.LOADING
        }
    }

    @Test
    fun `a flight delayed before its opening holds the map doesn't replace the next flight`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("AAAAAA", flownAt + 30 * MINUTE)
        // Models the first flight's job being past its last cancellation check, e.g. on another Default thread: the
        // allowance check doesn't return before the second flight took its hold, and then returns normally
        var armed = false
        var delayed: Continuation<Boolean>? = null
        var allowanceChecks = 0
        val coordinator = mockk<RequestCoordinator>(relaxed = true) {
            coEvery { holdsAllowance(any()) } coAnswers {
                allowanceChecks++
                if (armed) {
                    armed = false
                    suspendCoroutine { delayed = it }
                } else {
                    false
                }
            }
        }
        val vm = viewModel(requestCoordinator = coordinator)
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        val views = viewsOf(vm)
        val first = leg()
        val second = leg(firstAt = flownAt + 30 * MINUTE)

        armed = true
        vm.openFlight(first)
        runCurrent()
        withClue("precondition: the first flight is delayed in its allowance check") {
            delayed.shouldNotBeNull()
            vm.historyOpening.value shouldBe false
        }

        server.gated = true
        vm.openFlight(second)
        runCurrent()
        withClue("precondition: the second flight holds the map") {
            allowanceChecks shouldBe 2
            vm.historyOpening.value shouldBe true
        }

        delayed!!.resume(false)
        runCurrent()
        server.open()
        loadAll()

        withClue("the second flight's history after the first resumed late (published: ${views.filterNotNull().map { it.hex to it.cursor }})") {
            vm.historyView.value?.cursor shouldBe second.departureAt
        }
        vm.shouldShowOnly(second, views)
    }

    // Over a history shown

    @Test
    fun `a changed flight of another aircraft over a history ends that history with its aircraft selected live`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("BBBBBB", flownAt + 30 * MINUTE)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        mapRequests.publish(request(leg()))
        loadAll()
        withClue("precondition: A's history is shown") {
            vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
            vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
        }
        val changed = leg(hex = "BBBBBB", firstAt = flownAt + 30 * MINUTE, points = 4)
        server.gated = true

        mapRequests.publish(request(changed))
        runCurrent()
        server.open()
        loadAll()

        withClue("precondition: B mismatched") {
            events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        }
        withClue("history still shown after B's mismatch") { vm.historyView.value?.hex.shouldBeNull() }
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
    }

    @Test
    fun `a flight requested over a history replaces it with its aircraft selected`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.fly("BBBBBB", flownAt + 30 * MINUTE)
        val vm = viewModel()
        vm.init()
        val events = eventsOf(vm)
        mapRequests.publish(request(leg()))
        loadAll()
        withClue("precondition: A's history is shown") {
            vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        }
        val other = leg(hex = "BBBBBB", firstAt = flownAt + 30 * MINUTE)

        mapRequests.publish(request(other))
        loadAll()

        val shown = vm.historyView.value.shouldNotBeNull()
        shown.hex shouldBe "BBBBBB"
        shown.cursor shouldBe other.departureAt
        shown.playing shouldBe false
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        events.unavailable().shouldBeEmpty()
    }

    // From the map's own sheet

    @Test
    fun `a row of the selected aircraft opens there, without navigating`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        val navEvents = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navEvents.toList(navEvents) }
        val views = viewsOf(vm)
        val leg = leg()

        vm.openFlight(leg)
        loadAll()

        vm.shouldShowOnly(leg, views)
        navEvents.shouldBeEmpty()
    }

    @Test
    fun `tapping the flight opening already changes nothing`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        val views = viewsOf(vm)
        val leg = leg()
        server.gated = true
        vm.openFlight(leg)
        runCurrent()
        val asked = server.requests.size

        vm.openFlight(leg)
        runCurrent()

        server.requests.size shouldBe asked
        server.open()
        loadAll()
        vm.shouldShowOnly(leg, views)
    }

    @Test
    fun `a row of another aircraft than the selected one is ignored`() = historyTest {
        offering()
        server.fly("BBBBBB", flownAt)
        val vm = viewModel()
        vm.init()
        vm.onAircraftTapped("AAAAAA")
        val events = eventsOf(vm)
        val views = viewsOf(vm)

        vm.openFlight(leg(hex = "BBBBBB"))
        loadAll()

        server.requests.shouldBeEmpty()
        views.filterNotNull().shouldBeEmpty()
        events.shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
        vm.current.historyAction shouldBe HistoryAction.READY
    }

    // Opening the map with it

    private val camera = MapOptions.Camera(lat = 48.1, lon = 11.5, zoom = 8.0)

    /** Its first allowance check suspends until [delayed] is resumed, later ones answer no hold. */
    private class DelayedAllowance {
        var delayed: Continuation<Boolean>? = null
        private var armed = true

        val coordinator = mockk<RequestCoordinator>(relaxed = true) {
            coEvery { holdsAllowance(any()) } coAnswers {
                if (armed) {
                    armed = false
                    suspendCoroutine { delayed = it }
                } else {
                    false
                }
            }
        }
    }

    @Test
    fun `a cold start opens the flight without live traffic in between`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val leg = leg()
        val allowance = DelayedAllowance()
        mapRequests.publish(request(leg, camera))
        val vm = viewModel(shown = false, requestCoordinator = allowance.coordinator)
        vm.init()
        vm.initialCamera.value shouldBe camera
        val views = viewsOf(vm)

        show(vm)
        runCurrent()
        withClue("precondition: the checked opening waits before it holds the map") {
            allowance.delayed.shouldNotBeNull()
            vm.historyOpening.value shouldBe false
        }
        withClue("live polling started before the flight's opening held the map") { liveStarts shouldBe 0 }

        allowance.delayed!!.resume(false)
        loadAll()

        vm.shouldShowOnly(leg, views)
        liveStarts shouldBe 0
    }

    @Test
    fun `a cold start the allowance check refuses goes live only after the refusal`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        val allowance = DelayedAllowance()
        mapRequests.publish(request(leg(), camera))
        val vm = viewModel(shown = false, requestCoordinator = allowance.coordinator)
        val events = eventsOf(vm)
        vm.init()
        val views = viewsOf(vm)

        show(vm)
        runCurrent()
        withClue("precondition: the allowance check is still out") {
            allowance.delayed.shouldNotBeNull()
            events.unavailable().shouldBeEmpty()
        }
        withClue("live polling started before the refusal") { liveStarts shouldBe 0 }

        allowance.delayed!!.resume(true)
        runCurrent()

        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        views.filterNotNull().shouldBeEmpty()
        server.requests.shouldBeEmpty()
        liveStarts shouldBe 1
        liveActive shouldBe 1
    }

    @Test
    fun `a cold start without a camera starts somewhere`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        mapRequests.publish(request(leg()))
        val vm = viewModel(shown = false)

        vm.init()

        vm.initialCamera.value.shouldNotBeNull()
    }

    @Test
    fun `a cold start holds the map from init on`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        mapRequests.publish(request(leg(), camera))
        val vm = viewModel(dispatcher = StandardTestDispatcher(testScheduler), shown = false)

        vm.init()

        // Before init's launched work runs, only its own hold can keep the map
        mapFramesOf(vm).accessField("hold").shouldNotBeNull()
    }

    @Test
    fun `a cold start with a changed flight goes live`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        mapRequests.publish(request(leg(points = 4), camera))
        val vm = viewModel(shown = false)
        val events = eventsOf(vm)
        vm.init()
        vm.initialCamera.value shouldBe camera
        val views = viewsOf(vm)

        show(vm)
        loadAll()

        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.FLIGHT_CHANGED)
        views.filterNotNull().shouldBeEmpty()
        liveActive shouldBe 1
        vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
    }

    @Test
    fun `a cold start the server refuses goes live`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(now + HOUR))
        )
        mapRequests.publish(request(leg(), camera))
        val vm = viewModel(shown = false)
        val events = eventsOf(vm)
        vm.init()
        vm.initialCamera.value shouldBe camera

        show(vm)
        loadAll()

        events.unavailable() shouldBe listOf(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)
        vm.historyView.value.shouldBeNull()
        liveActive shouldBe 1
    }

    @Test
    fun `a cold start without listed flights goes live`() = historyTest {
        access.value = accessOf(legsListed = false)
        server.fly("AAAAAA", flownAt)
        mapRequests.publish(request(leg(), camera))
        val vm = viewModel(shown = false)
        val events = eventsOf(vm)
        vm.init()
        vm.initialCamera.value shouldBe camera

        show(vm)
        loadAll()

        events.shouldBeEmpty()
        vm.historyView.value.shouldBeNull()
        server.requests.shouldBeEmpty()
        liveActive shouldBe 1
    }

    @Test
    fun `a cold start replaced while it opens goes live`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt)
        server.gated = true
        mapRequests.publish(request(leg(), camera))
        val vm = viewModel(shown = false)
        vm.init()
        vm.initialCamera.value shouldBe camera
        show(vm)
        runCurrent()
        withClue("precondition: the flight still opens") {
            vm.historyOpening.value shouldBe true
            liveActive shouldBe 0
        }

        mapRequests.publish(MapOptions(camera = MapOptions.Camera(lat = 50.0, lon = 8.0, zoom = 9.0)))
        runCurrent()

        liveActive shouldBe 1
        server.open()
        loadAll()
        vm.historyView.value.shouldBeNull()
        liveActive shouldBe 1
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
    }
}

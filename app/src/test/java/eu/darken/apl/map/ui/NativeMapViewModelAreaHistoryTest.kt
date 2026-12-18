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

/**
 * A location watch's area replayed from a map request: a [WatchAreaSource] session that keeps the live selection and
 * pins, and Full flight from it with the way back. Fakes as in [NativeMapViewModelTracksHistoryTest].
 */
class NativeMapViewModelAreaHistoryTest : BaseTest() {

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

    // Opening

    @Test
    fun `an area request opens the kept days paused on the picked hour's day with nothing highlighted, keeping the selection and pins`() = historyTest {
        offering()
        server.fly("AAAAAA", picked + 10 * MINUTE, latitude = 52.1)
        val vm = selectedViewModel("CCCCCC", pins = listOf("BBBBBB"))
        val events = eventsOf(vm)
        val selected = selections

        mapRequests.publish(areaRequest())
        runCurrent()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe picked
        history.playing shouldBe false
        history.hex shouldBe null
        history.airborneOnly shouldBe true
        history.aircraftCount shouldBe 1
        val source = areaSources.single()
        source.identity shouldBe identity
        source.window shouldBe ReplayWindow(kept, now)
        server.areaRequests.first().hour shouldBe picked

        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.pinned shouldBe listOf("BBBBBB")
        vm.current.details shouldBe null
        selections shouldBe selected
        sources.shouldBeEmpty()
        events.historyNotes() shouldBe emptyList()
        events.circleFits().single().aroundHistory.shouldNotBeNull().let { vm.isShowing(it) } shouldBe true
    }

    @Test
    fun `an area request while the map runs never passes through live polling`() = historyTest {
        offering()
        val vm = selectedViewModel("CCCCCC")
        liveCollections shouldBe 1
        server.gated = true

        mapRequests.publish(areaRequest())

        vm.historyView.value.shouldNotBeNull()
        liveActive shouldBe 0
        server.open()
        loadAll()
        liveCollections shouldBe 1
        liveActive shouldBe 0
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `an area request the map opens with shows the replay without live polling`() = historyTest {
        offering()
        server.gated = true
        mapRequests.publish(areaRequest())
        // Counted from the start: the screen inits the view model, then collects its state
        liveCollections shouldBe 0
        val vm = viewModel(screen = false)

        vm.init()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        runCurrent()

        vm.historyView.value.shouldNotBeNull().cursor shouldBe picked
        vm.initialCamera.value.shouldNotBeNull().let { it.lat to it.lon } shouldBe (52.0 to 8.0)
        liveActive shouldBe 0
        liveCollections shouldBe 0

        // The suspended page completes
        server.open()
        loadAll()

        vm.historyView.value.shouldNotBeNull().cursor shouldBe picked
        liveActive shouldBe 0
        liveCollections shouldBe 0
        vm.current.selection shouldBe null
    }

    @Test
    fun `an empty hour still fits the circle at once`() = historyTest {
        offering()
        server.gated = true
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)

        mapRequests.publish(areaRequest())

        vm.historyView.value.shouldNotBeNull().aircraftCount shouldBe 0
        events.circleFits().size shouldBe 1

        server.open()
        loadAll()
        vm.historyView.value.shouldNotBeNull().aircraftCount shouldBe 0
        events.circleFits().size shouldBe 1
    }

    @Test
    fun `a spring-forward day replays its 23 hours`() = historyTest {
        val berlin = ZoneId.of("Europe/Berlin")
        serverClock.noteServerTime(Instant.parse("2026-03-30T12:20:00Z").toEpochMilli())
        offering()
        server.gated = true
        val vm = viewModel().apply { init() }
        val afterJump = Instant.parse("2026-03-29T01:00:00Z").toEpochMilli()

        mapRequests.publish(areaRequest(at = afterJump, zoneId = berlin.id))

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe LocalDate.of(2026, 3, 29)
        history.cursor shouldBe afterJump
        history.day.start shouldBe Instant.parse("2026-03-28T23:00:00Z").toEpochMilli()
        history.day.end shouldBe Instant.parse("2026-03-29T22:00:00Z").toEpochMilli()
        history.day.end - history.day.start shouldBe 23 * HOUR
        areaSources.single().window shouldBe ReplayWindow(
            Instant.parse("2026-03-23T12:00:00Z").toEpochMilli(),
            Instant.parse("2026-03-30T12:20:00Z").toEpochMilli(),
        )
    }

    // Days

    private val oldestDay: LocalDate get() = Instant.ofEpochMilli(kept).atZone(zone).toLocalDate()

    @Test
    fun `the area replay's days are the kept days, a middle day steps both ways`() = historyTest {
        offering()
        val vm = viewModel().apply { init() }
        mapRequests.publish(areaRequest())
        loadAll()
        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe newestDay
            it.canGoBack shouldBe true
            it.canGoForward shouldBe false
            // The session ends at the time it opened
            it.shownStart shouldBe it.day.start
            it.shownEnd shouldBe now
        }

        vm.showHistoryDay(forward = false)
        loadAll()

        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe earlierDay
            it.canGoBack shouldBe true
            it.canGoForward shouldBe true
            it.shownStart shouldBe it.day.start
            it.shownEnd shouldBe it.day.end
        }
        val dates = mutableListOf(newestDay, earlierDay)
        while (vm.historyView.value.shouldNotBeNull().canGoBack) {
            vm.showHistoryDay(forward = false)
            loadAll()
            dates += vm.historyView.value.shouldNotBeNull().day.date
        }
        dates.reversed() shouldBe generateSequence(oldestDay) { it.plusDays(1) }.takeWhile { !it.isAfter(newestDay) }.toList()
    }

    @Test
    fun `stepping to another day while paused loads only the hour shown on it`() = historyTest {
        offering()
        val vm = viewModel().apply { init() }
        mapRequests.publish(areaRequest())
        loadAll()
        server.areaRequests.clear()

        vm.showHistoryDay(forward = false)
        loadAll()

        val dayStart = ReplayDay.of(earlierDay, zone).start
        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe dayStart
        history.playing shouldBe false
        server.areaRequests.map { it.hour }.toSet() shouldBe setOf(ReplayLoad.hourOf(dayStart))
    }

    @Test
    fun `stepping to the oldest day pauses at its first kept hour and loads only that hour`() = historyTest {
        offering()
        val vm = viewModel().apply { init() }
        mapRequests.publish(areaRequest())
        loadAll()
        repeat(ChronoUnit.DAYS.between(oldestDay, newestDay).toInt() - 1) {
            vm.showHistoryDay(forward = false)
            loadAll()
        }
        server.areaRequests.clear()

        vm.showHistoryDay(forward = false)
        loadAll()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe oldestDay
        history.canGoBack shouldBe false
        // Partial: the kept hours start after the local midnight
        history.day.start shouldNotBe kept
        history.cursor shouldBe maxOf(history.day.start, kept)
        history.shownStart shouldBe kept
        history.shownEnd shouldBe history.day.end
        history.playing shouldBe false
        server.areaRequests.map { it.hour }.toSet() shouldBe setOf(kept)
    }

    @Test
    fun `without the area replay in the tier the request offers the upgrade and the map stays live`() = historyTest {
        offering(areaOffered = false)
        val vm = selectedViewModel("CCCCCC")
        val navEvents = navEventsOf(vm)

        mapRequests.publish(areaRequest())

        navEvents shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        vm.historyView.value shouldBe null
        areaSources.shouldBeEmpty()
        liveActive shouldBe 1
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    @Test
    fun `an hour no longer kept says so and opens nothing`() = historyTest {
        offering()
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)

        mapRequests.publish(areaRequest(at = ReplayLoad.hourOf(now - 8 * 24 * HOUR)))

        vm.historyView.value shouldBe null
        areaSources.shouldBeEmpty()
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE))
    }

    // Problems

    private fun TestScope.problemOf(code: String, status: Int): Pair<NativeMapViewModel, List<NativeMapEvents>> {
        offering()
        server.areaScript = { throw ServerApiException(code = code, status = status) }
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        mapRequests.publish(areaRequest())
        runCurrent()
        return vm to events
    }

    @Test
    fun `a watch changed on the server says so and offers no retry`() = historyTest {
        val (vm, events) = problemOf(ServerCodes.REVISION_CONFLICT, 409)

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.WATCH_CHANGED))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe false
    }

    @Test
    fun `a deleted watch list says the watch is not available and offers no retry`() = historyTest {
        val (vm, events) = problemOf(ServerCodes.WATCH_LIST_DELETED, 410)

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.WATCH_UNAVAILABLE))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe false
    }

    @Test
    fun `an hour the server no longer evaluates says so`() = historyTest {
        val (vm, events) = problemOf(ServerCodes.INVALID_REQUEST, 400)

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE))
        vm.historyView.value.shouldNotBeNull()
    }

    @Test
    fun `a used up allowance says so and offers no retry`() = historyTest {
        val (vm, events) = problemOf(ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 429)

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe false
    }

    @Test
    fun `an area page refused for the daily allowance offers no retry from the bar`() = historyTest {
        val (vm, events) = problemOf(ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, 429)

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        vm.historyView.value.shouldNotBeNull().showRetry shouldBe false
    }

    @Test
    fun `an area request with the viewing allowance used up says the limit is reached and opens nothing`() = historyTest {
        offering()
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(noonOf(newestDay)))
        )
        val vm = selectedViewModel("CCCCCC")
        val events = eventsOf(vm)

        mapRequests.publish(areaRequest())
        runCurrent()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        vm.historyView.value shouldBe null
        areaSources.shouldBeEmpty()
        server.areaRequests.shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    @Test
    fun `after an area page itself used up the daily allowance a new area request says the limit is reached and opens nothing`() = historyTest {
        offering()
        // Area pages go through the request coordinator as HistoryTracksRepo sends them; a fixed view model reads its hold
        val coordinator = RequestCoordinator(
            mockk<AccessRepo> { every { state } returns MutableStateFlow(null) },
            object : MonotonicClock {
                override fun elapsed(): Long = testScheduler.currentTime
            },
        )
        coEvery { server.repo.send(any()) } coAnswers {
            val page = firstArg<HistoryTracksOperation>().page as HistoryTracksOperation.Page.Area
            server.areaRequests += page.request
            coordinator.execute(Bucket.VIEWING) {
                throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429, retryAfterSeconds = 3_600)
            }
        }
        val vm = selectedViewModel("CCCCCC", coordinator = coordinator)
        val events = eventsOf(vm)
        mapRequests.publish(areaRequest())
        runCurrent()
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        // The live provider never saw the 429
        viewing.value shouldBe null
        vm.historyBack()
        vm.historyView.value shouldBe null

        mapRequests.publish(areaRequest())
        runCurrent()

        events.historyNotes() shouldBe listOf(
            unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED),
            unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED),
        )
        vm.historyView.value shouldBe null
        areaSources.size shouldBe 1
        server.areaRequests.size shouldBe 1
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    @Test
    fun `an area request for an hour no longer kept leaves a loading aircraft history to open without live polling`() = historyTest {
        offering()
        server.fly("CCCCCC", noonOf(newestDay), latitude = 52.0)
        val vm = selectedViewModel("CCCCCC")
        val events = eventsOf(vm)
        server.gated = true
        vm.openHistory()
        runCurrent()
        vm.historyView.value shouldBe null
        liveActive shouldBe 0

        mapRequests.publish(areaRequest(at = ReplayLoad.hourOf(now - 8 * 24 * HOUR)))
        runCurrent()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE))
        liveActive shouldBe 0
        server.open()
        loadAll()
        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE))
    }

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
    fun `Full flight opens the highlighted aircraft's history at the area's cursor, Back restores the area`() = historyTest {
        offering()
        // Outside the area's day, only its full flight has it
        server.fly("AAAAAA", noonOf(earlierDay), latitude = 48.0)
        val vm = highlightedArea()
        val events = eventsOf(vm)
        val collections = liveCollections

        vm.openFullFlight(camera)
        runCurrent()

        val flight = vm.historyView.value.shouldNotBeNull()
        flight.airborneOnly shouldBe false
        flight.hex shouldBe "AAAAAA"
        flight.day.date shouldBe newestDay
        flight.cursor shouldBe flownAt + MINUTE
        // Loaded once it is shown
        flight.timeline.shouldNotBeNull().day(earlierDay).isEmpty shouldBe true
        val source = sources.single()
        source.hexes shouldBe listOf("AAAAAA")
        source.window shouldBe ReplayWindow(MapAircraftProvider.historyRetentionStart(now), now)
        liveActive shouldBe 0

        vm.historyBack()
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        events.lastCamera() shouldBe camera
        events.historyNotes() shouldBe emptyList()
        liveCollections shouldBe collections
        liveActive shouldBe 0
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `a Full flight loads the aircraft's earlier day once it is shown`() = historyTest {
        offering()
        server.fly("AAAAAA", noonOf(earlierDay), latitude = 48.0)
        val vm = highlightedArea()
        vm.openFullFlight(camera)
        runCurrent()

        vm.showHistoryDay(forward = false)
        runCurrent()

        val flight = vm.historyView.value.shouldNotBeNull()
        flight.airborneOnly shouldBe false
        flight.day.date shouldBe earlierDay
        flight.timeline.shouldNotBeNull().day(earlierDay).isEmpty shouldBe false
    }

    @Test
    fun `Whole day is offered in the area replay, not in its Full flight, and is still on after Back`() = historyTest {
        offering()
        val vm = highlightedArea()
        vm.historyView.value.shouldNotBeNull().let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe false
        }

        vm.toggleHistoryWholeDay()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().wholeDay shouldBe true

        vm.openFullFlight(camera)
        runCurrent()
        val flight = vm.historyView.value.shouldNotBeNull()
        flight.airborneOnly shouldBe false
        flight.wholeDayOffered shouldBe false
        flight.wholeDay shouldBe false
        vm.toggleHistoryWholeDay()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().wholeDay shouldBe false

        vm.historyBack()
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        vm.historyView.value.shouldNotBeNull().let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe true
        }
    }

    @Test
    fun `Full flight from a cursor where the aircraft wasn't opens at its nearest position`() = historyTest {
        offering()
        val vm = highlightedArea(cursor = flownAt + 40 * MINUTE)

        vm.openFullFlight(camera)
        runCurrent()

        vm.historyView.value.shouldNotBeNull().cursor shouldBe flownAt + 2 * MINUTE
    }

    @Test
    fun `a Full flight that fails says so and stays in the area replay`() = historyTest {
        offering()
        val vm = highlightedArea()
        val events = eventsOf(vm)
        val collections = liveCollections
        server.script = { throw IOException("offline") }

        vm.openFullFlight(camera)
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.FAILED))
        events.lastCamera() shouldBe camera
        liveCollections shouldBe collections
        liveActive shouldBe 0
    }

    @Test
    fun `an empty Full flight says so and stays in the area replay`() = historyTest {
        offering()
        val vm = highlightedArea()
        val events = eventsOf(vm)
        val collections = liveCollections
        server.script = { request ->
            val start = request.cursor?.hour ?: request.from
            server.response((start until request.until step HOUR).map { server.hour(it, emptyList()) })
        }

        vm.openFullFlight(camera)
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        events.historyNotes() shouldBe listOf(NativeMapEvents.HistoryEmpty)
        events.lastCamera() shouldBe camera
        // Back in the area without the live map in between
        liveCollections shouldBe collections
        liveActive shouldBe 0
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `Back while a Full flight loads stays in the area replay and drops the load`() = historyTest {
        offering()
        val vm = highlightedArea()
        val events = eventsOf(vm)
        val collections = liveCollections
        server.gated = true

        vm.openFullFlight(camera)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe true
        liveActive shouldBe 0

        vm.historyBack()
        server.open()
        loadAll()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        events.lastCamera() shouldBe camera
        events.historyNotes() shouldBe emptyList()
        liveCollections shouldBe collections
        liveActive shouldBe 0
    }

    @Test
    fun `without history tracks Full flight is one legacy request that returns to the area replay`() = historyTest {
        offering(tracks = false)
        coEvery { provider.loadHistory("AAAAAA") } returns AircraftHistoryTracks.Track(
            points = listOf(TrailPoint(48.0, 8.0, 35_000.0, noonOf(earlierDay))) +
                    (0..2).map { TrailPoint(52.1, 8.0, 35_000.0, flownAt + it * MINUTE) },
            maxGapMs = 300_000,
            from = now - 7 * 24 * HOUR,
            until = now,
        )
        val vm = highlightedArea()
        val events = eventsOf(vm)
        val collections = liveCollections

        vm.openFullFlight(camera)
        runCurrent()

        val flight = vm.historyView.value.shouldNotBeNull()
        flight.airborneOnly shouldBe false
        flight.hex shouldBe "AAAAAA"
        flight.cursor shouldBe flownAt + MINUTE
        sources.shouldBeEmpty()
        coVerify(exactly = 1) { provider.loadHistory("AAAAAA") }

        vm.historyBack()
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
        events.lastCamera() shouldBe camera
        liveCollections shouldBe collections
        liveActive shouldBe 0
    }

    @Test
    fun `Back from the area replay itself goes to the live map`() = historyTest {
        offering()
        val vm = highlightedArea()

        vm.historyBack()

        vm.historyView.value shouldBe null
        liveActive shouldBe 1
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    /** AAAAAA's history as the legacy single request answers it, also seen on [earlierDay]. */
    private fun legacyTrack() = AircraftHistoryTracks.Track(
        points = listOf(TrailPoint(48.0, 8.0, 35_000.0, noonOf(earlierDay))) +
                (0..2).map { TrailPoint(52.1, 8.0, 35_000.0, flownAt + it * MINUTE) },
        maxGapMs = 300_000,
        from = now - 7 * 24 * HOUR,
        until = now,
    )

    @Test
    fun `seeking the area while a Full flight loads, Back still returns to the area as it was left`() = historyTest {
        offering()
        val vm = highlightedArea()
        server.gated = true

        vm.openFullFlight(camera)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe true
        // Still interactive while the Full flight loads
        vm.seekHistory(flownAt + 30 * MINUTE)
        vm.historyBack()
        server.open()
        loadAll()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
    }

    @Test
    fun `the sheet does not say an aircraft was not seen in an hour that is not loaded yet`() = historyTest {
        offering()
        server.fly("AAAAAA", flownAt, latitude = 52.1)
        server.gated = true
        val vm = selectedViewModel("CCCCCC")
        mapRequests.publish(areaRequest())
        // Only the picked hour answers
        server.permit()
        runCurrent()
        vm.onAircraftTapped("AAAAAA")
        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"

        val unloaded = picked - 5 * HOUR + 10 * MINUTE
        vm.seekHistory(unloaded)
        advanceTimeBy(1_000)
        runCurrent()

        // The timeline hatches the hour as not loaded
        vm.historyView.value.shouldNotBeNull().aircraftSpans
            .any { it.kind == HistoryTimeline.SpanKind.NOT_LOADED && unloaded >= it.start && unloaded < it.end } shouldBe true
        vm.current.historyNote shouldNotBe HistoryNote.NOT_SEEN
    }

    @Test
    fun `a transit of only its two circle-edge points shows no observed details`() = historyTest {
        offering()
        val edge = picked + 10 * MINUTE
        server.areaScript = { request ->
            val aircraft = if (request.hour == picked) {
                listOf(
                    HistoryTrackAircraft(
                        aircraftId = "aaaaaa",
                        runs = emptyList(),
                        segments = listOf(
                            HistoryTrackSegment(
                                listOf(TrailPoint(52.1, 8.0, 35_000.0, edge), TrailPoint(52.2, 8.0, 36_000.0, edge + MINUTE)),
                                clippedStart = true,
                                clippedEnd = true,
                            )
                        ),
                    )
                )
            } else {
                emptyList()
            }
            server.response(listOf(server.hour(request.hour, emptyList()).copy(aircraft = aircraft)))
        }
        val vm = selectedViewModel("CCCCCC", pins = listOf("BBBBBB"))
        mapRequests.publish(areaRequest())
        runCurrent()
        vm.onAircraftTapped("AAAAAA")

        vm.seekHistory(edge + 30_000)
        advanceTimeBy(1_000)
        runCurrent()

        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        val details = vm.current.details.shouldNotBeNull()
        details.isHistorical shouldBe true
        details.position shouldBe null
        details.altitudeFt shouldBe null
        details.groundSpeedKt shouldBe null
    }

    @Test
    fun `with only the area replay offered Full flight opens through the single legacy request`() = historyTest {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryAreaTracks } returns true
            every { offersHistoryAreaTracks } returns true
        }
        coEvery { provider.loadHistory("AAAAAA") } returns legacyTrack()
        val vm = highlightedArea()

        vm.openFullFlight(camera)
        runCurrent()

        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe false
        coVerify(exactly = 1) { provider.loadHistory("AAAAAA") }
    }

    @Test
    fun `a loaded area hour without coverage says not recorded for the highlighted aircraft`() = historyTest {
        offering()
        val unrecorded = picked - HOUR
        server.areaScript = { request ->
            if (request.hour == unrecorded) {
                server.response(listOf(server.hour(unrecorded, emptyList()).copy(coverage = HistoryHourStatus.COVERAGE_NONE)))
            } else {
                server.response(listOf(server.hour(request.hour, listOf("aaaaaa"), after = request.after)))
            }
        }
        val vm = highlightedArea()

        vm.seekHistory(unrecorded + 10 * MINUTE)
        advanceTimeBy(1_000)
        runCurrent()

        server.areaRequests.any { it.hour == unrecorded } shouldBe true
        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        vm.current.historyNote shouldBe NativeMapViewModel.HistoryNote.NOT_RECORDED
    }

    @Test
    fun `Back after the legacy Full flight answered but before it shows stays in the area replay`() = historyTest {
        offering(tracks = false)
        lateinit var vm: NativeMapViewModel
        val answered = CompletableDeferred<Unit>()
        coEvery { provider.loadHistory("AAAAAA") } coAnswers {
            answered.await()
            // Back lands once the response is in, while the opening still lays it out
            vm.historyBack()
            legacyTrack()
        }
        vm = highlightedArea()

        vm.openFullFlight(camera)
        runCurrent()
        answered.complete(Unit)
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
    }

    @Test
    fun `an area request for an hour no longer kept leaves the Full flight's way back to its area`() = historyTest {
        offering()
        server.fly("AAAAAA", noonOf(earlierDay), latitude = 48.0)
        val vm = highlightedArea()
        vm.openFullFlight(camera)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe false

        mapRequests.publish(areaRequest(at = ReplayLoad.hourOf(now - 8 * 24 * HOUR)))
        runCurrent()
        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe false

        vm.historyBack()
        runCurrent()

        vm.shouldShowArea(cursor = flownAt + MINUTE)
    }

    @Test
    fun `once the server no longer lists the area replay the highlighted aircraft offers no Full flight`() = historyTest {
        offering()
        val vm = highlightedArea()
        vm.historyView.value.shouldNotBeNull().fullFlightOffered shouldBe true
        val navEvents = navEventsOf(vm)

        // A refreshed access state without the area replay operation
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryAreaTracks } returns false
            every { offersHistoryAreaTracks } returns false
            every { hasAircraftHistory } returns true
            every { offersAircraftHistory } returns true
            every { hasHistoryTracks } returns true
            every { offersHistoryTracks } returns true
        }
        runCurrent()
        vm.openFullFlight(camera)
        runCurrent()

        // The tap did nothing, so the chip must not be offered
        navEvents shouldBe emptyList()
        vm.historyView.value.shouldNotBeNull().airborneOnly shouldBe true
        vm.historyView.value.shouldNotBeNull().fullFlightOffered shouldBe false
    }

    @Test
    fun `returning to the map after its watch changed draws none of the area's old aircraft`() = historyTest {
        offering()
        server.fly("AAAAAA", picked + 10 * MINUTE, latitude = 52.1)
        mapRequests.publish(areaRequest())
        val vm = viewModel(screen = false)
        vm.init()
        // The screen: its state, its history overlays and the map view collecting the frames
        val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            launch { vm.state.collect {} }
            launch { vm.historyView.collect {} }
            launch { vm.frames.collect {} }
        }
        runCurrent()
        vm.frames.replayCache.single().replay.shouldNotBeNull().tracks.keys shouldBe setOf("AAAAAA")

        // The map is left, the watch changes meanwhile, then the map is shown again
        screen.cancel()
        runCurrent()
        currentIdentity.value = identity.copy(revision = identity.revision + 1)
        val drawn = mutableListOf<MapAircraftProvider.Frame>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.frames.collect { drawn += it } }
        runCurrent()

        drawn.isNotEmpty() shouldBe true
        // The restarted producer draws nothing of the old watch
        drawn.last().replay?.tracks?.keys.orEmpty().shouldBeEmpty()
        // Nor does anything the renderer gets before it
        drawn.forEach { frame ->
            frame.replay?.tracks?.keys.orEmpty().shouldBeEmpty()
            frame.replay?.planes.orEmpty().shouldBeEmpty()
        }
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
    }
}

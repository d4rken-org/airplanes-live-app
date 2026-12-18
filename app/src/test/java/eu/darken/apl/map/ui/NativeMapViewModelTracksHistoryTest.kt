package eu.darken.apl.map.ui

import android.content.Context
import android.location.Location
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.request.Bucket
import eu.darken.apl.main.core.request.RequestCoordinator
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.FakeTracksServer
import eu.darken.apl.map.core.HistoryStore
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.map.core.ReplayWindow
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryAction
import eu.darken.apl.map.ui.NativeMapViewModel.HistoryNote
import eu.darken.apl.map.ui.NativeMapViewModel.Selected
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.access.replayPolicy
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.api.HistoryTracksResponse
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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import kotlin.coroutines.CoroutineContext

/**
 * History with history tracks offered: every aircraft replay loads hour chunks through an [AircraftSource], the
 * selection's with the pins, the programmatic ones for their aircraft alone. The single-replay expectations of
 * [NativeMapViewModelRequestTest] hold here too.
 */
class NativeMapViewModelTracksHistoryTest : BaseTest() {

    private val zone = ZoneId.systemDefault()
    private val earlierDay = LocalDate.of(2026, 10, 1)
    private val newestDay = earlierDay.plusDays(1)

    private fun noonOf(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private val now = noonOf(newestDay) + 2 * HOUR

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
    private val aircraftCache = MutableStateFlow<Map<String, Aircraft>>(emptyMap())
    private val aircraftRepo = mockk<AircraftRepo>(relaxed = true) {
        every { cache } returns aircraftCache
        every { cachedByHex(any()) } answers { aircraftCache.map { it[firstArg<String>()] } }
    }
    private val prefetches = mutableListOf<Pair<String, String?>>()
    private val flightRepo = mockk<FlightRepo>(relaxed = true) {
        every { prefetch(any(), any()) } answers { prefetches += firstArg<String>() to secondArg<String?>() }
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

    private val server = FakeTracksServer()
    private val realSources = AircraftSource.Factory(server.repo, HistoryStore(serverClock), accessRepo, serverClock)
    private val sources = mutableListOf<AircraftSource>()
    private val aircraftSources = mockk<AircraftSource.Factory> {
        every { create(any(), any(), any(), any(), any()) } answers {
            realSources.create(firstArg(), secondArg(), thirdArg(), arg(3), arg(4)).also { sources += it }
        }
    }

    private val statsLegs = FakeStatsLegs()

    /** Set by [realStatsLegs], the view models made from then on use it instead of [statsLegs]. */
    private var statsLegsLoaders: StatsLegsLoader.Factory? = null
    private val mismatchRefreshes = mutableListOf<Pair<String, String>>()
    private var mismatchAnswer: LegsResult = LegsResult.NotReady
    private val flightLegsRepo = mockk<FlightLegsRepo>(relaxed = true) {
        coEvery { refreshAfterMismatch(any(), any()) } coAnswers {
            mismatchRefreshes += firstArg<String>() to secondArg<String>()
            mismatchAnswer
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

    /** History tracks exist with [tracks], [offered] says whether the tier has them. */
    private fun offering(tracks: Boolean = true, offered: Boolean = true) {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryTracks } returns tracks
            every { offersHistoryTracks } returns (tracks && offered)
        }
    }

    /** Seen for two minutes around noon on [earlierDay] at 48° north, and on [newestDay] at 52°. */
    private fun fly(hex: String, earlier: Boolean = true, newest: Boolean = true) {
        if (earlier) server.fly(hex, noonOf(earlierDay), latitude = 48.0)
        if (newest) server.fly(hex, noonOf(newestDay), latitude = 52.0)
    }

    private val viewModels = mutableListOf<NativeMapViewModel>()

    private fun TestScope.viewModel(
        screen: Boolean = true,
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
        coordinator: RequestCoordinator = mockk(relaxed = true),
    ): NativeMapViewModel {
        val vm = NativeMapViewModel(
            dispatcherProvider = TestDispatcherProvider(dispatcher),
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
            serverClock = serverClock,
            mapRequests = mapRequests,
            locationWatchCreator = mockk(relaxed = true),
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
            requestCoordinator = coordinator,
            predictedPathRepo = mockk(relaxed = true),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = flightLegsRepo,
            statsLegsLoaders = statsLegsLoaders ?: statsLegs.factory,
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

    /** The day and cursor of every history view [vm] shows from now on. */
    private fun TestScope.viewsOf(vm: NativeMapViewModel): List<Pair<LocalDate, Long>> {
        val views = mutableListOf<Pair<LocalDate, Long>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.historyView.collect { view -> view?.let { views += it.day.date to it.cursor } }
        }
        return views
    }

    private fun List<NativeMapEvents>.historyNotes() =
        filter { it is NativeMapEvents.HistoryUnavailable || it == NativeMapEvents.HistoryEmpty }

    private fun unavailable(reason: NativeMapEvents.HistoryUnavailable.Reason) = NativeMapEvents.HistoryUnavailable(reason)

    private val NativeMapViewModel.current: NativeMapViewModel.State
        get() = state.value.shouldNotBeNull()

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

    /** The provider's answer for the newest selection. */
    private fun answer(hex: String, live: Boolean) {
        providerFrames.value = providerFrames.value.copy(
            selectedHex = hex,
            selected = plane(hex).takeIf { live },
            selectedMissing = hex.takeUnless { live },
            selectionGeneration = selections,
            selectionAnswered = true,
        )
    }

    /** [options] asked for when the map opens or, [whileRunning], once it runs. */
    private fun TestScope.requestedViewModel(options: MapOptions, whileRunning: Boolean): NativeMapViewModel {
        if (!whileRunning) mapRequests.publish(options)
        val vm = viewModel()
        vm.init()
        if (whileRunning) mapRequests.publish(options)
        return vm
    }

    /** Selected by a tap on the map. */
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

    /** Lets the sheet's throttled history details catch up. */
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    /** Every page answers one hour, `next` points at the following one. */
    private fun pagedHourByHour() {
        server.script = { request ->
            val start = request.cursor?.hour ?: request.from
            val next = (start + HOUR).takeIf { it < request.until }?.let { HistoryTracksCursor(it) }
            server.response(listOf(server.hour(start, request.aircraftIds)), next = next)
        }
    }

    // One aircraft's history

    @Test
    fun `History opens at the newest positions of the past 7 days, through history tracks`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        val events = eventsOf(vm)
        vm.current.historyAction shouldBe HistoryAction.READY
        vm.current.historyPinned shouldBe 0

        vm.openHistory()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe noonOf(newestDay)
        history.playing shouldBe false
        history.hex shouldBe "CCCCCC"
        val source = sources.single()
        source.window shouldBe ReplayWindow(MapAircraftProvider.historyRetentionStart(now), now)
        source.hexes shouldBe listOf("CCCCCC")
        source.highlight shouldBe "CCCCCC"
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 52.0
        events.historyNotes() shouldBe emptyList()
        vm.current.historyAction shouldBe null
    }

    @Test
    fun `the sheet notes what the history knows at the cursor`() = historyTest {
        offering()
        fly("CCCCCC")
        val notRecorded = ReplayLoad.hourOf(noonOf(newestDay) - 2 * HOUR)
        server.script = { request ->
            server.answer(request).let { response ->
                response.copy(
                    hours = response.hours.map {
                        if (it.hour == notRecorded) it.copy(coverage = HistoryHourStatus.COVERAGE_NONE) else it
                    }
                )
            }
        }
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()

        vm.seekHistory(noonOf(newestDay) + 30_000)
        settle()
        vm.current.historyNote shouldBe HistoryNote.ESTIMATED
        vm.current.details.shouldNotBeNull().isHistorical shouldBe true

        vm.seekHistory(noonOf(newestDay) + 30 * MINUTE)
        settle()
        vm.current.historyNote shouldBe HistoryNote.NOT_SEEN

        vm.seekHistory(notRecorded + 10 * MINUTE)
        settle()
        vm.current.historyNote shouldBe HistoryNote.NOT_RECORDED
    }

    private val passedAt = noonOf(earlierDay) + 60_000

    private val replayRequest = MapOptions.focus("CCCCCC").copy(follow = true, replayAt = passedAt)

    private fun NativeMapViewModel.shouldShowPassedHistory(events: List<NativeMapEvents>) {
        val history = historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe passedAt
        history.playing shouldBe false
        // The fit is for the day it passed on, not the newest day
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 48.0
        sources.single().hexes shouldBe listOf("CCCCCC")
    }

    @Test
    fun `an aircraft to replay when the map opens that is not live opens its history where it passed`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest, whileRunning = false)
        val events = eventsOf(vm)
        vm.historyView.value shouldBe null

        answer("CCCCCC", live = false)

        vm.shouldShowPassedHistory(events)
    }

    @Test
    fun `an aircraft to replay while the map runs that is not live opens its history where it passed`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(vm)

        answer("CCCCCC", live = false)

        vm.shouldShowPassedHistory(events)
    }

    @Test
    fun `an aircraft to replay that is not live shows its history first where it passed, not at its newest positions`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest, whileRunning = true)
        val views = viewsOf(vm)

        answer("CCCCCC", live = false)

        views.shouldNotBeEmpty()
        views.distinct() shouldBe listOf(earlierDay to passedAt)
    }

    @Test
    fun `a replay time without a position in the history opens it at its newest positions`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest.copy(replayAt = noonOf(earlierDay) + 6 * HOUR), whileRunning = true)

        answer("CCCCCC", live = false)

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe noonOf(newestDay)
    }

    @Test
    fun `an aircraft to replay that is live is followed instead`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest, whileRunning = false)

        answer("CCCCCC", live = true)

        vm.historyView.value shouldBe null
        vm.current.toggles.follow shouldBe true
        sources.shouldBeEmpty()
        server.requests.shouldBeEmpty()
    }

    @Test
    fun `a history that fails to load on its own says nothing`() = historyTest {
        offering()
        server.script = { throw IOException("offline") }
        val vm = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(vm)

        answer("CCCCCC", live = false)
        runCurrent()

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe emptyList()
        sources.single().hexes shouldBe listOf("CCCCCC")
        server.requests.shouldNotBeEmpty()
        vm.historyOpening.value shouldBe false
    }

    @Test
    fun `an empty history opened on its own says nothing`() = historyTest {
        offering()
        val vm = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(vm)

        answer("CCCCCC", live = false)
        runCurrent()

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe emptyList()
        sources.single().hexes shouldBe listOf("CCCCCC")
        server.requests.shouldNotBeEmpty()
        vm.historyOpening.value shouldBe false
    }

    @Test
    fun `without history access an aircraft to replay opens nothing and offers no upgrade`() = historyTest {
        offering(offered = false)
        fly("CCCCCC")
        val vm = requestedViewModel(replayRequest, whileRunning = true)
        val events = eventsOf(vm)
        val navEvents = navEventsOf(vm)

        answer("CCCCCC", live = false)

        vm.historyView.value shouldBe null
        sources.shouldBeEmpty()
        navEvents shouldBe emptyList()
        events.historyNotes() shouldBe emptyList()
    }

    private val earlierWindow = MapOptions.ReplayWindow(from = noonOf(earlierDay) + 90_000, until = noonOf(earlierDay) + HOUR)

    private val windowRequest = MapOptions.focus("CCCCCC").copy(follow = true, replayWindow = earlierWindow)

    @Test
    fun `a window asked for when the map opens shows the history there, also for a live aircraft`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = requestedViewModel(windowRequest, whileRunning = false)
        val events = eventsOf(vm)

        answer("CCCCCC", live = true)

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe earlierWindow.from
        history.playing shouldBe false
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 48.0
        events.historyNotes() shouldBe emptyList()
        sources.single().hexes shouldBe listOf("CCCCCC")
        events.filterIsInstance<NativeMapEvents.PeekSheet>() shouldBe listOf(NativeMapEvents.PeekSheet(Selected.Aircraft("CCCCCC")))
    }

    @Test
    fun `a window asked for when the map opens shows its history first there, not at the newest positions`() = historyTest {
        offering()
        fly("CCCCCC")
        mapRequests.publish(windowRequest)
        val vm = viewModel()
        val views = viewsOf(vm)

        vm.init()
        runCurrent()

        views.shouldNotBeEmpty()
        views.distinct() shouldBe listOf(earlierDay to earlierWindow.from)
    }

    @Test
    fun `a window asked for while the map runs shows its history first at the nearest position`() = historyTest {
        offering()
        fly("CCCCCC")
        val unseen = MapOptions.ReplayWindow(from = noonOf(earlierDay) + 3 * HOUR, until = noonOf(earlierDay) + 4 * HOUR)
        val vm = viewModel()
        val views = viewsOf(vm)
        vm.init()

        mapRequests.publish(windowRequest.copy(replayWindow = unseen))
        runCurrent()

        views.shouldNotBeEmpty()
        views.distinct() shouldBe listOf(earlierDay to noonOf(earlierDay) + 120_000)
    }

    @Test
    fun `a window without positions opens the history at the nearest one`() = historyTest {
        offering()
        fly("CCCCCC")
        val unseen = MapOptions.ReplayWindow(from = noonOf(earlierDay) + 3 * HOUR, until = noonOf(earlierDay) + 4 * HOUR)

        val vm = requestedViewModel(windowRequest.copy(replayWindow = unseen), whileRunning = true)

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe noonOf(earlierDay) + 120_000
    }

    /**
     * AAAAAA pinned by a long-press and isolated, then [request] for BBBBBB, answered with [answerLive] unless null:
     * BBBBBB's history opens for it alone, closing it leaves the pin and isolation as they were.
     */
    private fun TestScope.shouldReplayAloneKeepingPins(request: MapOptions, answerLive: Boolean?) {
        offering()
        fly("BBBBBB")
        val vm = viewModel()
        vm.init()
        vm.onSidebarAircraftLongClicked("AAAAAA")
        vm.toggleIsolate()
        vm.current.toggles.isolate shouldBe true

        mapRequests.publish(request)
        answerLive?.let { answer("BBBBBB", live = it) }

        vm.historyView.value.shouldNotBeNull()
        sources.single().hexes shouldBe listOf("BBBBBB")

        vm.closeHistory()

        vm.current.pinned shouldBe listOf("AAAAAA")
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        vm.current.toggles.isolate shouldBe true
    }

    @Test
    fun `an aircraft to replay while others are pinned and isolated replays alone and keeps them`() = historyTest {
        shouldReplayAloneKeepingPins(
            MapOptions.focus("BBBBBB").copy(follow = true, replayAt = passedAt),
            answerLive = false,
        )
    }

    @Test
    fun `a window while others are pinned and isolated replays alone and keeps them`() = historyTest {
        shouldReplayAloneKeepingPins(
            MapOptions.focus("BBBBBB").copy(follow = true, replayWindow = earlierWindow),
            answerLive = null,
        )
    }

    @Test
    fun `a window whose history fails to load says so`() = historyTest {
        offering()
        server.script = { throw IOException("offline") }
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.FAILED))
    }

    @Test
    fun `a window whose history is empty says so`() = historyTest {
        offering()
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(NativeMapEvents.HistoryEmpty)
    }

    @Test
    fun `a window with the viewing allowance used up says the limit is reached`() = historyTest {
        offering()
        fly("CCCCCC")
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(noonOf(newestDay)))
        )
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        server.requests.shouldBeEmpty()
        sources.shouldBeEmpty()
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
    }

    @Test
    fun `a window the server refuses for the daily limit says the limit is reached`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429) }
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
    }

    @Test
    fun `a window the server locks says so and asks for the access again`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.TIER_RESTRICTED, status = 403) }
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS))
        coVerify { accessRepo.refreshThrottled(any()) }
    }

    @Test
    fun `a window the server refuses for an outdated app asks for the update`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.APP_UPDATE_REQUIRED, status = 426) }
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED))
    }

    @Test
    fun `a window without history access offers the upgrade`() = historyTest {
        offering(offered = false)
        fly("CCCCCC")
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)
        val navEvents = navEventsOf(vm)

        vm.historyView.value shouldBe null
        sources.shouldBeEmpty()
        navEvents shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `a locked history chip offers the upgrade`() = historyTest {
        offering(offered = false)
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val navEvents = navEventsOf(vm)
        vm.current.historyAction shouldBe HistoryAction.LOCKED
        vm.current.historyPinned shouldBe 1

        vm.openHistory()

        navEvents shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        sources.shouldBeEmpty()
    }

    // Without history tracks

    @Test
    fun `without history tracks the pins offer no history`() = historyTest {
        offering(tracks = false)
        val vm = viewModel().apply { init() }

        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.current.pinnedHistory shouldBe null
        vm.openPinnedHistory()
        vm.historyView.value shouldBe null
        sources.shouldBeEmpty()
    }

    @Test
    fun `a policy listing history_aircraft but no history tracks hides History, and opening it does nothing`() = historyTest {
        access.value = replayPolicy("map", "history_aircraft")
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val events = eventsOf(vm)
        val navEvents = navEventsOf(vm)
        vm.current.historyAction shouldBe null
        vm.current.historyPinned shouldBe 0

        vm.openHistory()
        runCurrent()

        vm.historyView.value shouldBe null
        verify(exactly = 0) { aircraftSources.create(any(), any(), any(), any(), any()) }
        server.requests shouldBe emptyList()
        navEvents shouldBe emptyList()
        events.historyNotes() shouldBe emptyList()
    }

    // The selection with its pins

    @Test
    fun `History with two pins replays all three, the selection highlighted`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA", "BBBBBB"))
        vm.current.historyPinned shouldBe 2

        vm.openHistory()

        val source = sources.single()
        source.hexes.toSet() shouldBe setOf("CCCCCC", "AAAAAA", "BBBBBB")
        source.highlight shouldBe "CCCCCC"
        val history = vm.historyView.value.shouldNotBeNull()
        history.hex shouldBe "CCCCCC"
        history.day.date shouldBe newestDay
    }

    @Test
    fun `a pinned selection counts once`() = historyTest {
        offering()
        val vm = selectedViewModel("CCCCCC", pins = listOf("CCCCCC", "AAAAAA"))

        vm.current.historyPinned shouldBe 1
    }

    @Test
    fun `100 pins and an unpinned selection request 101 aircraft in batches, none dropped`() = historyTest {
        offering()
        fly("CCCCCC")
        val pins = (0 until MapAircraftProvider.MAX_PINNED).map { "%06X".format(0x400000 + it) }
        val vm = selectedViewModel("CCCCCC", pins = pins)
        vm.current.pinned shouldBe pins
        vm.current.historyPinned shouldBe 100

        vm.openHistory()
        runCurrent()

        sources.single().hexes.size shouldBe 101
        vm.historyView.value.shouldNotBeNull()
        val requested = server.requests.flatMap { it.aircraftIds }.toSet()
        requested shouldBe (pins + "CCCCCC").map { it.lowercase() }.toSet()
        server.requests.all { it.aircraftIds.size <= 100 } shouldBe true
    }

    // The pins without a selection

    @Test
    fun `the pins without a selection offer their history, opened an hour ago with nothing highlighted`() = historyTest {
        offering()
        fly("AAAAAA")
        val vm = viewModel().apply { init() }
        vm.current.pinnedHistory shouldBe null
        vm.onSidebarAircraftLongClicked("AAAAAA")
        vm.onSidebarAircraftLongClicked("BBBBBB")
        vm.current.pinnedHistory shouldBe HistoryAction.READY
        // Opens at once, its source loads while it is shown
        server.gated = true

        vm.openPinnedHistory()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe now - HOUR
        history.hex shouldBe null
        val source = sources.single()
        source.hexes shouldBe listOf("AAAAAA", "BBBBBB")
        source.highlight shouldBe null
        vm.current.details shouldBe null
        vm.current.selection shouldBe null
        vm.current.pinnedHistory shouldBe null

        server.open()
        repeat(10) { server.permit() }
        runCurrent()
        vm.historyView.value.shouldNotBeNull().aircraftCount shouldBe 1
    }

    @Test
    fun `the pins' history fits once the first positions of the day arrive`() = historyTest {
        offering()
        server.fly("AAAAAA", now - 90 * MINUTE, latitude = 51.0)
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")
        server.gated = true

        vm.openPinnedHistory()
        events.filterIsInstance<NativeMapEvents.FitBounds>().shouldBeEmpty()

        server.open()
        repeat(10) { server.permit() }
        runCurrent()

        events.filterIsInstance<NativeMapEvents.FitBounds>().single().south shouldBe 51.0
    }

    @Test
    fun `half an hour after midnight the pins' history opens at the day's start`() = historyTest {
        val halfPastMidnight = newestDay.atTime(0, 30).atZone(zone).toInstant().toEpochMilli()
        serverClock.noteServerTime(halfPastMidnight)
        offering()
        val vm = viewModel().apply { init() }
        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.openPinnedHistory()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe newestDay
        history.cursor shouldBe newestDay.atStartOfDay(zone).toInstant().toEpochMilli()
        history.hex shouldBe null
    }

    @Test
    fun `locked, the pins' history offers the upgrade`() = historyTest {
        offering(offered = false)
        val vm = viewModel().apply { init() }
        val navEvents = navEventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")
        vm.current.pinnedHistory shouldBe HistoryAction.LOCKED

        vm.openPinnedHistory()

        navEvents shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        vm.historyView.value shouldBe null
    }

    @Test
    fun `with a selection there is no pinned history button`() = historyTest {
        offering()
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))

        vm.current.pinnedHistory shouldBe null
    }

    // Opening

    @Test
    fun `a selection without positions opens where a pin was seen yesterday`() = historyTest {
        offering()
        fly("AAAAAA", newest = false)
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val events = eventsOf(vm)

        vm.openHistory()

        val history = vm.historyView.value.shouldNotBeNull()
        history.day.date shouldBe earlierDay
        history.cursor shouldBe noonOf(earlierDay)
        // Still the selection, which has nothing to show
        history.hex shouldBe null
        vm.current.details shouldBe null
        events.historyNotes() shouldBe emptyList()
    }

    @Test
    fun `nothing anywhere says the history is empty`() = historyTest {
        offering()
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val events = eventsOf(vm)

        vm.openHistory()

        vm.historyView.value shouldBe null
        events.historyNotes() shouldBe listOf(NativeMapEvents.HistoryEmpty)
    }

    // Taps in a replay

    @Test
    fun `a tap on a replay's plane highlights it, a tap on the map clears it, nothing live surfaces`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        viewing.value = AircraftRepo.MapViewingState.Waiting(AircraftRepo.ViewingState.Reason.Offline)
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        answer("CCCCCC", live = true)
        vm.toggleMultiSelect()
        vm.openHistory()
        runCurrent()
        val selected = selections

        vm.onAircraftTapped("AAAAAA")
        settle()

        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        vm.current.details.shouldNotBeNull().hex shouldBe "AAAAAA"
        vm.current.details.shouldNotBeNull().isHistorical shouldBe true
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.pinned shouldBe listOf("AAAAAA")
        selections shouldBe selected

        vm.toggleFollow()
        vm.current.toggles.follow shouldBe true

        vm.onMapTapped()
        settle()

        val history = vm.historyView.value.shouldNotBeNull()
        history.hex shouldBe null
        vm.current.details shouldBe null
        vm.current.historyNote shouldBe null
        vm.current.seen shouldBe null
        vm.current.lastSeenMark shouldBe null
        vm.current.waiting shouldBe null
        vm.current.detailsLoading shouldBe false
        vm.current.toggles.follow shouldBe false
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.pinned shouldBe listOf("AAAAAA")
        selections shouldBe selected

        vm.closeHistory()
        settle()

        vm.historyView.value shouldBe null
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.details.shouldNotBeNull().hex shouldBe "CCCCCC"
        vm.current.details.shouldNotBeNull().isHistorical shouldBe false
        vm.current.waiting shouldBe AircraftRepo.ViewingState.Reason.Offline
    }

    @Test
    fun `clearing a replay's highlight surfaces neither the live selection's cached identity nor its route`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        aircraftCache.value = mapOf(
            "CCCCCC" to FakeAircraft(
                hex = "CCCCCC",
                callsign = "CACHED1",
                location = mockk<Location> {
                    every { latitude } returns 47.5
                    every { longitude } returns 11.5
                },
                positionSeenAt = Instant.ofEpochMilli(now - HOUR),
            )
        )
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val routes = mutableListOf<NativeMapViewModel.RouteDisplay?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.routeDisplay.collect { routes += it } }
        answer("CCCCCC", live = false)
        settle()

        // Outside the replay the fixture has them: the cached position, and the route looked up by its callsign
        vm.current.lastSeenMark.shouldNotBeNull().latitude shouldBe 47.5
        vm.current.seen shouldBe NativeMapViewModel.Seen.At(now - HOUR)
        prefetches.last() shouldBe ("CCCCCC" to "CACHED1")

        vm.openHistory()
        runCurrent()
        vm.onAircraftTapped("AAAAAA")
        settle()
        val lookups = prefetches.size

        vm.onMapTapped()
        settle()

        vm.historyView.value.shouldNotBeNull().hex shouldBe null
        vm.current.details shouldBe null
        vm.current.lastSeenMark shouldBe null
        vm.current.seen shouldBe null
        routes.last() shouldBe null
        prefetches.size shouldBe lookups
    }

    @Test
    fun `a tap on an aircraft not in the replay changes nothing`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()

        vm.onAircraftTapped("DDDDDD")

        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    // Stats

    /** [fly]'s two flights of [hex] as the server lists them, [pointCount] points each, the 3 it answers by default. */
    private fun listFlights(pointCount: Int = 3, revision: String = "r1", hex: String = "CCCCCC") {
        statsLegs.state.value = readyLegs(
            hex,
            testLeg(noonOf(earlierDay), noonOf(earlierDay) + 2 * MINUTE, pointCount),
            testLeg(noonOf(newestDay), noonOf(newestDay) + 2 * MINUTE, pointCount),
            revision = revision,
        )
    }

    @Test
    fun `Stats turned on in one history is off when History opens again`() = historyTest {
        offering()
        fly("CCCCCC")
        listFlights()
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()

        val off = vm.historyView.value.shouldNotBeNull()
        off.statsOffered shouldBe true
        off.stats shouldBe false
        off.statsFlight shouldBe null

        vm.toggleHistoryStats()

        val on = vm.historyView.value.shouldNotBeNull()
        on.stats shouldBe true
        on.statsFlight.shouldNotBeNull().cursorInRange shouldBe true

        vm.closeHistory()
        vm.openHistory()
        runCurrent()

        val again = vm.historyView.value.shouldNotBeNull()
        again.statsOffered shouldBe true
        again.stats shouldBe false
        again.statsFlight shouldBe null
    }

    @Test
    fun `Stats with a flight draws the aircraft's trail over the flight's range, turned off over the day again`() = historyTest {
        offering()
        fly("CCCCCC")
        listFlights()
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        val shownDay = vm.historyView.value.shouldNotBeNull().day
        vm.frames.replayCache.last().replay.shouldNotBeNull().day.let {
            it.start shouldBe shownDay.start
            it.end shouldBe shownDay.end
        }

        vm.toggleHistoryStats()
        runCurrent()

        val flight = vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull()
        vm.frames.replayCache.last().replay.shouldNotBeNull().day.let {
            it.start shouldBe flight.rangeStart
            it.end shouldBe flight.rangeEnd
        }

        vm.toggleHistoryStats()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().statsFlight shouldBe null
        vm.frames.replayCache.last().replay.shouldNotBeNull().day.let {
            it.start shouldBe shownDay.start
            it.end shouldBe shownDay.end
        }
    }

    @Test
    fun `Stats stays on for another day of the same history`() = historyTest {
        offering()
        fly("CCCCCC")
        listFlights()
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()

        vm.showHistoryDay(forward = false)
        runCurrent()
        // Shown before its positions loaded, the day opens at its start
        vm.seekHistory(noonOf(earlierDay) + 30_000)
        runCurrent()

        val view = vm.historyView.value.shouldNotBeNull()
        view.day.date shouldBe earlierDay
        view.stats shouldBe true
        view.statsFlight.shouldNotBeNull().cursorInRange shouldBe true
    }

    @Test
    fun `without a highlighted aircraft Stats is not offered and can't be turned on`() = historyTest {
        offering()
        fly("CCCCCC")
        listFlights()
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.onMapTapped()

        val cleared = vm.historyView.value.shouldNotBeNull()
        cleared.hex shouldBe null
        cleared.statsOffered shouldBe false

        vm.toggleHistoryStats()
        vm.onAircraftTapped("CCCCCC")

        val view = vm.historyView.value.shouldNotBeNull()
        view.hex shouldBe "CCCCCC"
        view.stats shouldBe false
        view.statsFlight shouldBe null
    }

    @Test
    fun `the flight list is asked for the highlighted aircraft while Stats is on in the shown history`() = historyTest {
        offering()
        fly("AAAAAA")
        fly("BBBBBB")
        val vm = pinnedHistory("AAAAAA", "BBBBBB")
        vm.onAircraftTapped("AAAAAA")
        val keys = mutableListOf<StatsLegsKey?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { statsLegs.key.shouldNotBeNull().collect { keys += it } }
        runCurrent()

        keys.last() shouldBe null

        vm.toggleHistoryStats()
        runCurrent()
        val first = keys.last().shouldNotBeNull()
        first.hex shouldBe "AAAAAA"

        vm.onAircraftTapped("BBBBBB")
        runCurrent()
        keys.last().shouldNotBeNull().let {
            it.hex shouldBe "BBBBBB"
            it.session shouldBeSameInstanceAs first.session
        }

        vm.toggleHistoryStats()
        runCurrent()
        keys.last() shouldBe null

        vm.toggleHistoryStats()
        runCurrent()
        keys.last().shouldNotBeNull().hex shouldBe "BBBBBB"

        vm.closeHistory()
        runCurrent()
        keys.last() shouldBe null
    }

    @Test
    fun `a leg the loaded positions don't match asks for the flight list again once per aircraft and revision`() = historyTest {
        offering()
        fly("CCCCCC")
        // The server counts 5 points, 3 are loaded
        listFlights(pointCount = 5)
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().statsGraph shouldBe StatsGraph.Mismatch
        repeat(5) {
            vm.seekHistory(noonOf(newestDay) + it * 20_000L)
            runCurrent()
        }
        // Its answer wasn't ready, the same revision isn't asked again
        mismatchRefreshes shouldBe listOf("CCCCCC" to "r1")

        listFlights(pointCount = 5, revision = "r2")
        runCurrent()
        repeat(3) {
            vm.seekHistory(noonOf(newestDay) + it * 20_000L)
            runCurrent()
        }

        vm.historyView.value.shouldNotBeNull().statsGraph shouldBe StatsGraph.Mismatch
        mismatchRefreshes shouldBe listOf("CCCCCC" to "r1", "CCCCCC" to "r2")
    }

    @Test
    fun `the list of the aircraft highlighted before neither shows nor is asked again for the new one`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        // The server counts 5 points, 3 are loaded
        listFlights(pointCount = 5)
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().statsGraph shouldBe StatsGraph.Mismatch

        // The loader still holds the list of CCCCCC
        vm.onAircraftTapped("AAAAAA")
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "AAAAAA"
            it.statsFlight shouldBe null
            it.statsGraph shouldBe null
            it.statsEmpty shouldBe StatsEmpty.LOADING
        }
        mismatchRefreshes shouldBe listOf("CCCCCC" to "r1")

        listFlights(pointCount = 5, hex = "AAAAAA")
        runCurrent()

        vm.historyView.value.shouldNotBeNull().statsGraph shouldBe StatsGraph.Mismatch
        mismatchRefreshes shouldBe listOf("CCCCCC" to "r1", "AAAAAA" to "r1")
    }

    @Test
    fun `Retry asks for a flight list that failed again, not the history's hours`() = historyTest {
        offering()
        fly("CCCCCC")
        statsLegs.state.value = StatsLegs.Failed(retryable = true)
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()
        runCurrent()
        val sent = server.requests.size

        vm.historyView.value.shouldNotBeNull().let {
            it.statsEmpty shouldBe StatsEmpty.FAILED
            it.showRetry shouldBe true
        }

        vm.retryHistory()
        runCurrent()

        statsLegs.retries shouldBe 1
        server.requests.size shouldBe sent

        // Asking again won't help
        statsLegs.state.value = StatsLegs.Failed(retryable = false)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().showRetry shouldBe false
        vm.retryHistory()
        statsLegs.retries shouldBe 1
    }

    // Stats with the real flight list loader

    /** The hexes [flightLegsRepo] was asked for the list of, in order. */
    private val legCalls = mutableListOf<String>()
    private var legsAnswer: suspend (String) -> LegsResult = { LegsResult.NotReady }

    /** Access refreshes Stats' Retry asked for. */
    private var accessRefreshes = 0

    /**
     * The view models made from now on load Stats' flight list with a real [StatsLegsLoader] over [flightLegsRepo],
     * which answers [legsAnswer]; history offered as [offering] does, with the list [listed] and [entitled] to it.
     */
    private fun TestScope.realStatsLegs(listed: Boolean = true, entitled: Boolean = true) {
        access.value = mockk<AccessState>(relaxed = true) {
            every { hasHistoryTracks } returns true
            every { offersHistoryTracks } returns true
            every { hasHistoryLegs } returns listed
            every { offersHistoryLegs } returns (listed && entitled)
        }
        every { flightLegsRepo.cachedLegs(any()) } returns MutableStateFlow(null)
        every { flightLegsRepo.listRefused(any()) } returns MutableStateFlow(false)
        coEvery { flightLegsRepo.legs(any()) } coAnswers {
            val hex = firstArg<String>()
            legCalls += hex
            legsAnswer(hex)
        }
        coEvery { accessRepo.refreshThrottled("stats-legs-retry") } coAnswers { accessRefreshes++ }
        val clock = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }
        statsLegsLoaders = StatsLegsLoader.Factory(flightLegsRepo, accessRepo, clock)
    }

    /** [fly]'s two flights of [hex] as the server lists them. */
    private fun readyList(hex: String) = LegsResult.Ready(
        serverTime = now,
        cutoff = 0L,
        revision = "r1",
        legs = listOf(
            testLeg(noonOf(earlierDay), noonOf(earlierDay) + 2 * MINUTE, pointCount = 3),
            testLeg(noonOf(newestDay), noonOf(newestDay) + 2 * MINUTE, pointCount = 3),
        ),
        receivedAtElapsed = 0L,
    )

    /** CCCCCC's history with Stats on, its view model and the screen's collectors. */
    private fun TestScope.statsOnWithRealLoader(): Pair<NativeMapViewModel, Job> {
        fly("CCCCCC")
        val vm = viewModel(screen = false)
        val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            launch { vm.state.collect {} }
            launch { vm.historyView.collect {} }
        }
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()
        runCurrent()
        return vm to screen
    }

    @Test
    fun `the screen's collectors leaving and coming back keep Stats' flight list without asking again`() = historyTest {
        realStatsLegs()
        legsAnswer = { readyList(it) }
        val (vm, screen) = statsOnWithRealLoader()
        vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull().revision shouldBe "r1"
        legCalls shouldBe listOf("CCCCCC")

        screen.cancel()
        runCurrent()
        advanceTimeBy(FlightLegsRepo.LIST_REUSE_MS + 1)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            launch { vm.state.collect {} }
            launch { vm.historyView.collect {} }
        }
        runCurrent()

        vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull().revision shouldBe "r1"
        legCalls shouldBe listOf("CCCCCC")
    }

    @Test
    fun `F22 a list not ready is no longer asked once the screen stopped collecting`() = historyTest {
        realStatsLegs()
        legsAnswer = { LegsResult.NotReady }
        val (vm, screen) = statsOnWithRealLoader()
        vm.historyView.value.shouldNotBeNull().statsEmpty shouldBe StatsEmpty.NOT_READY
        legCalls.size shouldBe 1

        // The app goes to the background: nothing collects the history view anymore
        screen.cancel()
        runCurrent()
        val before = legCalls.size
        advanceTimeBy(10 * MINUTE)
        runCurrent()

        withClue("legs() calls before the screen stopped: $before") { legCalls.size shouldBe before }
    }

    @Test
    fun `switching to another aircraft and back while its list is asked asks for it once`() = historyTest {
        realStatsLegs()
        fly("AAAAAA")
        fly("BBBBBB")
        val answer = CompletableDeferred<LegsResult>()
        legsAnswer = { if (it == "AAAAAA") answer.await() else readyList(it) }
        val vm = pinnedHistory("AAAAAA", "BBBBBB")
        vm.onAircraftTapped("AAAAAA")
        vm.toggleHistoryStats()
        runCurrent()

        vm.onAircraftTapped("BBBBBB")
        runCurrent()
        vm.onAircraftTapped("AAAAAA")
        runCurrent()
        answer.complete(readyList("AAAAAA"))
        runCurrent()

        legCalls.filter { it == "AAAAAA" } shouldBe listOf("AAAAAA")
        vm.historyView.value.shouldNotBeNull().statsEmpty shouldBe null
    }

    @Test
    fun `Stats off and on while the list is asked asks for it once`() = historyTest {
        realStatsLegs()
        val answer = CompletableDeferred<LegsResult>()
        legsAnswer = { answer.await() }
        val (vm, _) = statsOnWithRealLoader()

        vm.toggleHistoryStats()
        runCurrent()
        vm.toggleHistoryStats()
        runCurrent()
        answer.complete(readyList("CCCCCC"))
        runCurrent()

        legCalls shouldBe listOf("CCCCCC")
        vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull().revision shouldBe "r1"
    }

    @Test
    fun `Retry without the flight list listed refreshes the access state, not the list`() = historyTest {
        realStatsLegs(listed = false)
        val (vm, _) = statsOnWithRealLoader()
        vm.historyView.value.shouldNotBeNull().showRetry shouldBe true

        vm.retryHistory()
        runCurrent()

        withClue("(access refreshes, legs() calls)") { (accessRefreshes to legCalls.toList()) shouldBe (1 to emptyList<String>()) }
    }

    @Test
    fun `Retry without the entitlement to the flight list refreshes the access state, not the list`() = historyTest {
        realStatsLegs(entitled = false)
        val (vm, _) = statsOnWithRealLoader()
        vm.historyView.value.shouldNotBeNull().let {
            it.statsEmpty shouldBe StatsEmpty.NOT_ENTITLED
            it.showRetry shouldBe true
        }

        vm.retryHistory()
        runCurrent()

        withClue("(access refreshes, legs() calls)") { (accessRefreshes to legCalls.toList()) shouldBe (1 to emptyList<String>()) }
    }

    @Test
    fun `Retry on a list not ready or a used up allowance asks for the list again at once`() = historyTest {
        realStatsLegs()
        legsAnswer = { LegsResult.NotReady }
        val (vm, _) = statsOnWithRealLoader()
        vm.historyView.value.shouldNotBeNull().statsEmpty shouldBe StatsEmpty.NOT_READY
        legCalls.size shouldBe 1

        vm.retryHistory()
        runCurrent()
        legCalls.size shouldBe 2

        legsAnswer = { LegsResult.AllowanceExhausted }
        vm.retryHistory()
        runCurrent()
        legCalls.size shouldBe 3
        vm.historyView.value.shouldNotBeNull().statsEmpty shouldBe StatsEmpty.ALLOWANCE

        vm.retryHistory()
        runCurrent()
        legCalls.size shouldBe 4
    }

    // Whole day

    @Test
    fun `a one-aircraft history offers no Whole day, also with its highlight cleared`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        sources.single().hexes shouldBe listOf("CCCCCC")
        vm.historyView.value.shouldNotBeNull().wholeDayOffered shouldBe false

        vm.toggleHistoryWholeDay()
        vm.onMapTapped()
        runCurrent()

        val cleared = vm.historyView.value.shouldNotBeNull()
        cleared.hex shouldBe null
        cleared.wholeDayOffered shouldBe false
        cleared.wholeDay shouldBe false
    }

    @Test
    fun `a one-aircraft history notes reduced detail by the Whole day it draws`() = historyTest {
        offering()
        fly("CCCCCC", earlier = false)
        // From noon on the newest day a point a second, every edge changing band: more lines than the line limit
        val start = noonOf(newestDay)
        val dense = (0..8_000).map { TrailPoint(52.0, 8.0, if (it % 2 == 0) 1_000.0 else 5_000.0, start + it * 1_000L) }
        server.script = { request ->
            val first = request.cursor?.hour ?: request.from
            server.response(
                (first until request.until step HOUR).map { hour ->
                    val points = dense.filter { it.observedAt >= hour && it.observedAt < hour + HOUR }
                    HistoryTrackHour(
                        hour = hour,
                        from = hour,
                        until = hour + HOUR,
                        coverage = HistoryHourStatus.COVERAGE_FULL,
                        isFinal = true,
                        aircraft = if (points.isEmpty()) emptyList() else listOf(
                            HistoryTrackAircraft(aircraftId = "cccccc", runs = emptyList(), segments = listOf(HistoryTrackSegment(points)))
                        ),
                    )
                }
            )
        }
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        sources.single().hexes shouldBe listOf("CCCCCC")

        val view = vm.historyView.value.shouldNotBeNull()
        view.wholeDay shouldBe false
        val timeline = view.timeline.shouldNotBeNull()
        // What the one-aircraft session draws: Whole day, in one colour
        ReplayOthers.policy(listOf(timeline), view.day.date).oneColour shouldBe true

        view.reducedDetail shouldBe true
    }

    @Test
    fun `a history of the selection and its pins offers Whole day, which toggles`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        vm.openHistory()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe false
        }

        vm.toggleHistoryWholeDay()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().wholeDay shouldBe true

        vm.onMapTapped()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe null
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe true
        }

        vm.toggleHistoryWholeDay()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().wholeDay shouldBe false
    }

    @Test
    fun `the oldest and newest days show only the part of the past 7 days they cover`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe newestDay
            it.shownStart shouldBe it.day.start
            it.shownEnd shouldBe now
        }

        while (vm.historyView.value.shouldNotBeNull().canGoBack) {
            vm.showHistoryDay(forward = false)
            runCurrent()
        }

        val from = MapAircraftProvider.historyRetentionStart(now)
        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe MapFrames.localDate(from, zone)
            (it.day.start < from) shouldBe true
            it.shownStart shouldBe from
            it.shownEnd shouldBe it.day.end
        }
    }

    @Test
    fun `Whole day stays on for another day of the same history`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryWholeDay()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().wholeDay shouldBe true

        vm.showHistoryDay(forward = false)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe earlierDay
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe true
        }

        vm.showHistoryDay(forward = true)
        runCurrent()
        vm.historyView.value.shouldNotBeNull().let {
            it.day.date shouldBe newestDay
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe true
        }

        vm.closeHistory()
        vm.openHistory()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().let {
            it.wholeDayOffered shouldBe true
            it.wholeDay shouldBe false
        }
    }

    @Test
    fun `the history of one pin offers no Whole day`() = historyTest {
        offering()
        fly("AAAAAA")
        val vm = pinnedHistory("AAAAAA")

        sources.single().hexes shouldBe listOf("AAAAAA")
        vm.historyView.value.shouldNotBeNull().wholeDayOffered shouldBe false
    }

    // Stats: the hours a flight runs into

    private val midnight: Long get() = newestDay.atStartOfDay(zone).toInstant().toEpochMilli()

    private val takeOff: Long get() = midnight - 3 * MINUTE

    /** Points a minute apart from 23:55 before [newestDay] through 00:02. */
    private fun flyOverMidnight(hex: String) = listOf(5L, 2L, 0L).forEach { server.fly(hex, midnight - it * MINUTE) }

    /** [answer]'s points before [takeOff] on the ground, from it on airborne and climbing 500 ft a minute. */
    private fun takingOff(answer: (HistoryTracksRequest) -> HistoryTracksResponse = server::answer) {
        server.script = { request ->
            val response = answer(request)
            response.copy(
                hours = response.hours.map { hour ->
                    hour.copy(
                        aircraft = hour.aircraft.map { aircraft ->
                            aircraft.copy(
                                segments = aircraft.segments.map { segment ->
                                    segment.copy(
                                        points = segment.points.map { point ->
                                            if (point.observedAt < takeOff) {
                                                point.copy(altitudeFeet = null, onGround = true)
                                            } else {
                                                point.copy(altitudeFeet = 1_000.0 + (point.observedAt - takeOff) / MINUTE * 500, onGround = false)
                                            }
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }
    }

    /** The pins' history, opened at 13:00 on [newestDay] with the whole day loaded. */
    private fun TestScope.pinnedHistory(vararg pins: String): NativeMapViewModel = viewModel().also { vm ->
        vm.init()
        pins.forEach { vm.onSidebarAircraftLongClicked(it) }
        vm.openPinnedHistory()
        runCurrent()
    }

    /** The page of the hour before [newestDay] for [id] alone. */
    private fun HistoryTracksRequest.shouldBeHourBeforeFor(id: String) {
        aircraftIds shouldBe listOf(id)
        from shouldBe midnight - HOUR
        until shouldBe midnight
    }

    /** As the server lists [takingOff]'s flight of [hex]: its 6 airborne points from [takeOff] to 00:02, the landing not seen. */
    private fun listFlightOverMidnight(hex: String = "AAAAAA") {
        statsLegs.state.value = readyLegs(
            hex,
            testLeg(takeOff, midnight + 2 * MINUTE, pointCount = 6, arrival = LegEvidence.INFERRED),
        )
    }

    @Test
    fun `Stats loads the hour the highlighted pin's flight took off in the day before, for that pin alone`() = historyTest {
        offering()
        flyOverMidnight("AAAAAA")
        flyOverMidnight("BBBBBB")
        takingOff()
        listFlightOverMidnight()
        val vm = pinnedHistory("AAAAAA", "BBBBBB")
        vm.onAircraftTapped("AAAAAA")
        server.gated = true
        val sent = server.requests.size

        vm.toggleHistoryStats()
        runCurrent()

        server.requests.drop(sent).single().shouldBeHourBeforeFor("aaaaaa")
        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "AAAAAA"
            it.statsFlight.shouldNotBeNull().cursorInRange shouldBe false
            it.statsHours shouldBe setOf(midnight - HOUR)
            it.statsTakeOff shouldBe StatsEnd.Seen(takeOff)
            it.statsGraph shouldBe StatsGraph.Loading
        }

        // The same hour, now for the other pin, once the loader has its list
        vm.onAircraftTapped("BBBBBB")
        listFlightOverMidnight("BBBBBB")
        runCurrent()

        server.requests.drop(sent + 1).single().shouldBeHourBeforeFor("bbbbbb")
        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "BBBBBB"
            it.statsGraph shouldBe StatsGraph.Loading
        }

        server.permit()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.statsTakeOff shouldBe StatsEnd.Seen(takeOff)
            it.statsLanding shouldBe StatsEnd.NotSeen
            it.statsGraph shouldBe StatsGraph.Complete
        }

        vm.onAircraftTapped("AAAAAA")
        listFlightOverMidnight("AAAAAA")
        runCurrent()

        server.requests.drop(sent + 2).single().shouldBeHourBeforeFor("aaaaaa")

        vm.toggleHistoryStats()
        runCurrent()
        server.permit()
        runCurrent()

        server.requests.size shouldBe sent + 3
        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "AAAAAA"
            it.statsTakeOff shouldBe null
            it.statsGraph shouldBe null
            // Its answer, no longer asked for, isn't taken in
            it.timeline.shouldNotBeNull().track.hours.none { hour -> hour.hour == midnight - HOUR } shouldBe true
        }
    }

    @Test
    fun `a flight's hour that failed to load shows its figures not loaded, and Retry loads it`() = historyTest {
        offering()
        flyOverMidnight("AAAAAA")
        flyOverMidnight("BBBBBB")
        var failing = true
        takingOff { request ->
            if (failing && request.from == midnight - HOUR) throw IOException("offline")
            server.answer(request)
        }
        listFlightOverMidnight()
        val vm = pinnedHistory("AAAAAA", "BBBBBB")
        vm.onAircraftTapped("AAAAAA")

        vm.toggleHistoryStats()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.statsGraph shouldBe StatsGraph.NotLoaded(retryable = true)
            // The ends come from the list, whatever loaded
            it.statsTakeOff shouldBe StatsEnd.Seen(takeOff)
            it.showRetry shouldBe true
        }

        failing = false
        vm.retryHistory()
        runCurrent()

        server.requests.filter { it.from == midnight - HOUR }.also { it.size shouldBe 2 }.forEach { it.shouldBeHourBeforeFor("aaaaaa") }
        vm.historyView.value.shouldNotBeNull().let {
            it.statsGraph shouldBe StatsGraph.Complete
            it.showRetry shouldBe false
        }
        // The list didn't fail
        statsLegs.retries shouldBe 0
    }

    @Test
    fun `while the day loads and the cursor is away from the flight Stats asks for the hour before the day at once`() = historyTest {
        offering()
        flyOverMidnight("AAAAAA")
        takingOff { request ->
            val start = request.cursor?.hour ?: request.from
            val next = (start + HOUR).takeIf { it < request.until }?.let { HistoryTracksCursor(it) }
            server.response(listOf(server.hour(start, request.aircraftIds)), next = next)
        }
        listFlightOverMidnight()
        server.gated = true
        val vm = pinnedHistory("AAAAAA")
        // The cursor's hour, then the day's first, which has the flight
        repeat(2) {
            server.permit()
            runCurrent()
        }
        vm.onAircraftTapped("AAAAAA")

        vm.toggleHistoryStats()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "AAAAAA"
            it.statsFlight.shouldNotBeNull().cursorInRange shouldBe false
            // The hour after the day is past the session's end
            it.statsHours shouldBe setOf(midnight - HOUR)
            it.statsGraph shouldBe StatsGraph.Loading
        }

        server.open()
        runCurrent()

        server.requests.filter { it.from == midnight - HOUR }.single().shouldBeHourBeforeFor("aaaaaa")
        vm.historyView.value.shouldNotBeNull().statsGraph shouldBe StatsGraph.Complete
    }

    // Stats: seeks on the graphs

    /**
     * CCCCCC's [fly] flights and one from 23:57 to 23:59 before [newestDay], listed; Stats on at 23:58 shows that one.
     * [pins] fly as [fly] does.
     */
    private fun TestScope.statsOnEvening(pins: List<String> = emptyList()): Pair<NativeMapViewModel, StatsFlight> {
        offering()
        fly("CCCCCC")
        server.fly("CCCCCC", midnight - 3 * MINUTE)
        pins.forEach { fly(it) }
        val evening = testLeg(midnight - 3 * MINUTE, midnight - MINUTE, pointCount = 3)
        statsLegs.state.value = readyLegs(
            "CCCCCC",
            testLeg(noonOf(earlierDay), noonOf(earlierDay) + 2 * MINUTE, pointCount = 3),
            evening,
            testLeg(noonOf(newestDay), noonOf(newestDay) + 2 * MINUTE, pointCount = 3),
        )
        val vm = selectedViewModel("CCCCCC", pins = pins)
        vm.openHistory()
        runCurrent()
        vm.toggleHistoryStats()
        vm.showHistoryDay(forward = false)
        runCurrent()
        vm.seekHistory(midnight - 2 * MINUTE)
        runCurrent()
        val flight = vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull()
        flight.leg shouldBe evening
        return vm to flight
    }

    private val NativeMapViewModel.statsLeg get() = historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull().leg

    @Test
    fun `a seek on the Stats graphs onto the next date changes day and cursor together and keeps the flight and the camera`() = historyTest {
        val (vm, evening) = statsOnEvening()
        val events = eventsOf(vm)
        val fits = events.filterIsInstance<NativeMapEvents.FitBounds>().size
        val views = viewsOf(vm)
        val replay = statsLegs.key.shouldNotBeNull().first().shouldNotBeNull().session as MapFrames.Replay
        val before = replay.state.value.revision

        // In the 5 minutes after its landing
        vm.seekHistoryGraph(midnight + 2 * MINUTE, evening)
        runCurrent()

        withClue("revision after the seek onto the next date") { replay.state.value.revision shouldBe before + 1 }
        views.last() shouldBe (newestDay to midnight + 2 * MINUTE)
        views.forEach { (day, cursor) -> Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate() shouldBe day }
        vm.historyView.value.shouldNotBeNull().statsFlight.shouldNotBeNull().let {
            it.leg shouldBe evening.leg
            it.cursorInRange shouldBe true
        }
        events.filterIsInstance<NativeMapEvents.FitBounds>().size shouldBe fits

        // And back
        val forth = replay.state.value.revision
        vm.seekHistoryGraph(midnight - 2 * MINUTE, evening)
        runCurrent()

        withClue("revision after the seek back") { replay.state.value.revision shouldBe forth + 1 }
        views.last() shouldBe (earlierDay to midnight - 2 * MINUTE)
        views.forEach { (day, cursor) -> Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate() shouldBe day }
        events.filterIsInstance<NativeMapEvents.FitBounds>().size shouldBe fits
    }

    @Test
    fun `a seek on the day timeline or a day arrow lets go of the flight a graph seek kept`() = historyTest {
        val (vm, evening) = statsOnEvening()
        vm.seekHistoryGraph(midnight + 2 * MINUTE, evening)
        runCurrent()
        vm.statsGraphLeg.shouldNotBeNull()

        // Still within the evening flight's range, which this day's flights don't include
        vm.seekHistory(midnight + 3 * MINUTE)
        runCurrent()

        vm.statsGraphLeg shouldBe null
        vm.statsLeg.firstAt shouldBe noonOf(newestDay)

        vm.seekHistoryGraph(midnight + 2 * MINUTE, evening)
        runCurrent()
        vm.statsLeg shouldBe evening.leg

        vm.showHistoryDay(forward = false)
        runCurrent()

        vm.statsGraphLeg shouldBe null
    }

    @Test
    fun `a highlight change lets go of the flight a graph seek kept, also once the aircraft is highlighted again`() = historyTest {
        val (vm, evening) = statsOnEvening(pins = listOf("AAAAAA"))
        vm.seekHistoryGraph(midnight + 2 * MINUTE, evening)
        runCurrent()
        vm.statsLeg shouldBe evening.leg

        vm.onAircraftTapped("AAAAAA")
        runCurrent()
        vm.historyView.value.shouldNotBeNull().hex shouldBe "AAAAAA"
        vm.statsGraphLeg shouldBe null

        vm.onAircraftTapped("CCCCCC")
        runCurrent()

        vm.historyView.value.shouldNotBeNull().let {
            it.hex shouldBe "CCCCCC"
            it.cursor shouldBe midnight + 2 * MINUTE
        }
        vm.statsLeg.firstAt shouldBe noonOf(newestDay)
    }

    // The map during the opening

    @Test
    fun `opening History while the map runs keeps live polling stopped until the history shows`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        liveCollections shouldBe 1
        server.gated = true

        vm.openHistory()

        vm.historyView.value shouldBe null
        vm.current.historyAction shouldBe HistoryAction.LOADING
        liveActive shouldBe 0

        server.open()
        repeat(10) { server.permit() }
        runCurrent()

        vm.historyView.value.shouldNotBeNull()
        liveCollections shouldBe 1
        liveActive shouldBe 0
    }

    @Test
    fun `a window asked for when the map opens never passes through live polling while it loads`() = historyTest {
        offering()
        fly("CCCCCC")
        server.gated = true
        mapRequests.publish(windowRequest)
        // Counted from the start: the screen inits the view model, then collects its state
        liveCollections shouldBe 0
        val vm = viewModel(screen = false)

        vm.init()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        runCurrent()

        // The fetch is suspended
        vm.historyView.value shouldBe null
        liveActive shouldBe 0
        liveCollections shouldBe 0

        server.open()
        repeat(10) { server.permit() }
        runCurrent()

        vm.historyView.value.shouldNotBeNull()
        liveCollections shouldBe 0
        liveActive shouldBe 0
    }

    @Test
    fun `back while History loads goes back to live without starting it over`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        server.gated = true
        vm.openHistory()
        liveActive shouldBe 0

        vm.onBack()

        liveActive shouldBe 1
        liveCollections shouldBe 2
        verify(exactly = 0) { provider.prepareResume() }

        server.open()
        repeat(10) { server.permit() }
        runCurrent()
        vm.historyView.value shouldBe null
    }

    @Test
    fun `closing History while it loads goes back to live without starting it over`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        server.gated = true
        vm.openHistory()

        vm.closeHistory()

        liveActive shouldBe 1
        verify(exactly = 0) { provider.prepareResume() }
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.historyAction shouldBe HistoryAction.READY
    }

    // Problems while a session is shown

    @Test
    fun `a used up allowance holding the session says so and offers no retry`() = historyTest {
        offering()
        fly("AAAAAA")
        server.script = { throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429) }
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.openPinnedHistory()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        val history = vm.historyView.value.shouldNotBeNull()
        history.retryable shouldBe false
        history.showRetry shouldBe false
        val sent = server.requests.size

        // Asking again would only wait for the allowance
        server.script = null
        vm.retryHistory()
        runCurrent()

        server.requests.size shouldBe sent
        vm.historyView.value.shouldNotBeNull().aircraftCount shouldBe 0
    }

    @Test
    fun `a locked session says so, asks for the access again and offers no retry`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.TIER_RESTRICTED, status = 403) }
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.openPinnedHistory()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe false
        coVerify { accessRepo.refreshThrottled(any()) }
    }

    @Test
    fun `a session refused for an outdated app asks for the update and offers no retry`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.APP_UPDATE_REQUIRED, status = 426) }
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.openPinnedHistory()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.UPDATE_REQUIRED))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe false
    }

    @Test
    fun `a revoked installation is a failure that can be retried`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.INSTALLATION_REVOKED, status = 403) }
        val vm = viewModel().apply { init() }
        val events = eventsOf(vm)
        vm.onSidebarAircraftLongClicked("AAAAAA")

        vm.openPinnedHistory()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.FAILED))
        vm.historyView.value.shouldNotBeNull().retryable shouldBe true
    }

    @Test
    fun `History still loading when the map stops being shown sends no more pages`() = historyTest {
        offering()
        fly("CCCCCC")
        pagedHourByHour()
        val vm = viewModel(screen = false)
        val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            launch { vm.state.collect {} }
            launch { vm.historyView.collect {} }
        }
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        server.gated = true
        vm.openHistory()
        repeat(3) { server.permit() }
        runCurrent()
        val sent = server.requests.size
        vm.historyView.value shouldBe null

        // The app goes to the background: nothing collects the map's frames anymore
        screen.cancel()
        runCurrent()
        repeat(5) { server.permit() }
        runCurrent()

        server.requests.size shouldBe sent
    }

    @Test
    fun `a window asked for while a history is shown opens without passing through live polling`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        vm.historyView.value.shouldNotBeNull()
        liveActive shouldBe 0
        val collections = liveCollections
        server.gated = true

        mapRequests.publish(windowRequest)
        runCurrent()

        liveCollections shouldBe collections
        liveActive shouldBe 0
        verify(exactly = 0) { provider.prepareResume() }
    }

    @Test
    fun `History whose pages keep arriving opens although all of them take longer than the timeout`() = historyTest {
        offering()
        fly("CCCCCC")
        pagedHourByHour()
        val vm = selectedViewModel("CCCCCC")
        val events = eventsOf(vm)
        server.gated = true

        vm.openHistory()
        // Every page succeeds, each a second after it went out
        repeat(8 * 24) {
            if (vm.historyView.value != null || events.historyNotes().isNotEmpty()) return@repeat
            advanceTimeBy(1_000)
            server.permit()
            runCurrent()
        }

        events.historyNotes() shouldBe emptyList()
        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"
    }

    @Test
    fun `History fits every aircraft of the day, also a pin whose positions arrive after the opening`() = historyTest {
        offering()
        fly("CCCCCC")
        server.fly("AAAAAA", noonOf(newestDay), latitude = 40.0)
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        val events = eventsOf(vm)

        vm.openHistory()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().aircraftCount shouldBe 2
        events.filterIsInstance<NativeMapEvents.FitBounds>().last().south shouldBe 40.0
    }

    @Test
    fun `Follow does nothing in a replay without a highlighted aircraft`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        val vm = selectedViewModel("CCCCCC", pins = listOf("AAAAAA"))
        vm.openHistory()
        runCurrent()
        vm.onMapTapped()
        vm.historyView.value.shouldNotBeNull().hex shouldBe null

        vm.toggleFollow()

        vm.current.toggles.follow shouldBe false
    }

    @Test
    fun `system Back while History opens cancels the opening and keeps the aircraft selected`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        server.gated = true
        vm.openHistory()
        vm.historyView.value shouldBe null
        liveActive shouldBe 0

        // No history is shown yet, so the screen's Back goes to the selection's onBack()
        vm.onBack()

        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        liveActive shouldBe 1
        server.open()
        repeat(10) { server.permit() }
        runCurrent()
        vm.historyView.value shouldBe null
    }

    @Test
    fun `Back while History opens on a followed live aircraft only cancels the opening and keeps following it`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        answer("CCCCCC", live = true)
        vm.toggleFollow()
        vm.current.toggles.follow shouldBe true
        server.gated = true
        vm.openHistory()
        vm.historyOpening.value shouldBe true

        vm.onBack()

        vm.historyOpening.value shouldBe false
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.toggles.follow shouldBe true
    }

    @Test
    fun `a window with the viewing allowance used up keeps the selection the map had and follows nothing`() = historyTest {
        offering()
        fly("CCCCCC")
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(noonOf(newestDay)))
        )
        val vm = selectedViewModel("AAAAAA")
        val events = eventsOf(vm)

        mapRequests.publish(windowRequest)
        runCurrent()

        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED))
        vm.historyView.value shouldBe null
        server.requests.shouldBeEmpty()
        sources.shouldBeEmpty()
        vm.current.selection shouldBe Selected.Aircraft("AAAAAA")
        vm.current.toggles.follow shouldBe false
    }

    @Test
    fun `a window the map opens with never polls live, also when the screen collects before init's work runs`() = historyTest {
        offering()
        fly("CCCCCC")
        mapRequests.publish(windowRequest)
        // A thread pool may run init()'s launched work after the screen already collects
        val late = LateLaunches(StandardTestDispatcher(testScheduler))
        val vm = viewModel(screen = false, dispatcher = late)

        vm.init()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        runCurrent()
        late.release()
        runCurrent()

        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"
        liveCollections shouldBe 0
    }

    @Test
    fun `History still loading when the map comes back after longer than the timeout opens instead of failing`() = historyTest {
        offering()
        fly("CCCCCC")
        pagedHourByHour()
        val vm = viewModel(screen = false)
        val events = eventsOf(vm)
        val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            launch { vm.state.collect {} }
            launch { vm.historyView.collect {} }
        }
        vm.init()
        vm.onAircraftTapped("CCCCCC")
        server.gated = true
        vm.openHistory()
        repeat(3) { server.permit() }
        runCurrent()
        vm.historyView.value shouldBe null

        // The app goes to the background for a minute
        screen.cancel()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.historyView.collect {} }
        runCurrent()
        server.open()
        repeat(8 * 24) { server.permit() }
        runCurrent()

        events.historyNotes() shouldBe emptyList()
        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"
    }

    @Test
    fun `a window whose history fails to load still follows the aircraft, as without history tracks`() = historyTest {
        offering()
        server.script = { throw IOException("offline") }
        val vm = requestedViewModel(windowRequest, whileRunning = true)
        val events = eventsOf(vm)
        events.historyNotes() shouldBe listOf(unavailable(NativeMapEvents.HistoryUnavailable.Reason.FAILED))

        answer("CCCCCC", live = true)
        runCurrent()

        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.toggles.follow shouldBe true
        events.filterIsInstance<NativeMapEvents.MoveCamera>().last().followJumpOf shouldBe Selected.Aircraft("CCCCCC")
    }

    @Test
    fun `a history over more than MAX_POINTS positions through history tracks keeps every position`() = historyTest {
        offering()
        // A position a second over six hours of the newest day: 21,600 positions, more than `AircraftHistoryTracks.MAX_POINTS`
        val start = noonOf(newestDay) - 6 * HOUR
        val end = noonOf(newestDay)
        server.script = { request ->
            val first = request.cursor?.hour ?: request.from
            server.response(
                (first until request.until step HOUR).map { hour ->
                    val points = (maxOf(hour, start) until minOf(hour + HOUR, end) step 1_000L)
                        .map { TrailPoint(52.0, 8.0, 35_000.0, it) }
                    server.hour(hour, emptyList()).copy(
                        aircraft = if (points.isEmpty()) {
                            emptyList()
                        } else {
                            listOf(HistoryTrackAircraft(aircraftId = "cccccc", runs = emptyList(), segments = listOf(HistoryTrackSegment(points))))
                        }
                    )
                }
            )
        }
        val vm = selectedViewModel("CCCCCC")
        vm.openHistory()
        runCurrent()
        vm.historyView.value.shouldNotBeNull().hex shouldBe "CCCCCC"

        vm.seekHistory(end - 10 * MINUTE)
        settle()
        vm.current.historyNote shouldBe HistoryNote.ESTIMATED

        // Older than the newest 20,000 positions, still kept
        vm.seekHistory(start + 10 * MINUTE)
        settle()
        vm.current.historyNote shouldBe HistoryNote.ESTIMATED
    }

    @Test
    fun `Back just as the opening's last page lands leaves the history that page published`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("CCCCCC")
        server.gated = true
        vm.openHistory()
        vm.historyOpening.value shouldBe true
        // The last page lands between Back seeing the opening still loading and Back ending it
        val lastPageLands = object : eu.darken.apl.common.debug.logging.Logging.Logger {
            var landed = false
            override fun log(
                priority: eu.darken.apl.common.debug.logging.Logging.Priority,
                tag: String,
                message: String,
                metaData: Map<String, Any>?,
            ) {
                if (message != "cancelOpening()" || landed) return
                landed = true
                server.open()
            }
        }
        eu.darken.apl.common.debug.logging.Logging.install(lastPageLands)
        try {
            vm.historyBack()
        } finally {
            eu.darken.apl.common.debug.logging.Logging.remove(lastPageLands)
        }
        runCurrent()

        lastPageLands.landed shouldBe true
        vm.historyView.value shouldBe null
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
    }

    // A flight's history, opened only after the flight list's point check

    /** CCCCCC's positions at noon on [newestDay], one a minute. */
    private val flightLeg: LongRange get() = noonOf(newestDay)..noonOf(newestDay) + 2 * MINUTE

    @Test
    fun `a flight's history opens at its departure once checked, selecting the aircraft and keeping the pins and isolation`() = historyTest {
        offering()
        fly("CCCCCC")
        fly("AAAAAA")
        val vm = viewModel().apply { init() }
        vm.onSidebarAircraftLongClicked("AAAAAA")
        vm.toggleIsolate()
        vm.current.isolating shouldBe true
        vm.current.selection shouldBe null
        val departure = noonOf(newestDay) - 30 * MINUTE
        var checked: List<Long>? = null

        val opening = vm.openAircraftHistory("CCCCCC", departure, flightLeg) { points ->
            checked = points.map { it.observedAt }
            points.size == 3
        }
        runCurrent()

        opening.shouldBeInstanceOf<CheckedSessionOpening.Opened>()
        checked shouldBe flightLeg.step(MINUTE).toList()
        val source = sources.single()
        source.hexes shouldBe listOf("CCCCCC", "AAAAAA")
        source.highlight shouldBe "CCCCCC"
        vm.current.selection shouldBe Selected.Aircraft("CCCCCC")
        vm.current.pinned shouldBe listOf("AAAAAA")
        vm.current.toggles.isolate shouldBe true
        val history = vm.historyView.value.shouldNotBeNull()
        history.hex shouldBe "CCCCCC"
        history.cursor shouldBe departure
        history.day.date shouldBe newestDay
    }

    @Test
    fun `a flight's history whose check fails leaves the live map and the selection as they were`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("BBBBBB", pins = listOf("AAAAAA"))
        liveActive shouldBe 1

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { false } shouldBe
            CheckedSessionOpening.Mismatch
        runCurrent()

        sources.single().hexes shouldBe listOf("CCCCCC", "AAAAAA")
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        vm.current.pinned shouldBe listOf("AAAAAA")
        vm.historyView.value shouldBe null
        liveActive shouldBe 1
    }

    @Test
    fun `a flight's history whose check fails leaves the history shown before`() = historyTest {
        offering()
        fly("BBBBBB")
        fly("CCCCCC")
        val vm = selectedViewModel("BBBBBB")
        vm.openHistory()
        val shown = vm.historyView.value.shouldNotBeNull()
        shown.hex shouldBe "BBBBBB"

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { false } shouldBe
            CheckedSessionOpening.Mismatch
        runCurrent()

        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        val history = vm.historyView.value.shouldNotBeNull()
        history.hex shouldBe "BBBBBB"
        history.day shouldBe shown.day
        history.cursor shouldBe shown.cursor
        liveActive shouldBe 0
    }

    @Test
    fun `without history tracks a flight's history loads nothing and changes nothing`() = historyTest {
        offering(tracks = false)
        fly("CCCCCC")
        val vm = selectedViewModel("BBBBBB")
        var checks = 0

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) {
            checks++
            true
        } shouldBe CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.FAILED)

        checks shouldBe 0
        sources shouldBe emptyList()
        server.requests shouldBe emptyList()
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        liveActive shouldBe 1
    }

    @Test
    fun `a flight's history the tier lacks history tracks for says there is no access and loads nothing`() = historyTest {
        offering(offered = false)
        fly("CCCCCC")
        val vm = selectedViewModel("BBBBBB")

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { true } shouldBe
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)

        sources shouldBe emptyList()
        server.requests shouldBe emptyList()
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        liveActive shouldBe 1
    }

    @Test
    fun `a flight's history with the viewing allowance used up says the limit is reached and loads nothing`() = historyTest {
        offering()
        fly("CCCCCC")
        val vm = selectedViewModel("BBBBBB")
        viewing.value = AircraftRepo.MapViewingState.Waiting(
            AircraftRepo.ViewingState.Reason.Exhausted(Instant.ofEpochMilli(noonOf(newestDay)))
        )

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { true } shouldBe
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)

        sources shouldBe emptyList()
        server.requests shouldBe emptyList()
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        liveActive shouldBe 1
    }

    @Test
    fun `after a history page used up the daily allowance a flight's history says the limit is reached and loads nothing`() = historyTest {
        offering()
        fly("CCCCCC")
        val coordinator = RequestCoordinator(
            mockk<AccessRepo> { every { state } returns MutableStateFlow(null) },
            object : MonotonicClock {
                override fun elapsed(): Long = testScheduler.currentTime
            },
        )
        // A history page ran into the limit through the coordinator, the live provider never saw the 429
        shouldThrow<ServerApiException> {
            coordinator.execute(Bucket.VIEWING) {
                throw ServerApiException(code = ServerCodes.DAILY_ALLOWANCE_EXHAUSTED, status = 429, retryAfterSeconds = 3_600)
            }
        }
        val vm = selectedViewModel("BBBBBB", coordinator = coordinator)
        viewing.value shouldBe null
        var checked = false

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { checked = true; true } shouldBe
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.LIMIT_REACHED)

        checked shouldBe false
        sources shouldBe emptyList()
        server.requests shouldBe emptyList()
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        liveActive shouldBe 1
    }

    @Test
    fun `a flight's history the server locks says there is no access and asks for the access again`() = historyTest {
        offering()
        server.script = { throw ServerApiException(code = ServerCodes.TIER_RESTRICTED, status = 403) }
        val vm = selectedViewModel("BBBBBB")

        vm.openAircraftHistory("CCCCCC", noonOf(newestDay) - 30 * MINUTE, flightLeg) { true } shouldBe
            CheckedSessionOpening.NotEstablished(NativeMapEvents.HistoryUnavailable.Reason.NO_ACCESS)
        runCurrent()

        coVerify { accessRepo.refreshThrottled("history-restricted") }
        vm.current.selection shouldBe Selected.Aircraft("BBBBBB")
        vm.historyView.value shouldBe null
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
    }
}

/**
 * Holds back the view model's own launches (those carrying its error handler) until [release], everything else, its
 * shared flows included, runs on [next] at once.
 */
@OptIn(InternalCoroutinesApi::class)
private class LateLaunches(private val next: TestDispatcher) : CoroutineDispatcher(), Delay by next {
    private var held: MutableList<Pair<CoroutineContext, Runnable>>? = mutableListOf()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val held = held
        if (held != null && context[CoroutineExceptionHandler] != null) held += context to block else next.dispatch(context, block)
    }

    fun release() {
        val all = held ?: return
        held = null
        all.forEach { (context, block) -> next.dispatch(context, block) }
    }
}

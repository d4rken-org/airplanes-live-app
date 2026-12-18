package eu.darken.apl.map.ui

import android.content.Context
import android.location.Location
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import eu.darken.apl.airport.core.AirportFlightsRepo
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.flight.Airport
import eu.darken.apl.common.flight.FlightRepo
import eu.darken.apl.common.flight.FlightRoute
import eu.darken.apl.common.flight.PathPoint
import eu.darken.apl.common.flight.PredictedPath
import eu.darken.apl.common.flight.PredictedPathRepo
import eu.darken.apl.common.flight.PredictedPathResult
import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftHistoryTracks
import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapPlane
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.MapViewport
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.core.PredictedLine
import eu.darken.apl.map.core.overlay.OverlayRepo
import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.PredictedPathDto
import eu.darken.apl.server.api.PredictedPathResponse
import eu.darken.apl.server.api.RouteLookupRequest
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.server.status.ServerStatus
import eu.darken.apl.server.status.ServerStatusTracker
import eu.darken.apl.upgrade.UpgradeRepo
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class NativeMapViewModelPredictedPathTest : BaseTest() {

    // The request cadence, driven directly

    private val keyA = PredictedPathKey("3C65A3", "DLH123")
    private val keyB = PredictedPathKey("4B1812", "SWR17")

    private fun path(destination: String = "KJFK", lon: Double = 1.0) = PredictedPath(
        segments = listOf(listOf(PathPoint(0.0, 0.0), PathPoint(0.0, lon))),
        flownAt = Instant.EPOCH,
        destinationIcao = destination,
    )

    private val TestScope.clock: MonotonicClock
        get() = object : MonotonicClock {
            override fun elapsed(): Long = testScheduler.currentTime
        }

    /** Builds the answer from the time of the ask. */
    private fun interface Answer {
        fun at(now: Long): PredictedPathResult
    }

    private fun found(p: PredictedPath = path()) = Answer { now -> PredictedPathResult.Found(p, now) }

    private val serverNone = Answer { now -> PredictedPathResult.None(now) }

    private val notAsked = Answer { PredictedPathResult.None(null) }

    private fun unavailableFor(ms: Long) = Answer { now -> PredictedPathResult.Unavailable(now + ms) }

    /** Answers each ask with the next of [answers], the last one repeats. Null suspends until cancelled. */
    private class FakeFetch(vararg answers: Pair<PredictedPathKey, List<Answer?>>) {
        private val answers = answers.toMap()
        val asks = mutableListOf<Pair<PredictedPathKey, Long>>()

        fun on(scope: TestScope): suspend (AircraftHex, String) -> PredictedPathResult = { hex, callsign ->
            val key = PredictedPathKey(hex, callsign)
            val now = scope.testScheduler.currentTime
            val list = answers.getValue(key)
            val answer = list[minOf(asks.count { it.first == key }, list.size - 1)]
            asks.add(key to now)
            if (answer == null) awaitCancellation() else answer.at(now)
        }
    }

    private class Collected(val values: MutableList<ServerPathState>, val job: Job)

    private fun TestScope.record(flow: Flow<ServerPathState>): Collected {
        val values = mutableListOf<ServerPathState>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { values.add(it) } }
        return Collected(values, job)
    }

    @Test
    fun `the first ask goes out once a key is set and allowed, with no path until it answers`() = runTest {
        val answer = CompletableDeferred<PredictedPathResult>()
        val asks = mutableListOf<PredictedPathKey>()
        val key = MutableStateFlow<PredictedPathKey?>(null)
        val values = record(
            predictedPathRequests(key, MutableStateFlow(true), { hex, callsign ->
                asks.add(PredictedPathKey(hex, callsign))
                answer.await()
            }, clock),
        ).values

        values shouldContainExactly listOf(ServerPathState(null, null))
        asks.shouldBeEmpty()

        key.value = keyA

        asks shouldContainExactly listOf(keyA)
        values shouldContainExactly listOf(ServerPathState(null, null), ServerPathState(keyA, null))

        answer.complete(PredictedPathResult.Found(path(), testScheduler.currentTime))
        runCurrent()

        values.last() shouldBe ServerPathState(keyA, path())
    }

    @Test
    fun `an answer is asked again after five minutes, not before`() = runTest {
        val fetch = FakeFetch(keyA to listOf(found()))
        record(predictedPathRequests(MutableStateFlow(keyA), MutableStateFlow(true), fetch.on(this), clock))

        fetch.asks.size shouldBe 1

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS - 1)
        fetch.asks.size shouldBe 1

        advanceTimeBy(2)
        fetch.asks shouldContainExactly listOf(keyA to 0L, keyA to PredictedPathRepo.ANSWER_TTL_MS)
    }

    @Test
    fun `a server's none is asked again after five minutes`() = runTest {
        val fetch = FakeFetch(keyA to listOf(serverNone))
        val values = record(predictedPathRequests(MutableStateFlow(keyA), MutableStateFlow(true), fetch.on(this), clock)).values

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS + 1)

        fetch.asks.size shouldBe 2
        values shouldContainExactly listOf(ServerPathState(keyA, null))
    }

    @Test
    fun `a callsign change asks at once and drops the previous path`() = runTest {
        val renamed = keyA.copy(callsign = "DLH124")
        val fetch = FakeFetch(keyA to listOf(found()), renamed to listOf(null))
        val key = MutableStateFlow<PredictedPathKey?>(keyA)
        val values = record(predictedPathRequests(key, MutableStateFlow(true), fetch.on(this), clock)).values
        advanceTimeBy(1_000)

        key.value = renamed

        fetch.asks shouldContainExactly listOf(keyA to 0L, renamed to 1_000L)
        values.last() shouldBe ServerPathState(renamed, null)
    }

    @Test
    fun `another aircraft to the same destination never gets the previous one's path`() = runTest {
        val fetch = FakeFetch(keyA to listOf(found()), keyB to listOf(null))
        val key = MutableStateFlow<PredictedPathKey?>(keyA)
        val values = record(predictedPathRequests(key, MutableStateFlow(true), fetch.on(this), clock)).values

        key.value = keyB
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        values.filter { it.key == keyB }.map { it.path } shouldContainExactly listOf(null)
        values.filter { it.path != null }.forEach { it.key shouldBe keyA }
    }

    @Test
    fun `nothing is asked while not allowed`() = runTest {
        // The switch, Pro, the server's offer and the history all end up as this one input
        val fetch = FakeFetch(keyA to listOf(found()))
        val values = record(predictedPathRequests(MutableStateFlow(keyA), MutableStateFlow(false), fetch.on(this), clock)).values

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        fetch.asks.shouldBeEmpty()
        values shouldContainExactly listOf(ServerPathState(keyA, null))
    }

    @Test
    fun `no longer allowed drops the path at once and stops asking`() = runTest {
        val fetch = FakeFetch(keyA to listOf(found()))
        val allowed = MutableStateFlow(true)
        val values = record(predictedPathRequests(MutableStateFlow(keyA), allowed, fetch.on(this), clock)).values
        values.last() shouldBe ServerPathState(keyA, path())

        allowed.value = false

        values.last() shouldBe ServerPathState(keyA, null)
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)
        fetch.asks.size shouldBe 1
    }

    @Test
    fun `unavailable keeps the previous path and asks again at its retry time`() = runTest {
        val fetch = FakeFetch(keyA to listOf(found(), unavailableFor(60_000), found(path(lon = 2.0))))
        val values = record(predictedPathRequests(MutableStateFlow(keyA), MutableStateFlow(true), fetch.on(this), clock)).values

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS + 1)
        fetch.asks.size shouldBe 2
        values.last() shouldBe ServerPathState(keyA, path())

        advanceTimeBy(60_000 - 2)
        fetch.asks.size shouldBe 2
        advanceTimeBy(2)

        fetch.asks.map { it.second } shouldContainExactly listOf(
            0L,
            PredictedPathRepo.ANSWER_TTL_MS,
            PredictedPathRepo.ANSWER_TTL_MS + 60_000,
        )
        values shouldContainExactly listOf(
            ServerPathState(keyA, null),
            ServerPathState(keyA, path()),
            ServerPathState(keyA, path(lon = 2.0)),
        )
    }

    @Test
    fun `a none that is not the server's answer stops asking until an input changes`() = runTest {
        val fetch = FakeFetch(keyA to listOf(notAsked))
        val allowed = MutableStateFlow(true)
        val key = MutableStateFlow<PredictedPathKey?>(keyA)
        record(predictedPathRequests(key, allowed, fetch.on(this), clock))

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)
        fetch.asks.size shouldBe 1

        allowed.value = false
        runCurrent()
        allowed.value = true
        runCurrent()
        fetch.asks.size shouldBe 2

        key.value = null
        runCurrent()
        key.value = keyA
        runCurrent()
        fetch.asks.size shouldBe 3
    }

    @Test
    fun `a none from the time of an answer, as after a tier refusal, is asked again and a path then shows`() = runTest {
        val fetch = FakeFetch(keyA to listOf(serverNone, found()))
        val allowed = MutableStateFlow(true)
        val values = record(predictedPathRequests(MutableStateFlow(keyA), allowed, fetch.on(this), clock)).values
        values.last() shouldBe ServerPathState(keyA, null)

        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS + 1)

        fetch.asks shouldContainExactly listOf(keyA to 0L, keyA to PredictedPathRepo.ANSWER_TTL_MS)
        values.last() shouldBe ServerPathState(keyA, path())
    }

    @Test
    fun `collecting again within five minutes is answered from the repo without a request`() = runTest {
        val endpoint = mockk<ServerEndpoint>()
        coEvery { endpoint.predictedPath(any(), any()) } returns PredictedPathResponse(
            serverTime = 0L,
            callsign = "DLH123",
            status = PredictedPathResponse.STATUS_FOUND,
            path = PredictedPathDto(
                segments = listOf(listOf(listOf(0.0, 0.0), listOf(0.0, 1.0))),
                flownAt = 0L,
                destination = "KJFK",
            ),
        )
        val accessRepo = mockk<AccessRepo> {
            every { state } returns MutableStateFlow(mockk<AccessState> { every { offersPredictedPath } returns true })
            coEvery { awaitLoaded() } just Runs
        }
        val sessionManager = mockk<SessionManager> {
            coEvery { authed<Any>(any()) } coAnswers { firstArg<suspend (String) -> Any>().invoke("token") }
        }
        val repo = PredictedPathRepo(endpoint, sessionManager, accessRepo, clock, backgroundScope)
        val requests = predictedPathRequests(
            MutableStateFlow(keyA),
            MutableStateFlow(true),
            { hex, callsign -> repo.fetch(hex, callsign) },
            clock,
        )

        val first = record(requests)
        runCurrent()
        first.values.last() shouldBe ServerPathState(keyA, path())
        advanceTimeBy(60_000)
        first.job.cancel()

        advanceTimeBy(60_000)
        val second = record(requests)
        runCurrent()

        second.values.last() shouldBe ServerPathState(keyA, path())
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }

        // The remembered answer is renewed when it is five minutes old, not five minutes after collecting again
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS - 120_000 + 1)
        coVerify(exactly = 2) { endpoint.predictedPath(any(), any()) }
    }

    // The ViewModel

    private val viewModels = mutableListOf<NativeMapViewModel>()

    /** The progress ticker runs forever on the test's scheduler, it ends with the test. */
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

    private val route = FlightRoute(
        callsign = "DLH123",
        origin = Airport("AAAA", null, null, null, latitude = 0.0, longitude = 0.0),
        destination = Airport("BBBB", null, null, null, latitude = 0.0, longitude = 1.0),
        seenAt = Instant.now(),
    )

    /** Halfway along the route, more than 40 km out, flying east toward the destination. */
    private fun airborne(hex: AircraftHex = HEX, callsign: String = "DLH123") = FakeAircraft(
        hex = hex,
        callsign = callsign,
        onGround = false,
        groundTrack = 90f,
        location = mockk<Location> {
            every { latitude } returns 0.0
            every { longitude } returns 0.5
        },
        positionSeenAt = Instant.now(),
    )

    private fun frame(
        selectedDetails: Aircraft,
        selected: MapPlane? = null,
        viewport: MapViewport? = null,
    ) = MapAircraftProvider.Frame(
        traffic = emptyList(), trafficVersion = 1, fades = emptyMap(), selected = selected,
        selectedHex = selectedDetails.hex,
        selectedDetails = selectedDetails, selectedMissing = null, selectedTrail = emptyList(), selectedTrailHead = null,
        tracks = null, viewport = viewport, onScreen = emptyList(), shownCount = 0, capped = false, totalMatching = null,
    )

    /** Where [airborne] is drawn. */
    private val airbornePlane = MapPlane(
        hex = HEX,
        latitude = 0.0,
        longitude = 0.5,
        trackDegrees = 90f,
        altitudeFt = 30_000,
        groundSpeedKnots = 450,
        onGround = false,
        callsign = "DLH123",
        squawk = null,
        aircraftType = null,
        category = null,
        military = false,
        opacity = 1f,
    )

    private val flightRepo = mockk<FlightRepo>(relaxed = true) {
        every { getByHex(HEX) } returns flowOf(route)
        every { getByHex(HEX_B) } returns flowOf(route.copy(callsign = "SWR17"))
    }

    private val providerFrames = MutableStateFlow(frame(airborne()))

    private val provider = mockk<MapAircraftProvider>(relaxed = true) {
        every { frames } returns providerFrames
        every { state } returns MutableStateFlow(null)
    }

    private val accessState = MutableStateFlow<AccessState?>(null)

    private fun proInfo(pro: Boolean, settled: Boolean) = mockk<UpgradeRepo.Info>(relaxed = true) {
        every { isPro } returns pro
        every { isSettled } returns settled
    }

    private val upgradeInfo = MutableStateFlow(proInfo(pro = true, settled = true))

    private val predictedPathEnabled = MutableStateFlow(true)

    private val endpoint = mockk<ServerEndpoint>(relaxed = true)

    private fun <T> setting(value: T) = mockk<DataStoreValue<T>> {
        every { flow } returns MutableStateFlow(value)
    }

    private val mapSettings = mockk<MapSettings>(relaxed = true) {
        every { nativeMapStyle } returns setting(NativeMapStyle.AUTO.key)
        every { labelFields } returns flowOf(MapLabelFields())
        every { isAllTracksEnabled } returns setting(false)
        every { isPredictedPathEnabled } returns mockk<DataStoreValue<Boolean>> {
            every { flow } returns predictedPathEnabled
        }
        every { isMilitaryOnlyEnabled } returns setting(false)
        every { isMilitaryHighlightEnabled } returns setting(true)
        every { isWatchHighlightEnabled } returns setting(true)
        every { isRestoreLastViewEnabled } returns setting(false)
        every { aircraftKinds } returns setting(emptySet())
        every { mapTextScale } returns setting(1f)
        every { mapIconScale } returns setting(1f)
        every { enabledOverlays } returns setting(emptySet())
    }

    private fun TestScope.createViewModel(access: AccessState?): NativeMapViewModel {
        accessState.value = access
        val accessRepo = mockk<AccessRepo>(relaxed = true) {
            every { state } returns accessState
            coEvery { awaitLoaded() } just Runs
        }
        val sessionManager = mockk<SessionManager> {
            every { state } returns MutableStateFlow(SessionState.Unknown)
            coEvery { authed<Any>(any()) } coAnswers { firstArg<suspend (String) -> Any>().invoke("token") }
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
            flightRepo = flightRepo,
            locationManager2 = mockk(relaxed = true),
            provider = provider,
            accessRepo = accessRepo,
            serverClock = ServerClock(clock),
            mapRequests = MapRequests(),
            locationWatchCreator = mockk(relaxed = true),
            airportRepo = mockk(relaxed = true),
            sessionManager = sessionManager,
            shapesRepo = mockk(relaxed = true),
            upgradeRepo = mockk<UpgradeRepo> {
                every { upgradeInfo } returns this@NativeMapViewModelPredictedPathTest.upgradeInfo
            },
            compatibility = mockk<AppCompatibility> {
                every { state } returns MutableStateFlow(CompatState.Ok)
            },
            overlayRepo = mockk<OverlayRepo> {
                every { state } returns MutableStateFlow(OverlayState())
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
            predictedPathRepo = PredictedPathRepo(endpoint, sessionManager, accessRepo, clock, backgroundScope),
            recentFlightsLoaders = mockk(relaxed = true),
            flightLegsRepo = mockk(relaxed = true),
            statsLegsLoaders = FakeStatsLegs().factory,
        ).also { viewModels.add(it) }
    }

    private fun TestScope.showSelected(viewModel: NativeMapViewModel) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(dispatcher) { viewModel.routeDisplay.collect {} }
        backgroundScope.launch(dispatcher) { viewModel.predictedLine.collect {} }
        viewModel.onAircraftTapped(HEX)
        runCurrent()
    }

    private val greatCircle = PredictedLine.GreatCircle(HEX, "DLH123", PathPoint(0.0, 1.0))

    @Test
    fun `the sheet's route and the predicted line share one route lookup`() = vmTest {
        val viewModel = createViewModel(access = null)

        showSelected(viewModel)

        coVerify(exactly = 1) { flightRepo.prefetch(HEX, any()) }
    }

    @Test
    fun `without the server's offer the line is a great circle and nothing is asked`() = vmTest {
        val viewModel = createViewModel(access = mockk<AccessState>(relaxed = true) {
            every { offersPredictedPath } returns false
        })

        showSelected(viewModel)

        viewModel.predictedLine.value shouldBe greatCircle
        coVerify(exactly = 0) { endpoint.predictedPath(any(), any()) }
    }

    @Test
    fun `a selected aircraft outside the drawn area still gets its line`() = vmTest {
        providerFrames.value = frame(
            selectedDetails = airborne(),
            selected = airbornePlane,
            viewport = MapViewport(south = 40.0, north = 45.0, west = 10.0, east = 15.0, zoom = 8.0),
        )
        val viewModel = createViewModel(access = mockk<AccessState>(relaxed = true) {
            every { offersPredictedPath } returns false
        })

        showSelected(viewModel)

        viewModel.predictedLine.value shouldBe greatCircle
    }

    @Test
    fun `the great circle does not wait for the server's answer`() = vmTest {
        coEvery { endpoint.predictedPath(any(), any()) } coAnswers { awaitCancellation() }
        val viewModel = createViewModel(access = mockk<AccessState>(relaxed = true) {
            every { offersPredictedPath } returns true
        })

        showSelected(viewModel)

        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }
        viewModel.predictedLine.value shouldBe greatCircle
    }

    @Test
    fun `the line is dropped once nothing collects it`() = vmTest {
        val viewModel = createViewModel(access = mockk<AccessState>(relaxed = true) {
            every { offersPredictedPath } returns false
        })
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(dispatcher) { viewModel.routeDisplay.collect {} }
        val collector = backgroundScope.launch(dispatcher) { viewModel.predictedLine.collect {} }
        viewModel.onAircraftTapped(HEX)
        runCurrent()
        viewModel.predictedLine.value shouldBe greatCircle

        collector.cancel()
        advanceTimeBy(1_000)

        viewModel.predictedLine.value shouldBe null
    }

    private fun offering(history: Boolean = false) = mockk<AccessState>(relaxed = true) {
        every { offersPredictedPath } returns true
        every { hasAircraftHistory } returns history
        every { offersAircraftHistory } returns history
    }

    private fun foundTo(destination: String) = PredictedPathResponse(
        serverTime = 0L,
        callsign = "DLH123",
        status = PredictedPathResponse.STATUS_FOUND,
        path = PredictedPathDto(
            segments = listOf(listOf(listOf(0.0, 0.0), listOf(0.0, 1.0))),
            flownAt = 0L,
            destination = destination,
        ),
    )

    private val requestA = RouteLookupRequest("3c65a3", "DLH123")
    private val requestB = RouteLookupRequest("4b1812", "SWR17")

    /** The server's path to the route's destination, on which the aircraft flies. */
    private val pathA = PredictedLine.Path(
        hex = HEX,
        callsign = "DLH123",
        segments = listOf(listOf(PathPoint(0.0, 0.0), PathPoint(0.0, 1.0))),
        destination = PathPoint(0.0, 1.0),
    )

    /** Every line [viewModel] shows while the sheet's route is collected too. */
    private fun TestScope.linesOf(viewModel: NativeMapViewModel): List<PredictedLine?> {
        val lines = mutableListOf<PredictedLine?>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        backgroundScope.launch(dispatcher) { viewModel.routeDisplay.collect {} }
        backgroundScope.launch(dispatcher) { viewModel.predictedLine.collect { lines.add(it) } }
        return lines
    }

    @Test
    fun `another aircraft to the same destination never draws the previous one's path`() = vmTest {
        coEvery { endpoint.predictedPath(any(), requestA) } returns foundTo("BBBB")
        coEvery { endpoint.predictedPath(any(), requestB) } coAnswers { awaitCancellation() }
        val viewModel = createViewModel(access = offering())
        val lines = linesOf(viewModel)

        viewModel.onAircraftTapped(HEX)
        runCurrent()
        viewModel.predictedLine.value shouldBe pathA

        viewModel.onAircraftTapped(HEX_B)
        providerFrames.value = frame(airborne(HEX_B, "SWR17"))
        runCurrent()

        coVerify(exactly = 1) { endpoint.predictedPath(any(), requestB) }
        viewModel.predictedLine.value shouldBe PredictedLine.GreatCircle(HEX_B, "SWR17", PathPoint(0.0, 1.0))
        lines.filterIsInstance<PredictedLine.Path>().shouldNotBeEmpty()
        lines.filterIsInstance<PredictedLine.Path>().forEach { it shouldBe pathA }
        lines.filterNotNull().filter { it.hex == HEX_B }.forEach { it.shouldBeInstanceOf<PredictedLine.GreatCircle>() }
    }

    @Test
    fun `with the switch off nothing is asked and nothing is drawn`() = vmTest {
        coEvery { endpoint.predictedPath(any(), requestA) } returns foundTo("BBBB")
        predictedPathEnabled.value = false
        val viewModel = createViewModel(access = offering())
        val lines = linesOf(viewModel)

        viewModel.onAircraftTapped(HEX)
        runCurrent()
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        coVerify(exactly = 0) { endpoint.predictedPath(any(), any()) }
        viewModel.predictedLine.value shouldBe null
        lines.filterNotNull().shouldBeEmpty()
    }

    @Test
    fun `before Pro is settled nothing is asked and nothing is drawn`() = vmTest {
        coEvery { endpoint.predictedPath(any(), requestA) } returns foundTo("BBBB")
        upgradeInfo.value = proInfo(pro = true, settled = false)
        val viewModel = createViewModel(access = offering())
        val lines = linesOf(viewModel)

        viewModel.onAircraftTapped(HEX)
        runCurrent()
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        coVerify(exactly = 0) { endpoint.predictedPath(any(), any()) }
        viewModel.predictedLine.value shouldBe null
        lines.filterNotNull().shouldBeEmpty()
    }

    @Test
    fun `without Pro nothing is asked and nothing is drawn`() = vmTest {
        coEvery { endpoint.predictedPath(any(), requestA) } returns foundTo("BBBB")
        upgradeInfo.value = proInfo(pro = false, settled = true)
        val viewModel = createViewModel(access = offering())
        val lines = linesOf(viewModel)

        viewModel.onAircraftTapped(HEX)
        runCurrent()
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        coVerify(exactly = 0) { endpoint.predictedPath(any(), any()) }
        viewModel.predictedLine.value shouldBe null
        lines.filterNotNull().shouldBeEmpty()
    }

    @Test
    fun `while the history is shown nothing is asked and nothing is drawn`() = vmTest {
        coEvery { endpoint.predictedPath(any(), requestA) } returns foundTo("BBBB")
        val zone = ZoneId.systemDefault()
        val noon = LocalDate.of(2026, 10, 1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        coEvery { provider.loadHistory(HEX) } returns AircraftHistoryTracks.Track(
            points = listOf(0L, 60_000, 120_000).map { TrailPoint(48.0, 8.0, 35_000.0, noon + it) },
            maxGapMs = 300_000,
            from = noon - 3_600_000,
            until = noon + 3_600_000,
        )
        val viewModel = createViewModel(access = offering(history = true))
        val lines = linesOf(viewModel)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.historyView.collect {} }
        viewModel.onAircraftTapped(HEX)
        runCurrent()
        viewModel.predictedLine.value shouldBe pathA
        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }

        viewModel.openHistory()
        runCurrent()
        viewModel.historyView.value.shouldNotBeNull()
        val shownBefore = lines.size
        advanceTimeBy(PredictedPathRepo.ANSWER_TTL_MS * 3)

        coVerify(exactly = 1) { endpoint.predictedPath(any(), any()) }
        viewModel.predictedLine.value shouldBe null
        lines.drop(shownBefore).filterNotNull().shouldBeEmpty()
    }

    companion object {
        private const val HEX = "3C65A3"
        private const val HEX_B = "4B1812"
    }
}

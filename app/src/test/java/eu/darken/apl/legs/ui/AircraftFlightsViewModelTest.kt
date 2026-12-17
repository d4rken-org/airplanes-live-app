package eu.darken.apl.legs.ui

import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.navigation.NavEvent
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegCountResult
import eu.darken.apl.legs.core.LegEnd
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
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

class AircraftFlightsViewModelTest : BaseTest() {

    private val access = MutableStateFlow<AccessState?>(null)
    private val accessRepo = mockk<AccessRepo> { every { state } returns access }

    private val legCalls = mutableListOf<String>()
    private var onLegs: suspend (String) -> LegsResult = { ready(legs) }

    private val legsRepo = mockk<FlightLegsRepo> {
        every { cachedLegs(any()) } returns flowOf(null)
        every { listRefused(any()) } returns flowOf(false)
        coEvery { legs(any()) } coAnswers {
            legCalls += firstArg<String>()
            onLegs(firstArg())
        }
        coEvery { count(any()) } returns LegCountResult.Ready(endedFlights = 4, ongoing = false, cutoff = 0L)
    }

    private val pro = accessOf(listed = true, entitled = true)
    private val free = accessOf(listed = true, entitled = false)

    private fun accessOf(listed: Boolean, entitled: Boolean, count: Boolean = true) = mockk<AccessState>(relaxed = true) {
        every { hasHistoryLegs } returns listed
        every { offersHistoryLegs } returns (listed && entitled)
        every { offersHistoryLegCount } returns count
    }

    private fun leg(firstAt: Long, ongoing: Boolean = false) = FlightLeg(
        firstAt = firstAt,
        lastAt = firstAt + 1_000,
        pointCount = 10,
        ongoing = ongoing,
        departure = LegEnd(LegEvidence.OBSERVED, firstAt, null),
        arrival = if (ongoing) null else LegEnd(LegEvidence.OBSERVED, firstAt + 1_000, null),
        censoredStart = false,
        provisional = false,
        callsign = "DLH$firstAt",
    )

    private val legs = listOf(leg(1), leg(2), leg(3), leg(4), leg(5, ongoing = true))

    private fun ready(legs: List<FlightLeg>, revision: String = "r1") = LegsResult.Ready(
        serverTime = 0L,
        cutoff = 0L,
        revision = revision,
        legs = legs,
        receivedAtElapsed = 0L,
    )

    private val viewModels = mutableListOf<AircraftFlightsViewModel>()

    @BeforeEach
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun teardown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun TestScope.createViewModel() = AircraftFlightsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        accessRepo = accessRepo,
        recentFlightsLoaders = RecentFlightsLoader.Factory(
            legsRepo,
            accessRepo,
            object : MonotonicClock {
                override fun elapsed(): Long = 0L
            },
        ),
    ).also { vm ->
        viewModels += vm
        vm.init(HEX, "D-AIUA")
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
    }

    private fun TestScope.navEventsOf(vm: AircraftFlightsViewModel): List<NavEvent> {
        val events = mutableListOf<NavEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.navEvents.toList(events) }
        return events
    }

    @Test
    fun `every flight is asked for only while the screen is visible`() = runTest {
        access.value = pro
        val viewModel = createViewModel()
        viewModel.onVisible(false)
        legCalls.shouldBeEmpty()

        viewModel.onVisible(true)

        legCalls shouldBe listOf(HEX)
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(
            flights = RecentFlightsUiState.Flights(
                hex = HEX,
                legs = listOf(legs[4], legs[3], legs[2], legs[1], legs[0]),
                revision = "r1",
                hasMore = false,
            ),
            canUpgrade = false,
        )

        viewModel.onVisible(false)
        legCalls shouldBe listOf(HEX)

        // Started again, e.g. back from another app
        viewModel.onVisible(true)
        legCalls shouldBe listOf(HEX, HEX)
    }

    @Test
    fun `the state follows the loader and says when an upgrade helps`() = runTest {
        access.value = pro
        onLegs = { LegsResult.Failed(retryAtElapsed = 30_000) }
        val viewModel = createViewModel()
        viewModel.onVisible(true)
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(RecentFlightsUiState.Failed(retryable = true), false)

        onLegs = { ready(emptyList()) }
        viewModel.retry()
        legCalls.size shouldBe 2
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(RecentFlightsUiState.Empty, canUpgrade = false)

        // Pro ended while the screen was open
        access.value = free
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(RecentFlightsUiState.Locked(4), canUpgrade = true)

        access.value = accessOf(listed = false, entitled = false, count = false)
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(RecentFlightsUiState.Hidden, canUpgrade = false)
    }

    @Test
    fun `a flight tap opens that flight's history on the map, upgrade and back navigate`() = runTest {
        access.value = pro
        onLegs = { ready(legs, revision = "r1") }
        val viewModel = createViewModel()
        val navEvents = navEventsOf(viewModel)
        viewModel.onVisible(true)
        val shown = viewModel.state.value.flights as RecentFlightsUiState.Flights
        val target = MapOptions.ReplayLeg.of(shown.hex, shown.revision, shown.legs[1])
        val r1Target = MapOptions.ReplayLeg(
            hex = HEX,
            revision = "r1",
            firstAt = legs[3].firstAt,
            lastAt = legs[3].lastAt,
            pointCount = legs[3].pointCount,
            departureAt = legs[3].departure.at,
        )
        target shouldBe r1Target

        // Asked again before the tap: the row keeps what it was shown from
        val refreshed = legs.map { it.copy(firstAt = it.firstAt + 100, lastAt = it.lastAt + 200, pointCount = it.pointCount + 5) }
        onLegs = { ready(refreshed, revision = "r2") }
        viewModel.retry()
        viewModel.state.value shouldBe AircraftFlightsViewModel.State(
            flights = RecentFlightsUiState.Flights(HEX, refreshed.newestFirst(), revision = "r2", hasMore = false),
            canUpgrade = false,
        )

        viewModel.openFlight(target)
        viewModel.upgrade()
        viewModel.navUp()

        navEvents shouldBe listOf(
            NavEvent.GoTo(DestinationMap(MapOptions.focus(HEX).copy(replayLeg = r1Target))),
            NavEvent.GoTo(DestinationUpgrade),
            NavEvent.Up,
        )
    }

    companion object {
        private const val HEX = "3C6444"
    }
}

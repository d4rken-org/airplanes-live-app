package eu.darken.apl.legs.ui

import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.uix.ViewModel4
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.ui.DestinationMap
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Every flight of an aircraft in the last 7 days, asked for while the screen is [onVisible]. */
@HiltViewModel
class AircraftFlightsViewModel @Inject constructor(
    dispatcherProvider: DispatcherProvider,
    accessRepo: AccessRepo,
    recentFlightsLoaders: RecentFlightsLoader.Factory,
) : ViewModel4(
    dispatcherProvider = dispatcherProvider,
    tag = logTag("Legs", "Flights", "ViewModel"),
) {

    private val hexFlow = MutableStateFlow<AircraftHex?>(null)
    private val shown = MutableStateFlow(false)

    private val loader = recentFlightsLoaders.create(
        scope = vmScope,
        hex = hexFlow,
        visible = shown,
        limit = null,
    )

    val state: StateFlow<State> = combine(loader.state, accessRepo.state) { flights, access ->
        State(
            flights = flights,
            canUpgrade = access != null && access.hasHistoryLegs && !access.offersHistoryLegs,
        )
    }.stateIn(vmScope, SharingStarted.WhileSubscribed(), State(RecentFlightsUiState.Loading, canUpgrade = false))

    fun init(hex: AircraftHex, label: String?) {
        if (hexFlow.value == hex) return
        log(tag) { "init($hex, $label)" }
        hexFlow.value = hex
    }

    /** Whether the screen is at least started. */
    fun onVisible(visible: Boolean) {
        shown.value = visible
    }

    fun retry() = loader.retry()

    fun openFlight(target: MapOptions.ReplayLeg) {
        log(tag) { "openFlight($target)" }
        navTo(DestinationMap(mapOptions = MapOptions.focus(target.hex).copy(replayLeg = target)))
    }

    fun upgrade() = navTo(DestinationUpgrade)

    /** [canUpgrade]: the server lists past flights, but not for this tier. */
    data class State(
        val flights: RecentFlightsUiState,
        val canUpgrade: Boolean,
    )
}

package eu.darken.apl.legs.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.main.core.aircraft.AircraftHex

/** What the Recent flights section of an aircraft's sheet shows. */
sealed interface RecentFlightsUiState {

    /** The section is not shown. */
    data object Hidden : RecentFlightsUiState

    /** The list needs Pro; [count] is the number of ended flights it would show. */
    data class Locked(val count: Int) : RecentFlightsUiState

    data object Loading : RecentFlightsUiState

    /** [hex]'s [legs] newest first, at most the loader's limit; [revision] is the answer's they came from. */
    data class Flights(
        val hex: AircraftHex,
        val legs: List<FlightLeg>,
        val revision: String,
        val hasMore: Boolean,
    ) : RecentFlightsUiState

    data object Empty : RecentFlightsUiState

    /** The server can't tell yet. */
    data object NotReady : RecentFlightsUiState

    data object AllowanceExhausted : RecentFlightsUiState

    data class Failed(val retryable: Boolean) : RecentFlightsUiState
}

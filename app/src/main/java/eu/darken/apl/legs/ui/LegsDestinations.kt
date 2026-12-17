package eu.darken.apl.legs.ui

import eu.darken.apl.common.navigation.NavigationDestination
import kotlinx.serialization.Serializable

/** [label] is the aircraft's name as its sheet knows it, null without a registration or callsign. */
@Serializable
data class DestinationAircraftFlights(
    val hex: String,
    val label: String? = null,
) : NavigationDestination

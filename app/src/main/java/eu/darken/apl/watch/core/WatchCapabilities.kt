package eu.darken.apl.watch.core

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.types.Watch

/** What a watch offers beyond its alerts. All off but [hourList] and [mapBadge] for a filter without a legacy definition. */
data class WatchCapabilities(
    /** It can be checked for what it matches now. */
    val liveCheck: Boolean = false,
    /** It counts the aircraft it matches, the others match one aircraft. */
    val counts: Boolean = false,
    /** A picked hour lists its aircraft. */
    val hourList: Boolean = false,
    /** Picked hours open the area replay, also where the tier lacks it. */
    val areaReplay: Boolean = false,
    /** Seen hours open the aircraft's own history, also where the tier lacks it. */
    val directReplay: Boolean = false,
    /** The map tells it from what it draws of an aircraft; a badge on everything inside an area says nothing. */
    val mapBadge: Boolean = false,
) {
    companion object {
        val NONE = WatchCapabilities()

        fun of(filter: WatchFilter, access: AccessState?): WatchCapabilities {
            val type = LegacyWatchFilter.definitionOf(filter)?.type
                ?: return NONE.copy(hourList = access?.offersWatchHourAircraftAll == true, mapBadge = filter.badges)
            val isLocation = type == "location"
            return WatchCapabilities(
                liveCheck = true,
                counts = type == "squawk" || isLocation,
                hourList = if (isLocation) access?.offersWatchHourAircraft == true else access?.offersWatchHourAircraftAll == true,
                areaReplay = isLocation && access?.hasHistoryAreaTracks == true,
                directReplay = type == "hex" && access?.hasHistoryTracks == true,
                mapBadge = filter.badges,
            )
        }

        /** `{"squawk":["7600","7700"]}` badges both codes; `{"squawk":["7700"],"area":{...}}` would badge every 7700. */
        private val WatchFilter.badges: Boolean
            get() = singletonHex != null ||
                callsign.isNotEmpty() && this == WatchFilter(callsign = callsign) ||
                squawk.isNotEmpty() && this == WatchFilter(squawk = squawk)
    }
}

/** Flags that need no operation of the policy are the same for any [access], `capabilities(null)` included. */
fun Watch.capabilities(access: AccessState?): WatchCapabilities =
    decodedFilter?.let { WatchCapabilities.of(it, access) } ?: WatchCapabilities.NONE

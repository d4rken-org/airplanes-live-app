package eu.darken.apl.map.core

import eu.darken.apl.watch.core.WatchCapabilities
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.capabilities
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.types.Watch

/** The watches the map can tell from what it draws of an aircraft, see [WatchCapabilities.mapBadge]. */
data class MapWatches(
    val hexes: Set<String> = emptySet(),
    val callsigns: Map<String, List<WatchId>> = emptyMap(),
    val squawks: Map<String, List<WatchId>> = emptyMap(),
) {
    val isEmpty: Boolean get() = hexes.isEmpty() && callsigns.isEmpty() && squawks.isEmpty()

    fun matches(hex: String, callsign: String?, squawk: String?): Boolean =
        normalize(hex) in hexes || normalize(callsign) in callsigns || normalize(squawk) in squawks

    fun matches(plane: MapPlane): Boolean = matches(plane.hex, plane.callsign, plane.squawk)

    /** The callsign and squawk watches an aircraft matches. Its own hex watch has its own button. */
    fun matching(callsign: String?, squawk: String?): List<Match> {
        val byCallsign = normalize(callsign)?.let { key ->
            callsigns[key].orEmpty().map { Match(it, Match.Kind.CALLSIGN, key) }
        }
        val bySquawk = normalize(squawk)?.let { key ->
            squawks[key].orEmpty().map { Match(it, Match.Kind.SQUAWK, key) }
        }
        return byCallsign.orEmpty() + bySquawk.orEmpty()
    }

    data class Match(val id: WatchId, val kind: Kind, val value: String) {
        enum class Kind { CALLSIGN, SQUAWK }
    }

    companion object {
        /** Null for nothing to match, so a missing callsign can't meet a blank watch. */
        fun normalize(value: String?): String? = value?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

        fun from(watches: List<Watch>): MapWatches {
            val filters = watches
                .filter { it.capabilities(null).mapBadge }
                .mapNotNull { watch -> watch.decodedFilter?.let { watch.id to it } }
            fun idsBy(values: (WatchFilter) -> List<String>) = filters
                .flatMap { (id, filter) -> values(filter).mapNotNull { normalize(it)?.let { key -> key to id } } }
                .groupBy({ it.first }, { it.second })
            return MapWatches(
                hexes = filters.flatMap { (_, filter) -> filter.hex.mapNotNull { normalize(it) } }.toSet(),
                callsigns = idsBy { it.callsign },
                squawks = idsBy { it.squawk },
            )
        }
    }
}

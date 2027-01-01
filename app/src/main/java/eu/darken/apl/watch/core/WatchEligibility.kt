package eu.darken.apl.watch.core

import android.content.Context
import eu.darken.apl.R
import eu.darken.apl.common.ca.toCaString
import eu.darken.apl.common.error.HasLocalizedError
import eu.darken.apl.common.error.LocalizedError
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilter

enum class WatchFilterField {
    HEX,
    CALLSIGN,
    SQUAWK,
    AIRCRAFT_TYPE,
    CATEGORY,
    AIRLINE,
    MILITARY,
    AREA,
    ALTITUDE,
}

/** `{"squawk":["7700"],"area":{...}}` has [WatchFilterField.SQUAWK] and [WatchFilterField.AREA]. */
val WatchFilter.fields: Set<WatchFilterField>
    get() = buildSet {
        if (hex.isNotEmpty()) add(WatchFilterField.HEX)
        if (callsign.isNotEmpty()) add(WatchFilterField.CALLSIGN)
        if (squawk.isNotEmpty()) add(WatchFilterField.SQUAWK)
        if (aircraftType.isNotEmpty()) add(WatchFilterField.AIRCRAFT_TYPE)
        if (category.isNotEmpty()) add(WatchFilterField.CATEGORY)
        if (airline.isNotEmpty()) add(WatchFilterField.AIRLINE)
        if (military == true) add(WatchFilterField.MILITARY)
        if (area != null) add(WatchFilterField.AREA)
        if (altitudeFt != null) add(WatchFilterField.ALTITUDE)
    }

private const val TYPE_HEX = "hex"
private const val TYPE_CALLSIGN = "callsign"

private val LEGACY_TYPES = listOf(TYPE_HEX, TYPE_CALLSIGN, LegacyWatchTypes.SQUAWK, LegacyWatchTypes.LOCATION)

/** A field the policy lists no watch type for takes a policy that lists all of them. */
fun AccessState.allowsFilterField(field: WatchFilterField): Boolean = when (field) {
    WatchFilterField.HEX -> allowsWatchType(TYPE_HEX)
    WatchFilterField.CALLSIGN -> allowsWatchType(TYPE_CALLSIGN)
    WatchFilterField.SQUAWK -> allowsWatchType(LegacyWatchTypes.SQUAWK)
    WatchFilterField.AREA -> allowsWatchType(LegacyWatchTypes.LOCATION)
    WatchFilterField.AIRCRAFT_TYPE,
    WatchFilterField.CATEGORY,
    WatchFilterField.AIRLINE,
    WatchFilterField.MILITARY,
    WatchFilterField.ALTITUDE -> LEGACY_TYPES.all { allowsWatchType(it) }
}

/**
 * [allowsFilter] without the radius, which the editors check with their own tolerance. A filter a legacy
 * definition expresses goes by that definition's type, so an area with an altitude band is a location watch.
 */
internal fun AccessState.allowsFilterKind(filter: WatchFilter): Boolean {
    LegacyWatchFilter.definitionOf(filter)?.let { return allowsWatchType(it.type) }
    return filter.fields.all { allowsFilterField(it) }
}

fun AccessState.allowsFilter(filter: WatchFilter): Boolean {
    if (!allowsFilterKind(filter)) return false
    val area = filter.area ?: return true
    val maxRadius = maxLocationWatchRadiusKm ?: return true
    return area.radiusKm <= maxRadius
}

enum class WatchEligibility {
    AVAILABLE,
    TIER_EXCLUDED,
    NOT_LOADED,
    RESTRICTED,
    SESSION_UNUSABLE,
    REVOKED,
}

fun watchEligibility(fields: Set<WatchFilterField>, access: AccessState?, session: SessionState): WatchEligibility {
    // The session goes first: a cached policy that still allows the fields can outlive a revoked session
    if (session is SessionState.Revoked) return WatchEligibility.REVOKED
    if (session !is SessionState.Active) return WatchEligibility.SESSION_UNUSABLE
    if (access?.restricted == true) return WatchEligibility.RESTRICTED
    if (access == null || access.installationId != session.installationId) return WatchEligibility.NOT_LOADED
    if (!fields.all { access.allowsFilterField(it) }) return WatchEligibility.TIER_EXCLUDED
    return WatchEligibility.AVAILABLE
}

class WatchNotAllowedException : IllegalStateException("This watch is not part of this tier"), HasLocalizedError {

    override fun getLocalizedError(context: Context) = LocalizedError(
        throwable = this,
        label = R.string.watch_create_feeder_required.toCaString(),
        description = R.string.server_error_tier_restricted_msg.toCaString(),
    )
}

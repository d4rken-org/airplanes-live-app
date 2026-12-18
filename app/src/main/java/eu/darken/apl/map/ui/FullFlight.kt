package eu.darken.apl.map.ui

import eu.darken.apl.server.access.AccessState

/**
 * Full flight is part of the area replay and opens through history tracks: listed where the server has both, opened
 * where the tier has them, offered as the upgrade where it doesn't.
 */
internal val AccessState?.listsFullFlight: Boolean
    get() = this?.hasHistoryAreaTracks == true && hasHistoryTracks

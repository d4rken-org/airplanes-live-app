package eu.darken.apl.watch.core.types

import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.history.WatchCheck
import eu.darken.apl.watch.core.server.WatchServerStatus
import java.time.Instant

sealed interface Watch {

    val id: WatchId
    val addedAt: Instant
    val note: String
    val isNotificationEnabled: Boolean

    /** Changes whenever what the watch matches changes, and never returns to an earlier value. */
    val definitionRevision: Long

    val localGeneration: Long

    /** The label of a location watch, null for the others. */
    val name: String?

    /** What the watch matches as stored. */
    val filter: WatchFilterCodec.StoredResult

    /** Encoded `WatchAlertSettings` the user wants on the server, null for the default of none. */
    val alertSettings: String?

    val settingsGeneration: Long

    /** The watch's own notification channel, null for "Watch alerts". */
    val channelId: String?

    sealed interface Status {
        val watch: Watch
        val id: WatchId
            get() = watch.id
        val note: String
            get() = watch.note

        /** The server's last match, only for a watch it holds at the current definition. */
        val lastHit: WatchCheck?

        val tracked: Set<Aircraft>

        /** Null outside server mode and for a watch the server was never told about. */
        val server: WatchServerStatus?
    }

    companion object {
        /** One of the four kinds the create dialogs make when the filter says exactly that, else a [FilterWatch]. */
        fun from(row: WatchEntity): Watch {
            val stored = WatchFilterCodec.decodeStored(row.filter, row.filterFormat)
            val filter = (stored as? WatchFilterCodec.StoredResult.Decoded)?.filter ?: return FilterWatch(row, stored)
            val definition = LegacyWatchFilter.definitionOf(filter) ?: return FilterWatch(row, stored)
            return when (definition.type) {
                "hex" -> AircraftWatch(row, filter)
                "callsign" -> FlightWatch(row, filter)
                "squawk" -> SquawkWatch(row, filter)
                "location" -> LocationWatch(row, filter)
                else -> FilterWatch(row, stored)
            }
        }
    }
}

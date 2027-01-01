package eu.darken.apl.watch.core.db.types

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.makeWatchId
import java.time.Instant

@Entity(tableName = "watch")
data class WatchEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: WatchId = makeWatchId(),
    @ColumnInfo(name = "created_at") val createdAt: Instant = Instant.now(),
    /** The label of a location watch, null for the others. */
    @ColumnInfo(name = "name") val name: String? = null,
    @ColumnInfo(name = "note") val note: String = "",
    @ColumnInfo(name = "notification_enabled") val notificationEnabled: Boolean = false,
    @ColumnInfo(name = "channel_id") val channelId: String? = null,
    /** The canonical filter JSON, or the text kept verbatim for a [filterFormat] this build can't decode. */
    @ColumnInfo(name = "filter") val filter: String,
    /** [WatchFilterCodec.FORMAT_VERSION] it was written with; [FORMAT_UNCONVERTED] for a watch the upgrade could not map. */
    @ColumnInfo(name = "filter_format") val filterFormat: Int,
    @ColumnInfo(name = "definition_revision", defaultValue = "0") val definitionRevision: Long = 0,
    /** Raised with every local change the server has to learn about: the definition. */
    @ColumnInfo(name = "local_generation", defaultValue = "0") val localGeneration: Long = 0,
    /** What an aircraft watch's checks last saw, kept once the aircraft cache forgot it. */
    @ColumnInfo(name = "last_registration") val lastRegistration: Registration? = null,
    /** Encoded `WatchAlertSettings` the user wants on the server, null for the default of none. */
    @ColumnInfo(name = "alert_settings") val alertSettings: String? = null,
    @ColumnInfo(name = "settings_generation", defaultValue = "0") val settingsGeneration: Long = 0,
) {
    companion object {
        const val FORMAT_UNCONVERTED = 0

        fun of(
            filter: WatchFilter,
            id: WatchId = makeWatchId(),
            createdAt: Instant = Instant.now(),
            name: String? = null,
            note: String = "",
            notificationEnabled: Boolean = false,
            lastRegistration: Registration? = null,
            definitionRevision: Long = 0,
            localGeneration: Long = 0,
            alertSettings: String? = null,
            settingsGeneration: Long = 0,
        ) = WatchEntity(
            id = id,
            createdAt = createdAt,
            name = name,
            note = note,
            notificationEnabled = notificationEnabled,
            filter = WatchFilterCodec.encodeCanonical(filter),
            filterFormat = WatchFilterCodec.FORMAT_VERSION,
            definitionRevision = definitionRevision,
            localGeneration = localGeneration,
            lastRegistration = lastRegistration,
            alertSettings = alertSettings,
            settingsGeneration = settingsGeneration,
        )

        /** A watch the create dialogs and backups know, see [LegacyWatchTypes]. */
        fun legacy(
            definition: WatchDefinition,
            id: WatchId = makeWatchId(),
            createdAt: Instant = Instant.now(),
            name: String? = null,
            note: String = "",
            notificationEnabled: Boolean = false,
            lastRegistration: Registration? = null,
            definitionRevision: Long = 0,
            localGeneration: Long = 0,
            alertSettings: String? = null,
            settingsGeneration: Long = 0,
        ): WatchEntity {
            val filter = requireNotNull(LegacyWatchFilter.of(definition)) { "Not a legacy definition: $definition" }
            return of(
                filter = filter,
                id = id,
                createdAt = createdAt,
                name = name,
                note = note,
                notificationEnabled = notificationEnabled,
                lastRegistration = lastRegistration,
                definitionRevision = definitionRevision,
                localGeneration = localGeneration,
                alertSettings = alertSettings,
                settingsGeneration = settingsGeneration,
            )
        }
    }
}

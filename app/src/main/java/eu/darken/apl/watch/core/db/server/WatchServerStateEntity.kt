package eu.darken.apl.watch.core.db.server

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import eu.darken.apl.watch.core.WatchId
import java.time.Instant

/** What the server last said about one local watch, for the installation that sent it. */
@Entity(tableName = "watch_server_state")
data class WatchServerStateEntity(
    @PrimaryKey @ColumnInfo(name = "watch_id") val watchId: WatchId,
    @ColumnInfo(name = "installation_id") val installationId: String,
    /** Null until the server answered an upload. */
    @ColumnInfo(name = "server_watch_id") val serverWatchId: String? = null,
    @ColumnInfo(name = "server_revision") val serverRevision: Long? = null,
    /** One of the `UPLOAD_*` constants. */
    @ColumnInfo(name = "upload_state") val uploadState: String,
    /** The local generation of the upload in flight or sent last. */
    @ColumnInfo(name = "sent_generation") val sentGeneration: Long? = null,
    /** The local definition revision that [serverRevision] stands for. */
    @ColumnInfo(name = "acked_definition_revision") val ackedDefinitionRevision: Long? = null,
    @ColumnInfo(name = "status") val status: String? = null,
    @ColumnInfo(name = "pause_reason") val pauseReason: String? = null,
    @ColumnInfo(name = "presence") val presence: String? = null,
    @ColumnInfo(name = "event_seq", defaultValue = "0") val eventSeq: Long = 0,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Instant? = null,
    @ColumnInfo(name = "last_seen_aircraft_id") val lastSeenAircraftId: String? = null,
    /** Of [lastSeenAircraftId] in that sighting, they are replaced together. */
    @ColumnInfo(name = "last_seen_callsign") val lastSeenCallsign: String? = null,
    @ColumnInfo(name = "backfill") val backfill: String? = null,
    @ColumnInfo(name = "last_match_seq") val lastMatchSeq: Long? = null,
    @ColumnInfo(name = "last_match_at") val lastMatchAt: Instant? = null,
    /** Comma separated, like the seen hexes of a check. */
    @ColumnInfo(name = "last_match_aircraft_ids") val lastMatchAircraftIds: String? = null,
    @ColumnInfo(name = "last_match_total") val lastMatchTotal: Int? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "breadth_state") val breadthState: String? = null,
    @ColumnInfo(name = "breadth_cause") val breadthCause: String? = null,
    @ColumnInfo(name = "breadth_candidates") val breadthCandidates: Int? = null,
    @ColumnInfo(name = "breadth_candidate_limit") val breadthCandidateLimit: Int? = null,
    @ColumnInfo(name = "breadth_day") val breadthDay: Long? = null,
    @ColumnInfo(name = "breadth_hours_over_limit") val breadthHoursOverLimit: Int? = null,
    @ColumnInfo(name = "breadth_too_broad_hours") val breadthTooBroadHours: Int? = null,
    @ColumnInfo(name = "breadth_match_limit") val breadthMatchLimit: Int? = null,
    /** Encoded `WatchAlertSettings` the server last reported, null while it reported none. */
    @ColumnInfo(name = "server_alert_settings") val serverAlertSettings: String? = null,
    @ColumnInfo(name = "sent_alert_settings") val sentAlertSettings: String? = null,
    @ColumnInfo(name = "sent_settings_generation") val sentSettingsGeneration: Long? = null,
    @ColumnInfo(name = "acked_settings_generation") val ackedSettingsGeneration: Long? = null,
    @ColumnInfo(name = "upload_blocked_at") val uploadBlockedAt: Instant? = null,
    @ColumnInfo(name = "settings_blocked_at") val settingsBlockedAt: Instant? = null,
    /**
     * The list cursor from which the server reports this watch's matches as `aircraft_matched` events, so a
     * presence match past it stays quiet. Null while the server doesn't hold `matched` for the local settings.
     */
    @ColumnInfo(name = "aircraft_alerts_from_seq") val aircraftAlertsFromSeq: Long? = null,
    /**
     * The cursor of the list a selection with `matched` was built from, sent while no boundary existed. It becomes
     * [aircraftAlertsFromSeq] once a list shows the server holding that selection's settings, whether or not its
     * answer arrived.
     */
    @ColumnInfo(name = "pending_aircraft_alerts_from_seq") val pendingAircraftAlertsFromSeq: Long? = null,
) {
    companion object {
        const val UPLOAD_PENDING = "pending"
        const val UPLOAD_SYNCED = "synced"
        const val UPLOAD_REJECTED_INVALID = "rejected_invalid"
        const val UPLOAD_REJECTED_STORAGE = "rejected_storage"

        /** The server takes no filter-shaped watches; nothing was refused, so it is not in [UPLOAD_REFUSED]. */
        const val UPLOAD_FILTERS_UNAVAILABLE = "filters_unavailable"

        /**
         * First seen with a server copy this build can't decode: it might be newer than the local
         * watch, so it is not overwritten. Not refused either, so it is not in [UPLOAD_REFUSED].
         */
        const val UPLOAD_NOT_COMPARABLE = "not_comparable"

        /** The server neither stores nor monitors a watch in these states. */
        val UPLOAD_REFUSED = setOf(UPLOAD_REJECTED_INVALID, UPLOAD_REJECTED_STORAGE)

        /** The server is still filling the history of the held revision. */
        const val BACKFILL_PENDING = "pending"

        /** A [breadthState] the server reports, see `WatchListBreadth`. */
        const val BREADTH_TOO_BROAD = "too_broad"
    }
}

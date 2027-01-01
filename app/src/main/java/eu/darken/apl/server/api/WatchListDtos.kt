package eu.darken.apl.server.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * [pauseReason] is set exactly when [status] is "paused". A filter watch has [type] "filter", its
 * canonical object in [filter] and [breadth]; a legacy watch has the legacy fields instead.
 */
@Serializable
data class WatchListWatch(
    val localId: String,
    val watchId: String,
    val type: String,
    val value: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusKm: Double? = null,
    val minAltitudeFt: Int? = null,
    val maxAltitudeFt: Int? = null,
    val revision: Int,
    val status: String,
    val pauseReason: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val presence: String,
    val lastSeenAt: Long? = null,
    val lastSeenAircraftId: String? = null,
    val lastSeenCallsign: String? = null,
    val eventSeq: Long,
    val backfill: String,
    val enabled: Boolean? = null,
    val filter: JsonObject? = null,
    val breadth: WatchListBreadth? = null,
    val alertSettings: JsonObject? = null,
)

/** [state] is "pending", "ok" or "too_broad"; the figures the server sends depend on [cause]. */
@Serializable
data class WatchListBreadth(
    val state: String? = null,
    val cause: String? = null,
    val candidates: Int? = null,
    val candidateLimit: Int? = null,
    val day: Long? = null,
    val hoursOverLimit: Int? = null,
    val tooBroadHours: Int? = null,
    val matchLimit: Int? = null,
)

@Serializable
data class WatchListLimits(
    val maxActiveWatches: Int,
    val maxStoredWatches: Int,
)

@Serializable
data class WatchListResponse(
    val serverTime: Long,
    val revision: Long,
    val state: String,
    val limits: WatchListLimits,
    val watches: List<WatchListWatch>,
    val cursor: Long,
    val leasePausesAt: Long? = null,
    val deletesAt: Long? = null,
)

/** [baseline] is "present" or "absent". Either the legacy fields from [type] on or [filter], never both. */
@Serializable
data class WatchUpsertRequest(
    val type: String? = null,
    val value: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusKm: Double? = null,
    val minAltitudeFt: Int? = null,
    val maxAltitudeFt: Int? = null,
    val filter: JsonObject? = null,
    val expectedWatchRevision: Int? = null,
    val baseline: String? = null,
)

/** Names every stored watch exactly once, in the new priority order. */
@Serializable
data class SelectionRequest(
    val expectedListRevision: Long,
    val watches: List<SelectionEntry>,
)

/** Without [alertSettings] the watch keeps the settings the server has stored. */
@Serializable
data class SelectionEntry(
    val localId: String,
    val enabled: Boolean,
    val alertSettings: JsonObject? = null,
)

@Serializable
data class WatchMutationResponse(
    val listRevision: Long,
    val watch: WatchListWatch,
)

/** [created] is true when the server answered 201, the watch did not exist before. */
data class WatchUpsertResult(
    val created: Boolean,
    val mutation: WatchMutationResponse,
)

/**
 * [kind] is "matched", "cleared", "coverage_gap", "aircraft_matched" or "aircraft_unmatched"; a gap carries
 * [gapFrom] and [gapUntil] instead of a watch. [callsign] and [aircraft] belong to the first of [aircraftIds],
 * or for an aircraft event to [aircraftId]. Only an aircraft event carries [aircraftId], an "aircraft_unmatched"
 * its [reason] ("left" or "lost"), and [capReached] is only ever true.
 */
@Serializable
data class WatchEvent(
    val seq: Long,
    val kind: String,
    val observedAt: Long,
    val watchId: String? = null,
    val localId: String? = null,
    val revision: Int? = null,
    val aircraftIds: List<String>? = null,
    val totalMatching: Int? = null,
    val callsign: String? = null,
    val gapFrom: Long? = null,
    val gapUntil: Long? = null,
    val aircraft: WatchEventAircraft? = null,
    val aircraftId: String? = null,
    val reason: String? = null,
    @SerialName("capReached") val capReached: Boolean? = null,
)

/** Describes the aircraft a [WatchEvent] names at the moment of the event. */
@Serializable
data class WatchEventAircraft(
    val registration: String? = null,
    val aircraftType: String? = null,
    val operator: String? = null,
    val squawk: String? = null,
    val emergency: String? = null,
    val altitudeFeet: Double? = null,
    val onGround: Boolean? = null,
    val groundSpeedKnots: Double? = null,
    val verticalRateFeetPerMinute: Double? = null,
    val trackDegrees: Double? = null,
)

@Serializable
data class WatchEventsResponse(
    val serverTime: Long,
    val events: List<WatchEvent>,
    val cursor: Long,
    val hasMore: Boolean,
    val listRevision: Long,
)

@Serializable
data class WatchRollup(
    val seq: Long,
    val watchId: String,
    val localId: String,
    val revision: Int,
    val hour: Long,
    val source: String,
    val evaluationBasis: String,
    val aircraftCount: Int,
    val coverage: String,
    val coveredMinutes: Int? = null,
    @SerialName("final") val isFinal: Boolean,
    val lastSeenAt: Long? = null,
    val lastSeenAircraftId: String? = null,
    val lastSeenCallsign: String? = null,
    /** [aircraftCount] is a lower bound. */
    val countCapped: Boolean = false,
)

@Serializable
data class WatchRollupsResponse(
    val serverTime: Long,
    val rollups: List<WatchRollup>,
    val cursor: Long,
    val hasMore: Boolean,
)

/**
 * One page of the aircraft that passed a watch in one UTC [hour]. [coverage] is "full", "partial" or
 * "none"; [next] is absent on the last page. [listed] counts the aircraft this and the earlier pages listed, absent
 * for an hour without a cap. [capped]: more aircraft matched than the pages list, no page follows.
 */
@Serializable
data class WatchHourAircraftResponse(
    val serverTime: Long,
    val watchId: String,
    val localId: String,
    val revision: Int,
    val hour: Long,
    val evaluationBasis: String,
    val coverage: String,
    @SerialName("final") val isFinal: Boolean,
    val aircraft: List<WatchHourAircraft>,
    val next: String? = null,
    val listed: Int? = null,
    val capped: Boolean = false,
)

@Serializable
data class WatchHourAircraft(
    val aircraftId: String,
    val callsign: String? = null,
    val registration: String? = null,
    val aircraftType: String? = null,
    val airline: AircraftAirline? = null,
    val lastSeenAt: Long,
)

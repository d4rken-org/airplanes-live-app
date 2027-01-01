package eu.darken.apl.server.access

import eu.darken.apl.server.api.AccessResponse
import eu.darken.apl.server.api.RequestLimits
import eu.darken.apl.server.api.TierPolicy
import eu.darken.apl.server.api.Usage
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.time.Duration
import java.time.Instant

@Serializable
data class AccessState(
    val installationId: String,
    @Contextual val fetchedAt: Instant,
    val tier: Tier,
    val restricted: Boolean,
    val allowanceScope: String,
    val limits: TierPolicy,
    val usage: Usage,
    val installationRequests: RequestLimits,
    val entitlementRequests: RequestLimits? = null,
    /** Empty for a policy stored before the field existed, which keeps newer operations off until a refresh. */
    val aircraftOperations: List<String> = emptyList(),
    /**
     * The period each bucket's counter was last measured in, keyed by bucket name. Not persisted:
     * what is written to disk is one whole policy, whose buckets all share [Usage.resetsAt], so an
     * empty map restores exactly that.
     */
    @Transient val bucketPeriods: Map<String, Long> = emptyMap(),
    /**
     * The [eu.darken.apl.server.ServerClock.elapsed] reading taken when the fetch that produced this
     * policy started. Null for a policy restored from disk, which therefore counts as older than
     * anything started in this process.
     */
    @Transient val fetchStartedElapsed: Long? = null,
    val subscription: SubscriptionStatus? = null,
) {

    @Serializable
    data class SubscriptionStatus(
        val state: State,
        /** Epoch ms. */
        val expiresAt: Long? = null,
    ) {
        enum class State {
            ACTIVE,
            IN_GRACE,
            CANCELED,
            ON_HOLD,
            PAUSED,
            PENDING,
        }
    }

    enum class Tier {
        FREE,
        FEEDER,
        SUBSCRIBER,
        ;

        val isPro: Boolean
            get() = when (this) {
                FREE -> false
                FEEDER -> true
                SUBSCRIBER -> true
            }
    }

    /**
     * Whether the daily allowances are worth putting in front of the user outside the access screen.
     * Running out is still reported per search term and per watch either way.
     */
    val showsAllowances: Boolean
        get() = !tier.isPro

    val viewingInterval: Duration
        get() = Duration.ofSeconds(limits.viewingIntervalSeconds.toLong())

    val maxArRadiusNm: Int
        get() = limits.maxRadiusNm

    val watchTypes: Set<String>
        get() = limits.watchTypes.toSet()

    fun allowsWatchType(type: String): Boolean = type in watchTypes

    val offersWatchList: Boolean
        get() = OPERATION_WATCHLIST in aircraftOperations

    /** The server takes watches in the filter shape. */
    val offersWatchFilters: Boolean
        get() = OPERATION_WATCH_FILTERS in aircraftOperations

    val offersWatchAircraftEvents: Boolean
        get() = OPERATION_WATCH_AIRCRAFT_EVENTS in aircraftOperations

    /** The hour list of location watches, see [offersWatchHourAircraftAll] for the others. */
    val offersWatchHourAircraft: Boolean
        get() = OPERATION_WATCHLIST_AIRCRAFT in aircraftOperations

    val offersWatchHourAircraftAll: Boolean
        get() = OPERATION_WATCHLIST_AIRCRAFT_ALL in aircraftOperations

    val offersRouteLookup: Boolean
        get() = OPERATION_ROUTE in aircraftOperations

    val offersPredictedPath: Boolean
        get() = OPERATION_PREDICTED_PATH in aircraftOperations && limits.predictedPath

    val offersFeederMonitor: Boolean
        get() = OPERATION_FEEDER_MONITOR in aircraftOperations

    /** The server replays several aircraft at once, also for tiers it is not part of, see [offersHistoryTracks]. */
    val hasHistoryTracks: Boolean
        get() = OPERATION_HISTORY_TRACKS in aircraftOperations

    val offersHistoryTracks: Boolean
        get() = limits.historyReplay && hasHistoryTracks

    /** The server replays a location watch's area, also for tiers it is not part of, see [offersHistoryAreaTracks]. */
    val hasHistoryAreaTracks: Boolean
        get() = OPERATION_HISTORY_AREA_TRACKS in aircraftOperations

    val offersHistoryAreaTracks: Boolean
        get() = limits.historyReplay && hasHistoryAreaTracks

    /** The server lists an aircraft's past flights, also for tiers it is not part of, see [offersHistoryLegs]. */
    val hasHistoryLegs: Boolean
        get() = OPERATION_HISTORY_LEGS in aircraftOperations

    val offersHistoryLegs: Boolean
        get() = limits.historyReplay && hasHistoryLegs

    /** Counts an aircraft's past flights for every tier. */
    val offersHistoryLegCount: Boolean
        get() = OPERATION_HISTORY_LEG_COUNT in aircraftOperations

    val offersOverlays: Boolean
        get() = OPERATION_OVERLAYS in aircraftOperations

    val offersDataSources: Boolean
        get() = OPERATION_DATA_SOURCES in aircraftOperations

    val maxLocationWatchRadiusKm: Int?
        get() = limits.maxLocationWatchRadiusKm

    /** Wire values such as [LABEL_FIELD_FLAG], unknown ones included. */
    val mapLabelFields: Set<String>?
        get() = limits.mapLabelFields?.toSet()

    val resetsAt: Instant
        get() = Instant.ofEpochMilli(usage.resetsAt)

    companion object {
        const val OPERATION_HISTORY_TRACKS = "history_tracks"
        const val OPERATION_HISTORY_AREA_TRACKS = "history_area_tracks"
        const val OPERATION_HISTORY_LEGS = "history_legs"
        const val OPERATION_HISTORY_LEG_COUNT = "history_leg_count"
        const val OPERATION_WATCHLIST = "watchlist"
        const val OPERATION_WATCHLIST_AIRCRAFT = "watchlist_aircraft"
        const val OPERATION_WATCHLIST_AIRCRAFT_ALL = "watchlist_aircraft_all"
        const val OPERATION_WATCH_FILTERS = "watch_filters"
        const val OPERATION_WATCH_AIRCRAFT_EVENTS = "watch_aircraft_events"
        const val OPERATION_ROUTE = "route"
        const val OPERATION_PREDICTED_PATH = "predicted_path"
        const val OPERATION_FEEDER_MONITOR = "feeder_monitor"
        const val OPERATION_OVERLAYS = "overlays"
        const val OPERATION_DATA_SOURCES = "data_sources"

        const val LABEL_FIELD_FLAG = "flag"
        const val LABEL_FIELD_REGISTRATION = "registration"
        const val LABEL_FIELD_AIRLINE = "airline"

        fun from(response: AccessResponse, installationId: String, fetchedAt: Instant) = AccessState(
            installationId = installationId,
            fetchedAt = fetchedAt,
            // An unknown tier must not unlock anything, so it falls back to the most limited one
            tier = when (response.tier) {
                "feeder" -> Tier.FEEDER
                "subscriber" -> Tier.SUBSCRIBER
                else -> Tier.FREE
            },
            restricted = response.restricted,
            allowanceScope = response.allowanceScope,
            limits = response.limits,
            usage = response.usage,
            installationRequests = response.installationRequests,
            entitlementRequests = response.entitlementRequests,
            aircraftOperations = response.aircraftOperations,
            subscription = response.subscription?.let { dto ->
                // A state this app doesn't know, "unknown" included, reads as no subscription status at all
                val state = when (dto.state) {
                    "active" -> SubscriptionStatus.State.ACTIVE
                    "in_grace" -> SubscriptionStatus.State.IN_GRACE
                    "canceled" -> SubscriptionStatus.State.CANCELED
                    "on_hold" -> SubscriptionStatus.State.ON_HOLD
                    "paused" -> SubscriptionStatus.State.PAUSED
                    "pending" -> SubscriptionStatus.State.PENDING
                    else -> null
                }
                state?.let { SubscriptionStatus(state = it, expiresAt = dto.expiresAt) }
            },
        )
    }
}

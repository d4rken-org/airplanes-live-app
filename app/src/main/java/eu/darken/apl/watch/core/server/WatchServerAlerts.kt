package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.alerts.WatchAlertAircraft
import eu.darken.apl.watch.core.alerts.WatchAlertPhotoBudget
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.types.Watch
import java.time.Instant

/** Posts what the server watch list reports; a post repeated for the same cause replaces the earlier one. */
interface WatchServerAlerts {

    /**
     * [aircraftIds] can be fewer than [totalMatching]. [observedAt] is when the server saw the match, if it said.
     * [firstCallsign] belongs to the first of [aircraftIds], if the server knew it.
     * [aircraft] is the server's snapshot of the first of [aircraftIds] at match time, if it sent one.
     * A watch's alert replaces its previous one.
     */
    suspend fun postAlert(
        watch: Watch,
        aircraftIds: List<String>,
        totalMatching: Int,
        observedAt: Instant?,
        firstCallsign: String?,
        aircraft: WatchAlertAircraft?,
        photos: WatchAlertPhotoBudget,
    )

    /**
     * One aircraft event of [watch], identified by [eventSeq]: alerts of different events stay side by side, the
     * oldest go once there are too many. [aircraft] is the server's snapshot of [aircraftId], if it sent one.
     */
    suspend fun postAircraftAlert(
        watch: Watch,
        eventSeq: Long,
        event: WatchAlertSettings.AircraftEvent,
        aircraftId: String,
        callsign: String?,
        observedAt: Instant?,
        aircraft: WatchAlertAircraft?,
        photos: WatchAlertPhotoBudget,
    )

    /**
     * The aircraft alerts of [watch] that weren't shown: [count] more, [capReached] when the watch reached its
     * hourly limit. Replaces the watch's previous one; posts nothing for neither.
     */
    suspend fun postWatchSummary(watch: Watch, count: Int, capReached: Boolean)

    suspend fun postSummary(sightings: Int, watches: Int)
}

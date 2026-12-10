package eu.darken.apl.map.ui

import eu.darken.apl.map.core.MapAircraftProvider
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.ReplayWindow
import eu.darken.apl.watch.core.history.WatchServerIdentity
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

internal val MapOptions.AreaReplay.identity: WatchServerIdentity
    get() = WatchServerIdentity(localId, serverWatchId, revision, installationId)

internal val MapOptions.AreaReplay.circle: AreaCircle
    get() = AreaCircle(latitude, longitude, radiusMeters)

/** The request's zone, the device's for an id this device doesn't know. */
internal val MapOptions.AreaReplay.zoneId: ZoneId
    get() = try {
        ZoneId.of(zone)
    } catch (e: DateTimeException) {
        ZoneId.systemDefault()
    }

/**
 * [at]'s local day in [zone], cut to the UTC hours an area replay keeps up to [now]: from the hour 7 days before
 * [now]'s. Null when [at] lies outside of that.
 */
internal fun areaReplayWindow(at: Long, zone: ZoneId, now: Long): ReplayWindow? {
    val day = ReplayDay.of(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), zone)
    val kept = ReplayLoad.hourOf(now - MapAircraftProvider.HISTORY_WINDOW.toMillis())
    val window = ReplayWindow(maxOf(day.start, kept), minOf(day.end, now))
    return window.takeIf { at >= it.from && at < it.until }
}

/** An area replay that is shown, or returned to, and the circle it is fit to. */
internal class AreaSession(val replay: MapFrames.Replay, val circle: AreaCircle)

/** Like [unavailableReason], with what only an area replay meets told apart. */
internal fun ReplaySource.Problem.areaUnavailableReason(): NativeMapEvents.HistoryUnavailable.Reason? = when (this) {
    ReplaySource.Problem.WATCH_CHANGED -> NativeMapEvents.HistoryUnavailable.Reason.WATCH_CHANGED
    ReplaySource.Problem.WATCH_LIST_DELETED -> NativeMapEvents.HistoryUnavailable.Reason.WATCH_UNAVAILABLE
    ReplaySource.Problem.OUT_OF_RANGE -> NativeMapEvents.HistoryUnavailable.Reason.OUT_OF_RANGE
    else -> unavailableReason()
}

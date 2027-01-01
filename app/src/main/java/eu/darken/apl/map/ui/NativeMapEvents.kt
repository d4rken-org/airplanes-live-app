package eu.darken.apl.map.ui

import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.MapOptions
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.WatchLimitReachedException

sealed interface NativeMapEvents {
    data object RequestLocationPermission : NativeMapEvents
    data object LocationUnavailable : NativeMapEvents
    data class WatchAdded(val watchId: WatchId, val label: String) : NativeMapEvents
    data class WatchLimitReached(val error: WatchLimitReachedException) : NativeMapEvents

    /** The access policy has no location watches, see [eu.darken.apl.watch.core.LocationWatchNotAllowedException]. */
    data object LocationWatchNotAllowed : NativeMapEvents

    /** An area edit the server can take only as a watch filter, which the access policy doesn't offer. */
    data object AreaEditNotAvailable : NativeMapEvents

    /**
     * [camera] is on tar1090's zoom scale, with [keepZoom] only the position changes. With [followJumpOf] it is the
     * follow start's jump to that aircraft: the position lands in the middle of the map above the resting sheet, where
     * following keeps the aircraft. With [zoomAtLeast] the map zooms in to [camera]'s zoom but never out.
     */
    data class MoveCamera(
        val camera: MapOptions.Camera,
        val keepZoom: Boolean = false,
        val followJumpOf: NativeMapViewModel.Selected.Aircraft? = null,
        val zoomAtLeast: Boolean = false,
    ) : NativeMapEvents

    /**
     * With [aroundHistory] the bounds stay clear of that history's date bar and timeline, [east] may pass 180. A fit
     * waiting for the layout is dropped once [generation] is out of date, see [NativeMapViewModel.isFitCurrent].
     */
    data class FitBounds(
        val south: Double,
        val west: Double,
        val north: Double,
        val east: Double,
        val aroundHistory: MapFrames.Replay? = null,
        val generation: Long = 0,
    ) : NativeMapEvents

    /** A request named [requested] aircraft, the pin limit left room for only [pinned] of them. */
    data class PinnedTruncated(val requested: Int, val pinned: Int) : NativeMapEvents

    data class ShareAircraft(val text: String) : NativeMapEvents

    data class HistoryUnavailable(val reason: Reason) : NativeMapEvents {
        enum class Reason {
            NO_ACCESS,
            LIMIT_REACHED,
            UPDATE_REQUIRED,
            FAILED,

            /** A location watch's area: the watch is no longer the one replayed. */
            WATCH_CHANGED,

            /** A location watch's area: the server no longer has the watch. */
            WATCH_UNAVAILABLE,

            /** A location watch's area: the hour is older than the history keeps. */
            OUT_OF_RANGE,

            /** A flight row's flight: its positions no longer match the row, or the history no longer keeps it. */
            FLIGHT_CHANGED,
        }
    }

    /** The selected aircraft was not seen in the days the history keeps. */
    data object HistoryEmpty : NativeMapEvents

    /** Lowers [selection]'s sheet to its peek, also from expanded. Moot once another selection is shown. */
    data class PeekSheet(val selection: NativeMapViewModel.Selected) : NativeMapEvents

    /** Expands [selection]'s sheet with its list at [listPosition]. Moot once another selection is shown. */
    data class ExpandSheet(
        val selection: NativeMapViewModel.Selected,
        val listPosition: SheetListPosition,
    ) : NativeMapEvents
}

/** A sheet list's first visible item and how far it is scrolled past, as the list state reports them. */
data class SheetListPosition(val index: Int, val offset: Int)

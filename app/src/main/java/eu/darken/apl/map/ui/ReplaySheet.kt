package eu.darken.apl.map.ui

import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import eu.darken.apl.map.core.MapAircraftDetails
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * The aircraft sheet's content: [HistoryStatsSheetContent] while [history] shows Stats, [aircraftDetails] otherwise.
 * [onExpand], [onCollapse], [statsPeek], [statsDrag] and [statsModifier] are the Stats content's.
 */
@Composable
internal fun ReplaySheetContent(
    history: State<NativeMapViewModel.HistoryView?>,
    details: MapAircraftDetails,
    progress: () -> Float,
    onSeek: (Long) -> Unit,
    onCollapsedHeight: (Int) -> Unit,
    onExpand: (() -> Unit)? = null,
    onCollapse: (() -> Unit)? = null,
    statsPeek: Int? = null,
    statsDrag: StatsDragState = rememberStatsDragState(),
    statsModifier: Modifier = Modifier,
    aircraftDetails: @Composable () -> Unit,
) {
    // Playback moves the cursor every frame, only the Stats content reads the view itself
    val stats by remember(history) { derivedStateOf { history.value?.stats == true } }
    if (stats) {
        ReplayStats(
            history, details, progress, onSeek, onCollapsedHeight, onExpand, onCollapse, statsPeek, statsDrag, statsModifier,
        )
    } else {
        aircraftDetails()
    }
}

@Composable
private fun ReplayStats(
    history: State<NativeMapViewModel.HistoryView?>,
    details: MapAircraftDetails,
    progress: () -> Float,
    onSeek: (Long) -> Unit,
    onCollapsedHeight: (Int) -> Unit,
    onExpand: (() -> Unit)?,
    onCollapse: (() -> Unit)?,
    peek: Int?,
    drag: StatsDragState,
    modifier: Modifier,
) {
    val view = history.value ?: return
    HistoryStatsSheetContent(
        view = view,
        // Right after the highlight moves on, the details can still be the previous aircraft's
        details = details.takeIf { it.hex.equals(view.hex, ignoreCase = true) },
        progress = progress,
        onSeek = onSeek,
        onCollapsedHeight = onCollapsedHeight,
        onExpand = onExpand,
        onCollapse = onCollapse,
        peekPx = peek,
        drag = drag,
        modifier = modifier,
    )
}

/** The live map's sheet drags while something is selected, a replay's only while it shows Stats about its highlight. */
internal fun sheetSwipeEnabled(selected: Boolean, inHistory: Boolean, highlighted: Boolean, stats: Boolean): Boolean =
    if (inHistory) highlighted && stats else selected

/** A replay's sheet stays while its highlight does, unless another sheet covers the map. */
internal fun replaySheetRefusesHidden(inHistory: Boolean, highlighted: Boolean, coveredBySheet: Boolean): Boolean =
    inHistory && highlighted && !coveredBySheet

/**
 * The sheet's state, Hidden refused while [refusesHidden], see [replaySheetRefusesHidden]. A refused Hidden leaves the
 * sheet where it was, so an expanded one settles at its peek instead: a long swipe down past the peek would otherwise
 * spring back up. Material3 1.4 asks [refusesHidden] for the screen's own hide() too.
 */
@Composable
internal fun rememberReplaySheetState(
    refusesHidden: () -> Boolean,
    initialValue: SheetValue = SheetValue.Hidden,
): SheetState {
    val scope = rememberCoroutineScope()
    val currentRefusesHidden by rememberUpdatedState(refusesHidden)
    val holder = remember { SheetStateHolder() }
    // The sheet state keeps the lambda it was created with
    val confirmValueChange = remember {
        { value: SheetValue ->
            val refused = value == SheetValue.Hidden && currentRefusesHidden()
            val state = holder.state
            // A drag past the bottom ends on the Hidden anchor, where every settle and cancelled animation asks again:
            // a second launch would cancel the first before it moves
            if (refused && state != null && state.currentValue == SheetValue.Expanded && holder.settle?.isActive != true) {
                holder.settle = scope.launch {
                    // After refusing, settling animates back to Expanded and cancels a partialExpand() started before it
                    withFrameNanos { }
                    state.partialExpand()
                }
            }
            !refused
        }
    }
    val state = rememberStandardBottomSheetState(
        initialValue = initialValue,
        confirmValueChange = confirmValueChange,
        skipHiddenState = false,
    )
    holder.state = state
    return state
}

private class SheetStateHolder {
    var state: SheetState? = null
    var settle: Job? = null
}

/** Back collapses an expanded Stats sheet before it leaves the replay. */
internal fun statsBackCollapses(inHistory: Boolean, stats: Boolean, expanded: Boolean, coveredBySheet: Boolean): Boolean =
    inHistory && stats && expanded && !coveredBySheet

/**
 * The Stats sheet's height at most, in px: expanded, the timeline riding on it stays [gap] above it and [gap] below the
 * date bar. Never below [peek]; [peek] until the date bar and the timeline are measured.
 */
internal fun statsSheetMaxHeight(layoutHeight: Int, dateBarBottom: Int, timelineHeight: Int, gap: Int, peek: Int): Int {
    if (dateBarBottom <= 0 || timelineHeight <= 0) return peek
    return max(peek, layoutHeight - dateBarBottom - gap - timelineHeight - gap)
}

/**
 * The peek while Stats is shown, in px: [naturalPeek], but at least [minTravel] below [cap], the expanded Stats sheet's
 * height, so the sheet can always rise; never below [minPeek]. The figures below the peek scroll.
 *
 * naturalPeek 182, cap 182, minTravel 48: 134.
 */
internal fun statsPeekPx(naturalPeek: Int, cap: Int, minTravel: Int, minPeek: Int = 1): Int =
    max(minPeek, min(naturalPeek, cap - minTravel))

/**
 * The sheet's peek, in px: [statsPeekPx] while the Stats sheet shows a flight and the history's layout is measured,
 * else [naturalPeek]. An empty Stats sheet can't rise, its message stays whole at rest. A flight's peek stays within
 * [room], what the date bar, the timeline riding on the sheet and their gaps leave of the layout's height, but never
 * below [minPeek]; 0 or less leaves it unbound until measured.
 *
 * naturalPeek 182, cap 230, minTravel 48, room 230: 182.
 * naturalPeek 216, cap 216, minTravel 48, room 150: 150.
 */
internal fun replaySheetPeekPx(
    naturalPeek: Int,
    cap: Int,
    statsShown: Boolean,
    statsHasFlight: Boolean,
    layoutReady: Boolean,
    minTravel: Int,
    minPeek: Int,
    room: Int,
): Int = if (statsShown && statsHasFlight && layoutReady) {
    val peek = statsPeekPx(naturalPeek, cap, minTravel = minTravel, minPeek = minPeek)
    if (room > 0) max(minPeek, min(peek, room)) else peek
} else {
    naturalPeek
}

/**
 * 0 with the sheet's top at [peek], 1 at [expandedTop], where the expanded sheet's top is: 0 for a sheet that fills
 * [layoutHeight]. Without an [offset] or room between the two, 1 only while [expanded].
 *
 * layoutHeight 1000, peek 200, expandedTop 400: offset 800 is 0, 600 is 0.5, 400 is 1.
 */
internal fun sheetProgressOf(offset: Float?, layoutHeight: Int, peek: Int, expandedTop: Int, expanded: Boolean): Float {
    val range = layoutHeight - peek - expandedTop
    return when {
        offset == null || range <= 0 -> if (expanded) 1f else 0f
        else -> (1f - (offset - expandedTop) / range).coerceIn(0f, 1f)
    }
}

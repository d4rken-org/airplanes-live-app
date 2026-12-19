package eu.darken.apl.map.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.History
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.common.settings.UpgradeChip

/** History of the [count] pinned aircraft while nothing is selected, where the sheet's history chip would be. */
@Composable
internal fun PinnedHistoryButton(
    action: NativeMapViewModel.HistoryAction,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = action != NativeMapViewModel.HistoryAction.LOADING,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (action == NativeMapViewModel.HistoryAction.LOADING) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.TwoTone.History, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Text(
                text = pluralStringResource(R.plurals.map_history_pinned_action, count, count),
                style = MaterialTheme.typography.labelLarge,
                // Long labels wrap rather than push the Pro chip out of the button
                modifier = Modifier.weight(1f, fill = false),
            )
            if (action == NativeMapViewModel.HistoryAction.LOCKED) UpgradeChip()
        }
    }
}

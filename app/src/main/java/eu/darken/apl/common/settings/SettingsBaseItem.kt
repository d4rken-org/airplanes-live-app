package eu.darken.apl.common.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import kotlin.math.roundToInt

/**
 * With [checked] set, the whole row is one switch that calls [onClick] when tapped.
 * With [requiresUpgrade] the row is a plain button that calls [onUpgrade], never a switch; a row without [checked]
 * falls back to [onClick].
 * [value] is the current choice, shown below the summary; [showValueArrow] marks it as one a tap picks.
 * [disabledReason] says why the row can't be used and stays readable while the rest is dimmed.
 */
@Composable
fun SettingsBaseItem(
    title: String,
    summary: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    painter: Painter? = null,
    value: String? = null,
    showValueArrow: Boolean = true,
    checked: Boolean? = null,
    enabled: Boolean = true,
    disabledReason: String? = null,
    requiresUpgrade: Boolean = false,
    onUpgrade: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    val iconModifier = Modifier
        .padding(end = 16.dp)
        .size(24.dp)
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
    val rowAction = when {
        !requiresUpgrade -> onClick
        // A locked switch never switches, also without an upgrade to open
        checked != null -> onUpgrade
        else -> onUpgrade ?: onClick
    }
    // A locked switch is no toggle, so its effective state is said here
    val lockedState = if (requiresUpgrade && checked != null) {
        stringResource(if (checked) R.string.settings_switch_state_on else R.string.settings_switch_state_off)
    } else {
        null
    }
    val interaction = when {
        rowAction == null -> Modifier
        requiresUpgrade -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = rowAction)
        checked != null -> Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { rowAction() },
        )

        else -> Modifier.clickable(enabled = enabled, onClick = rowAction)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(interaction)
            .then(
                if (lockedState == null) {
                    Modifier
                } else {
                    // Without an action nothing else merges the row, so it is read as one
                    Modifier.semantics(mergeDescendants = rowAction == null) { stateDescription = lockedState }
                },
            )
            .padding(16.dp),
    ) {
        // Written by the title's layout and read when the rows align their children in the same pass, so not state.
        // Icon, chip and trailing center on the title's first line, also when the title wraps.
        val firstLineCenter = remember { IntArray(1) }
        val chipCenter = remember { IntArray(1) }
        if (!requiresUpgrade) chipCenter[0] = 0
        Row {
            if (painter != null) {
                Image(
                    painter = painter,
                    contentDescription = null,
                    modifier = iconModifier.alignBy { it.measuredHeight / 2 },
                    colorFilter = ColorFilter.tint(iconTint),
                )
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = iconModifier.alignBy { it.measuredHeight / 2 },
                    tint = iconTint,
                )
            }
            Row(Modifier.weight(1f).alignBy { maxOf(firstLineCenter[0], chipCenter[0]) }) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .alignBy { firstLineCenter[0] },
                    onTextLayout = { firstLineCenter[0] = ((it.getLineTop(0) + it.getLineBottom(0)) / 2).roundToInt() },
                )
                if (requiresUpgrade) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.alignBy { (it.measuredHeight / 2).also { half -> chipCenter[0] = half } }) {
                        UpgradeChip()
                    }
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(16.dp))
                Box(Modifier.alignBy { it.measuredHeight / 2 }) { trailing() }
            }
        }
        if (summary != null) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (disabledReason != null) {
            Text(
                text = disabledReason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = if (summary != null) 4.dp else 6.dp),
            )
        }
        if (value != null) {
            val valueColor = if (enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = valueColor,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (showValueArrow && enabled && !requiresUpgrade) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        tint = valueColor,
                        modifier = Modifier
                            .size(20.dp)
                            .testTag(SETTINGS_VALUE_ARROW_TAG),
                    )
                }
            }
        }
    }
}

internal const val SETTINGS_VALUE_ARROW_TAG = "settings_value_arrow"

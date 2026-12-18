package eu.darken.apl.common.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector

/** A locked row ([requiresUpgrade]) is not a switch: tapping it calls [onUpgrade], and its switch is drawn off. */
@Composable
fun SettingsSwitchItem(
    title: String,
    summary: String? = null,
    checked: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    requiresUpgrade: Boolean = false,
    onUpgrade: (() -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsBaseItem(
        title = title,
        summary = summary,
        modifier = modifier,
        icon = icon,
        checked = checked,
        enabled = enabled,
        requiresUpgrade = requiresUpgrade,
        onUpgrade = onUpgrade,
        onClick = { onCheckedChange(!checked) },
        trailing = {
            CompactSwitch(
                checked = checked && !requiresUpgrade,
                onCheckedChange = null,
                enabled = enabled && !requiresUpgrade,
            )
        },
    )
}

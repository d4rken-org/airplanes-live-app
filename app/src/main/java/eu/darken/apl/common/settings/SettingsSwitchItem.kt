package eu.darken.apl.common.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * A locked row ([requiresUpgrade]) is a button that calls [onUpgrade]. Its disabled switch shows [checked], which for
 * a locked feature is what the app does without Pro, not the stored choice.
 */
@Composable
fun SettingsSwitchItem(
    title: String,
    summary: String? = null,
    checked: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    disabledReason: String? = null,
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
        disabledReason = disabledReason,
        requiresUpgrade = requiresUpgrade,
        onUpgrade = onUpgrade,
        onClick = { onCheckedChange(!checked) },
        trailing = {
            CompactSwitch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled && !requiresUpgrade,
            )
        },
    )
}

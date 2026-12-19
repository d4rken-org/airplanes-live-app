package eu.darken.apl.common.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector

@Composable
fun SettingsPreferenceItem(
    title: String,
    summary: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    painter: Painter? = null,
    value: String? = null,
    showValueArrow: Boolean = true,
    enabled: Boolean = true,
    disabledReason: String? = null,
    requiresUpgrade: Boolean = false,
    onUpgrade: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    SettingsBaseItem(
        title = title,
        summary = summary,
        modifier = modifier,
        icon = icon,
        painter = painter,
        value = value,
        showValueArrow = showValueArrow,
        enabled = enabled,
        disabledReason = disabledReason,
        requiresUpgrade = requiresUpgrade,
        onUpgrade = onUpgrade,
        onClick = onClick,
    )
}

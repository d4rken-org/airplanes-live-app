package eu.darken.apl.map.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.twotone.OpenInNew
import androidx.compose.material.icons.twotone.Air
import androidx.compose.material.icons.twotone.Badge
import androidx.compose.material.icons.twotone.Block
import androidx.compose.material.icons.twotone.Business
import androidx.compose.material.icons.twotone.Flag
import androidx.compose.material.icons.twotone.Flight
import androidx.compose.material.icons.twotone.Height
import androidx.compose.material.icons.twotone.Hexagon
import androidx.compose.material.icons.twotone.Info
import androidx.compose.material.icons.twotone.Layers
import androidx.compose.material.icons.twotone.LibraryAddCheck
import androidx.compose.material.icons.twotone.RestartAlt
import androidx.compose.material.icons.twotone.Route
import androidx.compose.material.icons.twotone.Security
import androidx.compose.material.icons.twotone.Shield
import androidx.compose.material.icons.twotone.Speed
import androidx.compose.material.icons.twotone.Tag
import androidx.compose.material.icons.twotone.Thunderstorm
import androidx.compose.material.icons.twotone.Visibility
import androidx.compose.material.icons.twotone.Warning
import androidx.compose.material.icons.twotone.Timeline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.common.settings.SettingsBaseItem
import eu.darken.apl.common.settings.SettingsSwitchItem
import eu.darken.apl.map.core.MapLabelField
import eu.darken.apl.map.ui.NativeMapViewModel.OverlayOption
import eu.darken.apl.server.api.OverlayDto

/** What the map shows and how taps act, as a short list of switches. */
@Composable
internal fun MapOptionsSheet(
    toggles: NativeMapViewModel.Toggles,
    overlays: List<OverlayOption>,
    legendWind: NativeMapViewModel.WindInfo?,
    legendSigmets: NativeMapViewModel.SigmetInfo?,
    onToggleLabelField: (MapLabelField) -> Unit,
    onToggleAllTracks: () -> Unit,
    onTogglePredictedPath: () -> Unit,
    onToggleMilitaryHighlight: () -> Unit,
    onToggleWatchHighlight: () -> Unit,
    onToggleOverlay: (String) -> Unit,
    onUpgrade: () -> Unit,
    onToggleMultiSelect: () -> Unit,
    onOpenWebsite: () -> Unit,
    onResetMap: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showLegend by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            SettingsBaseItem(
                title = stringResource(R.string.map_legend_title),
                summary = stringResource(R.string.map_legend_summary),
                icon = Icons.TwoTone.Info,
                onClick = { showLegend = true },
                trailing = {
                    Icon(
                        imageVector = Icons.AutoMirrored.TwoTone.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )

            Section(R.string.map_options_section_display)
            Option(Icons.TwoTone.Timeline, R.string.map_control_all_tracks, R.string.map_control_all_tracks_summary, toggles.allTracks, onToggle = onToggleAllTracks)
            if (toggles.predictedPathLocked) {
                LockedPredictedPathRow(toggles.predictedPath, onTogglePredictedPath, onUpgrade)
            } else {
                Option(
                    Icons.TwoTone.Route,
                    R.string.map_control_predicted_path,
                    R.string.map_control_predicted_path_summary,
                    toggles.predictedPath,
                    modifier = Modifier.testTag(PREDICTED_PATH_TAG),
                    onToggle = onTogglePredictedPath,
                )
            }
            Option(
                Icons.TwoTone.Shield,
                R.string.map_control_military_highlight,
                R.string.map_control_military_highlight_summary,
                toggles.militaryHighlight,
                onToggle = onToggleMilitaryHighlight,
            )
            Option(
                Icons.TwoTone.Visibility,
                R.string.map_control_watch_highlight,
                R.string.map_control_watch_highlight_summary,
                toggles.watchHighlight,
                onToggle = onToggleWatchHighlight,
            )

            Section(R.string.map_options_section_labels)
            MapLabelField.entries.forEach { field ->
                val access = toggles.labelFieldAccess
                // Without the server's list the Pro fields aren't offered at all
                if (field.isPro && access == null) return@forEach
                if (field.isPro && field !in access.orEmpty()) {
                    LockedLabelFieldRow(field, toggles.labelFields.isEnabled(field), { onToggleLabelField(field) }, onUpgrade)
                } else {
                    Option(
                        field.icon,
                        field.titleRes,
                        field.summaryRes,
                        toggles.labelFields.isEnabled(field),
                        modifier = Modifier.testTag(labelFieldTag(field)),
                        onToggle = { onToggleLabelField(field) },
                    )
                }
            }

            if (overlays.isNotEmpty()) {
                Section(R.string.map_options_section_overlays, subtitleRes = R.string.map_options_section_overlays_subtitle)
                overlays.forEach { OverlayRow(it, onToggleOverlay, onUpgrade) }
            }

            Section(R.string.map_options_section_selection)
            Option(
                Icons.TwoTone.LibraryAddCheck,
                R.string.map_control_multiselect,
                R.string.map_control_multiselect_summary,
                toggles.multiSelect,
                onToggle = onToggleMultiSelect,
            )

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                FooterAction(Icons.AutoMirrored.TwoTone.OpenInNew, R.string.map_open_website_action, onOpenWebsite)
                FooterAction(Icons.TwoTone.RestartAlt, R.string.map_reset_action, onResetMap)
            }
        }

        if (showLegend) {
            MapLegendDialog(
                militaryHighlight = toggles.militaryHighlight,
                watchHighlight = toggles.watchHighlight,
                wind = legendWind,
                predictedPath = toggles.predictedPath && !toggles.predictedPathLocked,
                sigmets = legendSigmets,
                onDismiss = { showLegend = false },
            )
        }
    }
}

internal fun labelFieldTag(field: MapLabelField) = "map_label_field_${field.name}"

internal fun overlayTag(id: String) = "map_overlay_$id"

internal const val PREDICTED_PATH_TAG = "map_predicted_path"

private val MapLabelField.icon: ImageVector
    get() = when (this) {
        MapLabelField.CALLSIGN -> Icons.TwoTone.Tag
        MapLabelField.TYPE -> Icons.TwoTone.Flight
        MapLabelField.ALTITUDE -> Icons.TwoTone.Height
        MapLabelField.SPEED -> Icons.TwoTone.Speed
        MapLabelField.FLAG -> Icons.TwoTone.Flag
        MapLabelField.REGISTRATION -> Icons.TwoTone.Badge
        MapLabelField.AIRLINE -> Icons.TwoTone.Business
    }

@get:StringRes
private val MapLabelField.titleRes: Int
    get() = when (this) {
        MapLabelField.CALLSIGN -> R.string.map_control_label_callsign
        MapLabelField.TYPE -> R.string.map_control_label_type
        MapLabelField.ALTITUDE -> R.string.map_control_label_altitude
        MapLabelField.SPEED -> R.string.map_control_label_speed
        MapLabelField.FLAG -> R.string.map_control_label_flag
        MapLabelField.REGISTRATION -> R.string.map_control_label_registration
        MapLabelField.AIRLINE -> R.string.map_control_label_airline
    }

@get:StringRes
private val MapLabelField.summaryRes: Int
    get() = when (this) {
        MapLabelField.CALLSIGN -> R.string.map_control_label_callsign_summary
        MapLabelField.TYPE -> R.string.map_control_label_type_summary
        MapLabelField.ALTITUDE -> R.string.map_control_label_altitude_summary
        MapLabelField.SPEED -> R.string.map_control_label_speed_summary
        MapLabelField.FLAG -> R.string.map_control_label_flag_summary
        MapLabelField.REGISTRATION -> R.string.map_control_label_registration_summary
        MapLabelField.AIRLINE -> R.string.map_control_label_airline_summary
    }

private val OverlayOption.icon: ImageVector
    get() = when (id) {
        OverlayDto.ID_RADAR -> Icons.TwoTone.Thunderstorm
        OverlayDto.ID_AIRSPACE -> Icons.TwoTone.Hexagon
        OverlayDto.ID_RESTRICTIONS -> Icons.TwoTone.Block
        OverlayDto.ID_MILITARY -> Icons.TwoTone.Security
        OverlayDto.ID_WIND -> Icons.TwoTone.Air
        OverlayDto.ID_SIGMETS -> Icons.TwoTone.Warning
        else -> Icons.TwoTone.Layers
    }

@get:StringRes
private val OverlayOption.titleRes: Int?
    get() = when (id) {
        OverlayDto.ID_RADAR -> R.string.map_overlay_radar_title
        OverlayDto.ID_AIRSPACE -> R.string.map_overlay_airspace_title
        OverlayDto.ID_RESTRICTIONS -> R.string.map_overlay_restrictions_title
        OverlayDto.ID_MILITARY -> R.string.map_overlay_military_title
        OverlayDto.ID_WIND -> R.string.map_overlay_wind_title
        OverlayDto.ID_SIGMETS -> R.string.map_overlay_sigmets_title
        else -> null
    }

@get:StringRes
private val OverlayOption.summaryRes: Int?
    get() = when (id) {
        OverlayDto.ID_RADAR -> R.string.map_overlay_radar_summary
        OverlayDto.ID_AIRSPACE -> R.string.map_overlay_airspace_summary
        OverlayDto.ID_RESTRICTIONS -> R.string.map_overlay_restrictions_summary
        OverlayDto.ID_MILITARY -> R.string.map_overlay_military_summary
        OverlayDto.ID_WIND -> R.string.map_overlay_wind_summary
        OverlayDto.ID_SIGMETS -> R.string.map_overlay_sigmets_summary
        else -> null
    }

/** A locked overlay shows its stored state: while on a tap turns it off, while off a tap opens the upgrade. */
@Composable
private fun OverlayRow(overlay: OverlayOption, onToggle: (String) -> Unit, onUpgrade: () -> Unit) {
    val description = overlay.summaryRes?.let { stringResource(it) }
    val dataNote = if (!overlay.available) stringResource(R.string.map_overlay_no_data) else null
    SettingsSwitchItem(
        title = overlay.titleRes?.let { stringResource(it) } ?: overlay.title,
        summary = description,
        checked = overlay.checked,
        modifier = Modifier.testTag(overlayTag(overlay.id)),
        icon = overlay.icon,
        enabled = overlay.locked || overlay.available,
        disabledReason = dataNote,
        requiresUpgrade = overlay.locked,
        onUpgrade = onUpgrade,
        onCheckedChange = { onToggle(overlay.id) },
    )
}

/** Like a locked overlay. */
@Composable
private fun LockedLabelFieldRow(field: MapLabelField, checked: Boolean, onToggle: () -> Unit, onUpgrade: () -> Unit) {
    SettingsSwitchItem(
        title = stringResource(field.titleRes),
        summary = stringResource(field.summaryRes),
        checked = checked,
        modifier = Modifier.testTag(labelFieldTag(field)),
        icon = field.icon,
        requiresUpgrade = true,
        onUpgrade = onUpgrade,
        onCheckedChange = { onToggle() },
    )
}

/** Like a locked overlay. */
@Composable
private fun LockedPredictedPathRow(checked: Boolean, onToggle: () -> Unit, onUpgrade: () -> Unit) {
    SettingsSwitchItem(
        title = stringResource(R.string.map_control_predicted_path),
        summary = stringResource(R.string.map_control_predicted_path_summary),
        checked = checked,
        modifier = Modifier.testTag(PREDICTED_PATH_TAG),
        icon = Icons.TwoTone.Route,
        requiresUpgrade = true,
        onUpgrade = onUpgrade,
        onCheckedChange = { onToggle() },
    )
}

@Composable
private fun Section(@StringRes titleRes: Int, @StringRes subtitleRes: Int? = null) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = if (subtitleRes != null) 2.dp else 8.dp),
    )
    if (subtitleRes != null) {
        Text(
            text = stringResource(subtitleRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun Option(
    icon: ImageVector,
    @StringRes titleRes: Int,
    @StringRes summaryRes: Int,
    checked: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    SettingsSwitchItem(
        title = stringResource(titleRes),
        summary = stringResource(summaryRes),
        checked = checked,
        modifier = modifier,
        icon = icon,
        enabled = enabled,
        onCheckedChange = { onToggle() },
    )
}

@Composable
private fun FooterAction(icon: ImageVector, @StringRes labelRes: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(end = ButtonDefaults.IconSpacing))
        Text(stringResource(labelRes))
    }
}

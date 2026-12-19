package eu.darken.apl.map.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material.icons.twotone.Flight
import androidx.compose.material.icons.twotone.FormatSize
import androidx.compose.material.icons.twotone.Layers
import androidx.compose.material.icons.twotone.Opacity
import androidx.compose.material.icons.twotone.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import eu.darken.apl.R
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.settings.SettingsCategoryHeader
import eu.darken.apl.common.settings.SettingsPreferenceItem
import eu.darken.apl.common.settings.SettingsSwitchItem
import eu.darken.apl.common.settings.UpgradeChip
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizePreview
import eu.darken.apl.map.ui.MapSizeSteps
import eu.darken.apl.map.ui.RadarOpacitySteps
import kotlin.math.roundToInt

@Composable
fun MapSettingsScreenHost(
    vm: MapSettingsViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    val state by vm.state.collectAsState(initial = null)
    val shapes by vm.shapes.collectAsState()
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    state?.let { current ->
        MapSettingsScreen(
            state = current,
            onBack = { vm.navUp() },
            onSetNativeMapStyle = { style -> vm.setNativeMapStyle(style) },
            onToggleRestoreLastView = { vm.toggleRestoreLastView() },
            onUpgrade = { vm.goUpgrade() },
            onSetTextScale = { factor -> vm.setTextScale(factor) },
            onSetIconScale = { factor -> vm.setIconScale(factor) },
            onSetRadarOpacity = { factor -> vm.setRadarOpacity(factor) },
            preview = { text, icon, radar ->
                MapSizePreview(
                    textScale = text,
                    iconScale = icon,
                    radarOpacity = radar,
                    styleUrl = current.nativeMapStyle.styleUrl(darkTheme),
                    shapes = shapes,
                    modifier = Modifier.fillMaxSize(),
                )
            },
        )
    }
}

@Composable
fun MapSettingsScreen(
    state: MapSettingsViewModel.State,
    onBack: () -> Unit,
    onSetNativeMapStyle: (NativeMapStyle) -> Unit,
    onToggleRestoreLastView: () -> Unit,
    onUpgrade: () -> Unit,
    onSetTextScale: (Float) -> Unit,
    onSetIconScale: (Float) -> Unit,
    onSetRadarOpacity: (Float) -> Unit,
    /** Shows the map at the factors the sliders are at, also while they are dragged. */
    preview: @Composable (text: Float, icon: Float, radar: Float) -> Unit = { _, _, _ -> },
) {
    var showStyleDialog by remember { mutableStateOf(false) }
    // Ahead of the stored value while a slider moves, which is saved once the change ends
    var textStep by remember(state.textScaleStep) { mutableIntStateOf(state.textScaleStep) }
    var iconStep by remember(state.iconScaleStep) { mutableIntStateOf(state.iconScaleStep) }
    var radarStep by remember(state.radarOpacityStep) { mutableIntStateOf(state.radarOpacityStep) }
    val locale = LocalConfiguration.current.locales[0]
    Scaffold(
        contentWindowInsets = aplContentWindowInsets(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.map_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.TwoTone.ArrowBack, contentDescription = stringResource(R.string.common_back_action))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
        ) {
            item {
                SettingsSwitchItem(
                    title = stringResource(R.string.map_settings_restore_last_view_title),
                    summary = stringResource(R.string.map_settings_restore_last_view_summary),
                    checked = state.isRestoreLastViewEnabled,
                    icon = Icons.TwoTone.Restore,
                    onCheckedChange = { onToggleRestoreLastView() },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.map_settings_layer_title),
                    value = stringResource(state.nativeMapStyle.labelRes),
                    icon = Icons.TwoTone.Layers,
                    onClick = { showStyleDialog = true },
                )
            }
            item {
                SettingsCategoryHeader(title = stringResource(R.string.map_settings_appearance_category))
            }
            item {
                MapSizeSliderRow(
                    title = stringResource(R.string.map_settings_text_size_title),
                    summary = stringResource(R.string.map_settings_text_size_summary),
                    icon = Icons.TwoTone.FormatSize,
                    label = MapSizeSteps.label(MapSizeSteps.factors[textStep], locale),
                    step = textStep,
                    lastIndex = MapSizeSteps.lastIndex,
                    onStep = { textStep = it },
                    onStepFinished = { onSetTextScale(MapSizeSteps.factors[textStep]) },
                )
            }
            item {
                MapSizeSliderRow(
                    title = stringResource(R.string.map_settings_icon_size_title),
                    summary = stringResource(R.string.map_settings_icon_size_summary),
                    icon = Icons.TwoTone.Flight,
                    label = MapSizeSteps.label(MapSizeSteps.factors[iconStep], locale),
                    step = iconStep,
                    lastIndex = MapSizeSteps.lastIndex,
                    onStep = { iconStep = it },
                    onStepFinished = { onSetIconScale(MapSizeSteps.factors[iconStep]) },
                )
            }
            item {
                MapSizeSliderRow(
                    title = stringResource(R.string.map_settings_radar_opacity_title),
                    summary = stringResource(R.string.map_settings_radar_opacity_summary),
                    icon = Icons.TwoTone.Opacity,
                    label = RadarOpacitySteps.label(RadarOpacitySteps.factors[radarStep], locale),
                    step = radarStep,
                    lastIndex = RadarOpacitySteps.lastIndex,
                    onStep = { radarStep = it },
                    onStepFinished = { onSetRadarOpacity(RadarOpacitySteps.factors[radarStep]) },
                )
            }
            item {
                Box(
                    modifier = Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
                        .fillMaxWidth()
                        .height(PREVIEW_HEIGHT)
                        .clip(RoundedCornerShape(12.dp)),
                ) {
                    preview(
                        MapSizeSteps.factors[textStep],
                        MapSizeSteps.factors[iconStep],
                        RadarOpacitySteps.factors[radarStep],
                    )
                }
            }
        }
    }

    if (showStyleDialog) {
        MapStyleDialog(
            selected = state.nativeMapStyle,
            isUpgraded = state.isUpgraded,
            onSelect = { style ->
                onSetNativeMapStyle(style)
                showStyleDialog = false
            },
            onUpgrade = {
                showStyleDialog = false
                onUpgrade()
            },
            onDismiss = { showStyleDialog = false },
        )
    }
}

/**
 * [onStepFinished] runs after the last [onStep] of a drag, tap, key press or accessibility action
 * (Material3 1.4.0 `Slider` calls `onValueChangeFinished` for all four).
 */
@Composable
private fun MapSizeSliderRow(
    title: String,
    summary: String,
    icon: ImageVector,
    label: String,
    step: Int,
    lastIndex: Int,
    onStep: (Int) -> Unit,
    onStepFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 16.dp)
                    .size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        Slider(
            value = step.toFloat(),
            onValueChange = { onStep(it.roundToInt().coerceIn(0, lastIndex)) },
            onValueChangeFinished = onStepFinished,
            valueRange = 0f..lastIndex.toFloat(),
            steps = lastIndex - 1,
            modifier = Modifier
                .semantics {
                    contentDescription = title
                    // The slider's own value is the step's index
                    stateDescription = label
                },
        )
    }
}

private val PREVIEW_HEIGHT = 220.dp

@Composable
private fun MapStyleDialog(
    selected: NativeMapStyle,
    isUpgraded: Boolean,
    onSelect: (NativeMapStyle) -> Unit,
    onUpgrade: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_settings_layer_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                NativeMapStyle.entries.forEach { style ->
                    val requiresUpgrade = style.requiresPro && !isUpgraded
                    // Picking the shown style again only closes, so a stored style it stands in for isn't overwritten
                    val onClick: () -> Unit = when {
                        requiresUpgrade -> onUpgrade
                        style == selected -> onDismiss
                        else -> ({ onSelect(style) })
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = style == selected, role = Role.RadioButton, onClick = onClick)
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // A disabled RadioButton with its own onClick swallows taps on its area, see MapSettingsScreenTest
                        RadioButton(
                            selected = style == selected,
                            onClick = null,
                            enabled = !requiresUpgrade,
                        )
                        Row(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(style.labelRes),
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (requiresUpgrade) {
                                Spacer(Modifier.width(8.dp))
                                UpgradeChip()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel_action))
            }
        },
    )
}

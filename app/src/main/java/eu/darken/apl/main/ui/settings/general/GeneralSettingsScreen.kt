package eu.darken.apl.main.ui.settings.general

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.BugReport
import androidx.compose.material.icons.twotone.CheckCircle
import androidx.compose.material.icons.twotone.Error
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material.icons.twotone.ColorLens
import androidx.compose.material.icons.twotone.DarkMode
import androidx.compose.material.icons.twotone.Palette
import androidx.compose.material.icons.twotone.Speed
import androidx.compose.material.icons.twotone.Straighten
import androidx.compose.material.icons.twotone.Sync
import androidx.compose.material.icons.twotone.SystemUpdate
import androidx.compose.material.icons.twotone.VpnKey
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import eu.darken.apl.R
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.settings.SettingsBaseItem
import eu.darken.apl.common.settings.SettingsCategoryHeader
import eu.darken.apl.common.settings.SettingsSwitchItem
import eu.darken.apl.common.settings.ThemeColorDialog
import eu.darken.apl.common.settings.UpgradeChip
import android.os.Build
import android.provider.Settings
import eu.darken.apl.common.compose.Preview2
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.theming.ThemeColor
import eu.darken.apl.common.theming.ThemeMode
import eu.darken.apl.common.theming.ThemePalette
import eu.darken.apl.common.theming.ThemeStyle
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnitSetting
import eu.darken.apl.main.core.BackgroundSyncLevel

@Composable
fun GeneralSettingsScreenHost(
    vm: GeneralSettingsViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    val state by vm.state.collectAsState(initial = null)
    state?.let {
        GeneralSettingsScreen(
            state = it,
            onBack = { vm.navUp() },
            onThemeModeChange = { mode -> vm.setThemeMode(mode) },
            onThemeStyleChange = { style -> vm.setThemeStyle(style) },
            onThemeColorChange = { color, delayMs -> vm.setThemeColor(color, delayMs) },
            onCustomThemeApply = { seed, palette, delayMs -> vm.applyCustomTheme(seed, palette, delayMs) },
            onUpgrade = { vm.goUpgrade() },
            onToggleUpdateCheck = { vm.toggleUpdateCheck() },
            onToggleFakeUpgrade = { vm.toggleFakeUpgrade() },
            onAircraftUnitsChange = { vm.setAircraftUnits(it) },
            onDistanceUnitChange = { vm.setDistanceUnit(it) },
            onBackgroundSyncLevelChange = { vm.setBackgroundSyncLevel(it) },
        )
    }
}

@Composable
fun GeneralSettingsScreen(
    state: GeneralSettingsViewModel.State,
    onBack: () -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onThemeStyleChange: (ThemeStyle) -> Unit,
    onThemeColorChange: (ThemeColor, Long) -> Unit,
    onCustomThemeApply: (Int?, ThemePalette, Long) -> Unit,
    onUpgrade: () -> Unit,
    onToggleUpdateCheck: () -> Unit,
    onToggleFakeUpgrade: () -> Unit,
    onAircraftUnitsChange: (AircraftUnits) -> Unit = {},
    onDistanceUnitChange: (DistanceUnitSetting) -> Unit = {},
    onBackgroundSyncLevelChange: (BackgroundSyncLevel) -> Unit = {},
) {
    var showThemeColorDialog by rememberSaveable { mutableStateOf(false) }
    var showBackgroundSyncDialog by rememberSaveable { mutableStateOf(false) }

    // A theme applied while the dialog animates out recolors the closing dialog, so writes wait for it
    val context = LocalContext.current
    val themeApplyDelayMs = remember(context) {
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        (DIALOG_EXIT_ANIMATION_MS * scale).toLong() + 50L
    }

    Scaffold(
        contentWindowInsets = aplContentWindowInsets(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.general_settings_label)) },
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
            item { SettingsCategoryHeader(title = stringResource(R.string.settings_category_ui_label)) }

            item {
                EnumDropdownItem(
                    title = stringResource(R.string.ui_theme_mode_setting_label),
                    summary = stringResource(R.string.ui_theme_mode_setting_explanation),
                    icon = Icons.TwoTone.DarkMode,
                    currentValue = state.themeMode,
                    values = ThemeMode.entries,
                    onValueChange = onThemeModeChange,
                    lockedAction = lockedAction(
                        isUpgraded = state.isUpgraded,
                        isSettled = state.isUpgradeSettled,
                        isProChoice = state.themeMode != ThemeMode.SYSTEM,
                        reset = { onThemeModeChange(ThemeMode.SYSTEM) },
                        onUpgrade = onUpgrade,
                    ),
                )
            }

            item {
                EnumDropdownItem(
                    title = stringResource(R.string.ui_theme_style_setting_label),
                    summary = stringResource(R.string.ui_theme_style_setting_explanation),
                    icon = Icons.TwoTone.Palette,
                    currentValue = state.themeStyle,
                    values = ThemeStyle.entries,
                    onValueChange = onThemeStyleChange,
                    lockedAction = lockedAction(
                        isUpgraded = state.isUpgraded,
                        isSettled = state.isUpgradeSettled,
                        isProChoice = state.themeStyle != ThemeStyle.DEFAULT,
                        reset = { onThemeStyleChange(ThemeStyle.DEFAULT) },
                        onUpgrade = onUpgrade,
                    ),
                )
            }

            item {
                val isMaterialYouActive = state.themeStyle == ThemeStyle.MATERIAL_YOU && Build.VERSION.SDK_INT >= 31
                ValueItem(
                    title = stringResource(R.string.ui_theme_color_setting_label),
                    icon = Icons.TwoTone.ColorLens,
                    summary = if (isMaterialYouActive) null else stringResource(R.string.ui_theme_color_setting_explanation),
                    disabledReason = if (isMaterialYouActive) {
                        stringResource(R.string.ui_theme_color_setting_disabled_materialyou)
                    } else {
                        null
                    },
                    value = if (isMaterialYouActive) {
                        stringResource(R.string.ui_theme_color_value_system)
                    } else {
                        stringResource(state.themeColor.labelRes)
                    },
                    onClick = { showThemeColorDialog = true },
                    enabled = !isMaterialYouActive,
                    lockedAction = lockedAction(
                        isUpgraded = state.isUpgraded,
                        isSettled = state.isUpgradeSettled,
                        isProChoice = state.themeColor != ThemeColor.BLUE,
                        reset = { onThemeColorChange(ThemeColor.BLUE, 0L) },
                        onUpgrade = onUpgrade,
                    ),
                )
            }

            item { SettingsCategoryHeader(title = stringResource(R.string.settings_category_units_label)) }

            item {
                EnumDropdownItem(
                    title = stringResource(R.string.units_aircraft_setting_label),
                    summary = stringResource(R.string.units_aircraft_setting_explanation),
                    icon = Icons.TwoTone.Speed,
                    currentValue = state.aircraftUnits,
                    values = AircraftUnits.entries,
                    onValueChange = onAircraftUnitsChange,
                )
            }

            item {
                EnumDropdownItem(
                    title = stringResource(R.string.units_distance_setting_label),
                    summary = stringResource(R.string.units_distance_setting_explanation),
                    icon = Icons.TwoTone.Straighten,
                    currentValue = state.distanceUnit,
                    values = DistanceUnitSetting.entries,
                    onValueChange = onDistanceUnitChange,
                )
            }

            item { SettingsCategoryHeader(title = stringResource(R.string.settings_category_alerts_label)) }

            item {
                ValueItem(
                    title = stringResource(R.string.background_sync_setting_label),
                    summary = stringResource(R.string.background_sync_setting_explanation),
                    value = stringResource(state.backgroundSyncLevel.labelRes),
                    icon = Icons.TwoTone.Sync,
                    onClick = { showBackgroundSyncDialog = true },
                )
            }

            if (state.isUpdateCheckSupported) {
                item { SettingsCategoryHeader(title = stringResource(R.string.settings_category_other_label)) }

                item {
                    SettingsSwitchItem(
                        title = stringResource(R.string.updatecheck_setting_enabled_label),
                        summary = stringResource(R.string.updatecheck_setting_enabled_explanation),
                        checked = state.isUpdateCheckEnabled,
                        icon = Icons.TwoTone.SystemUpdate,
                        onCheckedChange = { onToggleUpdateCheck() },
                    )
                }
            }

            if (state.isDebugBuild) {
                item { SettingsCategoryHeader(title = stringResource(R.string.debug_settings_category_label)) }

                item {
                    SettingsSwitchItem(
                        title = stringResource(R.string.debug_fake_upgrade_label),
                        summary = stringResource(R.string.debug_fake_upgrade_summary),
                        checked = state.isFakeUpgradeEnabled,
                        icon = Icons.TwoTone.BugReport,
                        onCheckedChange = { onToggleFakeUpgrade() },
                    )
                }
            }
        }
    }

    if (showThemeColorDialog) {
        ThemeColorDialog(
            selectedOption = state.themeColor,
            customSeed = state.customSeed,
            customPalette = state.customPalette,
            style = state.themeStyle,
            onPresetPicked = { color ->
                showThemeColorDialog = false
                onThemeColorChange(color, themeApplyDelayMs)
            },
            onCustomApplied = { seed, palette ->
                showThemeColorDialog = false
                onCustomThemeApply(seed, palette, themeApplyDelayMs)
            },
            onDismiss = { showThemeColorDialog = false },
        )
    }

    if (showBackgroundSyncDialog) {
        BackgroundSyncDialog(
            selected = state.backgroundSyncLevel,
            isUpgraded = state.isUpgraded,
            onSelect = { level ->
                showBackgroundSyncDialog = false
                onBackgroundSyncLevelChange(level)
            },
            onUpgrade = {
                showBackgroundSyncDialog = false
                onUpgrade()
            },
            onDismiss = { showBackgroundSyncDialog = false },
        )
    }
}

@Composable
private fun BackgroundSyncDialog(
    selected: BackgroundSyncLevel,
    isUpgraded: Boolean,
    onSelect: (BackgroundSyncLevel) -> Unit,
    onUpgrade: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.background_sync_setting_label)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                BackgroundSyncLevel.entries.forEach { level ->
                    val requiresUpgrade = level == BackgroundSyncLevel.FAST && !isUpgraded
                    val onClick: () -> Unit = if (requiresUpgrade) onUpgrade else ({ onSelect(level) })
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = level == selected, role = Role.RadioButton, onClick = onClick)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // A disabled RadioButton with its own onClick swallows taps on its area, see GeneralSettingsScreenTest
                        RadioButton(
                            selected = level == selected,
                            onClick = null,
                            enabled = !requiresUpgrade,
                        )
                        Column(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .weight(1f),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(level.labelRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                if (requiresUpgrade) {
                                    Spacer(Modifier.width(8.dp))
                                    UpgradeChip()
                                }
                            }
                            Text(
                                text = stringResource(level.descriptionRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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

// The dialog window's exit animation: Animation.Material.Dialog -> popup_exit_material, whose alpha and
// translate run for config_activityShortDur (150 ms in the AOSP android-37 framework resources).
private const val DIALOG_EXIT_ANIMATION_MS = 150f

@Preview2
@Composable
private fun GeneralSettingsScreenPreview() {
    PreviewWrapper {
        GeneralSettingsScreen(
            state = GeneralSettingsViewModel.State(
                themeMode = ThemeMode.SYSTEM,
                themeStyle = ThemeStyle.DEFAULT,
                themeColor = ThemeColor.BLUE,
                customSeed = null,
                customPalette = ThemePalette.TONAL_SPOT,
                isUpdateCheckEnabled = true,
                isUpdateCheckSupported = true,
                isUpgraded = false,
                isDebugBuild = true,
                isFakeUpgradeEnabled = false,
                backgroundSyncLevel = BackgroundSyncLevel.BALANCED,
            ),
            onBack = {},
            onThemeModeChange = {},
            onThemeStyleChange = {},
            onThemeColorChange = { _, _ -> },
            onCustomThemeApply = { _, _, _ -> },
            onUpgrade = {},
            onToggleUpdateCheck = {},
            onToggleFakeUpgrade = {},
        )
    }
}

@Preview2
@Composable
private fun GeneralSettingsScreenMaterialYouPreview() {
    PreviewWrapper {
        GeneralSettingsScreen(
            state = GeneralSettingsViewModel.State(
                themeMode = ThemeMode.SYSTEM,
                themeStyle = ThemeStyle.MATERIAL_YOU,
                themeColor = ThemeColor.BLUE,
                customSeed = null,
                customPalette = ThemePalette.TONAL_SPOT,
                isUpdateCheckEnabled = false,
                isUpdateCheckSupported = false,
                isUpgraded = false,
                isDebugBuild = false,
                isFakeUpgradeEnabled = false,
                backgroundSyncLevel = BackgroundSyncLevel.SLOW,
            ),
            onBack = {},
            onThemeModeChange = {},
            onThemeStyleChange = {},
            onThemeColorChange = { _, _ -> },
            onCustomThemeApply = { _, _, _ -> },
            onUpgrade = {},
            onToggleUpdateCheck = {},
            onToggleFakeUpgrade = {},
        )
    }
}

@Composable
private fun <T> EnumDropdownItem(
    title: String,
    summary: String,
    currentValue: T,
    values: List<T>,
    onValueChange: (T) -> Unit,
    icon: ImageVector? = null,
    lockedAction: (() -> Unit)? = null,
) where T : Enum<T>, T : eu.darken.apl.common.preferences.EnumPreference<T> {
    var expanded by remember { mutableStateOf(false) }

    ValueItem(
        title = title,
        summary = summary,
        value = stringResource(currentValue.labelRes),
        onClick = { expanded = true },
        icon = icon,
        lockedAction = lockedAction,
    ) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            values.forEach { value ->
                DropdownMenuItem(
                    text = { Text(stringResource(value.labelRes)) },
                    onClick = {
                        onValueChange(value)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ValueItem(
    title: String,
    summary: String?,
    value: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    disabledReason: String? = null,
    lockedAction: (() -> Unit)? = null,
    anchored: @Composable () -> Unit = {},
) {
    // A disabled row stays inert, also while locked
    val upgradeAction = lockedAction?.takeIf { enabled }

    Box {
        SettingsBaseItem(
            title = title,
            summary = summary,
            icon = icon,
            value = value,
            enabled = enabled,
            disabledReason = disabledReason,
            requiresUpgrade = upgradeAction != null,
            onUpgrade = upgradeAction,
            onClick = upgradeAction ?: onClick,
        )
        // Opens the menu under the value's end (padding: SettingsBaseItem)
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) { anchored() }
    }
}

/**
 * What a row locked without Pro does: open the upgrade, or go back to the free default while it is still set to a
 * Pro choice (Pro lapsed). Null while upgraded. While Pro isn't known yet nothing is reset.
 */
private fun lockedAction(
    isUpgraded: Boolean,
    isSettled: Boolean,
    isProChoice: Boolean,
    reset: () -> Unit,
    onUpgrade: () -> Unit,
): (() -> Unit)? = when {
    isUpgraded -> null
    isProChoice && isSettled -> reset
    else -> onUpgrade
}

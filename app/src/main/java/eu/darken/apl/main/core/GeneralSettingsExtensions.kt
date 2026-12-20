package eu.darken.apl.main.core

import androidx.compose.ui.graphics.Color
import eu.darken.apl.common.theming.ThemeColor
import eu.darken.apl.common.theming.ThemeMode
import eu.darken.apl.common.theming.ThemePalette
import eu.darken.apl.common.theming.ThemeSeed
import eu.darken.apl.common.theming.ThemeStyle
import eu.darken.apl.upgrade.UpgradeRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

data class ThemeState(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val style: ThemeStyle = ThemeStyle.DEFAULT,
    val color: ThemeColor = ThemeColor.BLUE,
    /** An RGB seed for the custom color. Null falls back to [DEFAULT_CUSTOM_SEED]. */
    val customSeed: Int? = null,
    val customPalette: ThemePalette = ThemePalette.TONAL_SPOT,
) {

    /** Resolved regardless of [color], so a picker can show the custom swatch under any preset. */
    val customThemeSeed: ThemeSeed
        get() = ThemeSeed(
            seed = Color((customSeed ?: DEFAULT_CUSTOM_SEED) or 0xFF000000.toInt()),
            palette = customPalette,
        )

    val themeSeed: ThemeSeed
        get() = color.preset ?: customThemeSeed

    companion object {
        /** RGB without alpha, matching how the custom seed is stored. */
        const val DEFAULT_CUSTOM_SEED: Int = 0x2D638E
    }
}

val GeneralSettings.themeState: Flow<ThemeState>
    get() = combine(
        themeMode.flow,
        themeStyle.flow,
        themeColor.flow,
        themeCustomSeed.flow,
        themeCustomPalette.flow,
    ) { mode, style, color, customSeed, customPalette ->
        ThemeState(mode, style, color, customSeed, customPalette)
    }

/**
 * The theme to draw: the stored one only with Pro, else the default, while the stored choice stays for when Pro
 * returns. Before the first answer (null) the stored theme is used, so Pro users see no default theme first.
 */
fun ThemeState.effective(upgrade: UpgradeRepo.Info?): ThemeState =
    if (upgrade != null && !(upgrade.isSettled && upgrade.isPro)) ThemeState() else this

/** [themeState] as drawn, see [effective]. */
fun GeneralSettings.effectiveThemeState(upgradeRepo: UpgradeRepo): Flow<ThemeState> = combine(
    themeState,
    upgradeRepo.upgradeInfo.map<UpgradeRepo.Info, UpgradeRepo.Info?> { it }.onStart { emit(null) },
) { theme, upgrade -> theme.effective(upgrade) }

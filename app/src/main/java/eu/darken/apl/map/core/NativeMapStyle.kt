package eu.darken.apl.map.core

import androidx.annotation.StringRes
import eu.darken.apl.R
import eu.darken.apl.upgrade.UpgradeRepo

/** OpenFreeMap vector styles; [AUTO] picks the light or dark one to match the app theme. */
enum class NativeMapStyle(
    val key: String,
    @StringRes val labelRes: Int,
) {
    AUTO("auto", R.string.map_style_auto),
    POSITRON("positron", R.string.map_layer_ofm_positron),
    DARK("dark", R.string.map_layer_ofm_dark),
    LIBERTY("liberty", R.string.map_layer_ofm_liberty),
    BRIGHT("bright", R.string.map_layer_ofm_bright),
    FIORD("fiord", R.string.map_layer_ofm_fiord),
    ;

    val requiresPro: Boolean get() = this != AUTO

    /** Without Pro a Pro style draws as [AUTO], the stored choice is kept. While Pro isn't known the style stays. */
    fun effective(upgrade: UpgradeRepo.Info): NativeMapStyle =
        if (requiresPro && upgrade.isSettled && !upgrade.isPro) AUTO else this

    fun styleUrl(darkTheme: Boolean): String {
        val name = when (this) {
            AUTO -> if (darkTheme) DARK.key else POSITRON.key
            else -> key
        }
        return "https://tiles.openfreemap.org/styles/$name"
    }

    companion object {
        fun fromKey(key: String?): NativeMapStyle = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

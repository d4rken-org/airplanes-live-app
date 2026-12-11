package eu.darken.apl.map.ui

import android.content.res.Resources
import android.util.TypedValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import eu.darken.apl.map.core.MapSettings
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

/**
 * Map text and icon sizes. Equality covers [text], [icon] and [fontScale] only, so a value can key `remember`.
 *
 * @param spToDp the system's sp to dp conversion, which is non-linear from Android 14 on.
 */
internal class MapScales(
    val text: Float = 1f,
    val icon: Float = 1f,
    val fontScale: Float = 1f,
    private val spToDp: (Float) -> Float = { it * fontScale },
) {

    /** MapLibre text size in dp for a label of [baseSp]. */
    fun textSize(baseSp: Float): Float = spToDp(baseSp) * text

    /**
     * Turns an offset of [baseEm] ems of a [baseSp] label at default sizes into ems at the current text size.
     * MapLibre measures offsets in ems, so without this a larger text would push the label away from its icon.
     * The distance follows the icon size only.
     */
    fun em(baseEm: Float, baseSp: Float): Float = baseEm * baseSp * icon / textSize(baseSp)

    override fun equals(other: Any?): Boolean = other is MapScales &&
        text == other.text && icon == other.icon && fontScale == other.fontScale

    override fun hashCode(): Int = 31 * (31 * text.hashCode() + icon.hashCode()) + fontScale.hashCode()

    override fun toString(): String = "MapScales(text=$text, icon=$icon, fontScale=$fontScale)"
}

internal fun resourcesSpToDp(resources: Resources): (Float) -> Float = { sp ->
    val metrics = resources.displayMetrics
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics) / metrics.density
}

internal fun mapScales(text: Float, icon: Float, resources: Resources): MapScales = MapScales(
    text = text,
    icon = icon,
    fontScale = resources.configuration.fontScale,
    spToDp = resourcesSpToDp(resources),
)

@Composable
internal fun rememberMapScales(text: Float, icon: Float): MapScales {
    val fontScale = LocalConfiguration.current.fontScale
    val density = LocalDensity.current.density
    val resources = LocalResources.current
    return remember(text, icon, fontScale, density, resources) { mapScales(text, icon, resources) }
}

/** The text and icon size factors the settings offer, 1.0 at [defaultIndex]. */
internal object MapSizeSteps {
    val factors: List<Float> = listOf(0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f)
    val defaultIndex: Int = factors.indexOf(1.0f)
    val lastIndex: Int get() = factors.lastIndex

    /** Between two equally near steps, the one nearer to 1.0 wins. */
    fun nearestIndex(factor: Float): Int = factors.indices.minWith(
        compareBy<Int>({ abs(factors[it] - factor) }, { abs(factors[it] - 1.0f) }),
    )

    fun nearest(factor: Float): Float = factors[nearestIndex(factor)]

    /** 1.25 is "125%" in English and "125 %" in German. */
    fun label(factor: Float, locale: Locale): String = NumberFormat.getPercentInstance(locale).format(factor.toDouble())
}

/** The rain radar opacity factors the settings offer. */
internal object RadarOpacitySteps {
    val factors: List<Float> = listOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f)
    const val DEFAULT: Float = MapSettings.DEFAULT_RADAR_OPACITY
    val defaultIndex: Int = factors.indexOf(DEFAULT)
    val lastIndex: Int get() = factors.lastIndex

    fun nearestIndex(factor: Float): Int = factors.indices.minBy { abs(factors[it] - factor) }

    /** 0.7 is "70%" in English and "70 %" in German. */
    fun label(factor: Float, locale: Locale): String = NumberFormat.getPercentInstance(locale).format(factor.toDouble())
}

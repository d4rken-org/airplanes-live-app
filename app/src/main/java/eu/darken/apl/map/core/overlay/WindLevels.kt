package eu.darken.apl.map.core.overlay

import kotlin.math.floor

const val WIND_LEVEL_SURFACE = "sfc"

/** The level wind barbs show from each MapLibre zoom on, by whole zoom steps, lowest zoom first. */
val WIND_BANDS: List<Pair<Int, String>> = listOf(
    0 to "fl340",
    6 to "fl180",
    8 to "fl100",
    10 to WIND_LEVEL_SURFACE,
)

fun windBand(mapLibreZoom: Double): String {
    val step = floor(mapLibreZoom)
    return (WIND_BANDS.lastOrNull { (from, _) -> step >= from } ?: WIND_BANDS.first()).second
}

/** The catalog level showing [band]: the band's own, else the catalog's default, else its first. */
fun resolveWindBand(band: String, levelIds: List<String>, defaultLevel: String?): String? = when {
    band in levelIds -> band
    defaultLevel != null && defaultLevel in levelIds -> defaultLevel
    else -> levelIds.firstOrNull()
}

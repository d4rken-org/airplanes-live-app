package eu.darken.apl.server.api

import kotlinx.serialization.Serializable

/** [overlays] holds only the overlays the server has switched on, in a fixed order. */
@Serializable
data class OverlayCatalogResponse(
    val generatedAt: Long,
    val overlays: List<OverlayDto>,
)

/**
 * [kind], [category], [status] and [access] stay plain strings, so a value this build does not know
 * decodes instead of failing the whole catalog.
 *
 * [tiles] is a path-absolute template such as `/api/v1/overlays/radar/<frame>/{z}/{x}/{y}.png`, resolved
 * against the API base URL. It and [frame] are only set while the overlay is available and allowed.
 * [bounds] is `[west, south, east, north]` in degrees and absent while unavailable.
 * [sourceLayer] and [style] are only set for [KIND_VECTOR]; [sourceLayer] also for [KIND_WIND].
 * [wind] is on every [KIND_WIND] overlay, locked and unavailable ones included.
 * [legend] lists the colours a [KIND_VECTOR] overlay draws in, in display order, locked and unavailable ones included.
 */
@Serializable
data class OverlayDto(
    val id: String,
    val kind: String,
    val category: String,
    val coverage: List<String>,
    val title: String,
    val forecast: Boolean? = null,
    val attribution: List<OverlayAttributionDto>,
    val status: String,
    val access: String,
    val tiles: String? = null,
    val minZoom: Int,
    val maxZoom: Int,
    val tileSize: Int,
    val bounds: List<Double>? = null,
    val frame: OverlayFrameDto? = null,
    val refreshSeconds: Int,
    val sourceLayer: String? = null,
    val style: OverlayVectorStyleDto? = null,
    val wind: OverlayWindDto? = null,
    val legend: List<OverlayLegendItemDto>? = null,
) {

    val isRaster: Boolean
        get() = kind == KIND_RASTER

    val isVector: Boolean
        get() = kind == KIND_VECTOR

    val isWind: Boolean
        get() = kind == KIND_WIND

    val isAvailable: Boolean
        get() = status == STATUS_AVAILABLE

    val isAllowed: Boolean
        get() = access == ACCESS_ALLOWED

    val isUpgradeRequired: Boolean
        get() = access == ACCESS_UPGRADE_REQUIRED

    companion object {
        const val ID_RADAR = "radar"
        const val ID_AIRSPACE = "airspace"
        const val ID_RESTRICTIONS = "restrictions"
        const val ID_MILITARY = "military"
        const val ID_WIND = "wind"
        const val ID_SIGMETS = "sigmets"

        const val KIND_RASTER = "raster"
        const val KIND_VECTOR = "vector"
        const val KIND_WIND = "wind"

        const val CATEGORY_WEATHER = "weather"
        const val CATEGORY_AIRSPACE = "airspace"

        const val STATUS_AVAILABLE = "available"
        const val STATUS_UNAVAILABLE = "unavailable"

        const val ACCESS_ALLOWED = "allowed"
        const val ACCESS_UPGRADE_REQUIRED = "upgrade_required"
    }
}

@Serializable
data class OverlayAttributionDto(
    val text: String,
    val url: String,
)

/**
 * [time] is the oldest [parts] time. [validUntil] is when the frame's content next changes by the clock alone,
 * epoch ms on the server's clock; only some overlays send it.
 */
@Serializable
data class OverlayFrameDto(
    val id: String,
    val time: Long,
    val parts: List<OverlayFramePartDto>,
    val validUntil: Long? = null,
)

@Serializable
data class OverlayFramePartDto(
    val id: String,
    val coverage: List<String>,
    val time: Long,
)

/**
 * Colours are `#rrggbb`. [labelProperty] names the feature property holding the label text, without it
 * there are no labels. [colorProperty] names a feature property whose `#rrggbb` value replaces both colours.
 */
@Serializable
data class OverlayVectorStyleDto(
    val lineColor: String,
    val lineWidth: Double,
    val fillColor: String,
    val fillOpacity: Double,
    val labelProperty: String? = null,
    val colorProperty: String? = null,
)

/**
 * [title] is the English fallback for an [id] the app has no name for, [color] is `#rrggbb`.
 * Every field may be missing: an incomplete item must not fail the whole catalog's decode.
 */
@Serializable
data class OverlayLegendItemDto(
    val id: String? = null,
    val title: String? = null,
    val color: String? = null,
)

/**
 * [levels] name the barb tiles' feature properties per level, each level has [OverlayWindLevelDto.pressureHpa]
 * or [OverlayWindLevelDto.aboveGroundM].
 */
@Serializable
data class OverlayWindDto(
    val levels: List<OverlayWindLevelDto>,
    val defaultLevel: String,
    val jet: OverlayWindJetDto,
)

@Serializable
data class OverlayWindLevelDto(
    val id: String,
    val title: String,
    val pressureHpa: Int? = null,
    val aboveGroundM: Int? = null,
    val directionProperty: String,
    val speedProperty: String,
)

/** The jet stream shading at [level]. [tiles] is a path-absolute template like [OverlayDto.tiles], set with it. */
@Serializable
data class OverlayWindJetDto(
    val level: String,
    val tiles: String? = null,
    val minZoom: Int,
    val maxZoom: Int,
    val tileSize: Int,
    val bands: List<OverlayWindBandDto>,
)

/** [color] is `#rrggbb`. */
@Serializable
data class OverlayWindBandDto(
    val minKt: Int,
    val color: String,
    val opacity: Double,
)

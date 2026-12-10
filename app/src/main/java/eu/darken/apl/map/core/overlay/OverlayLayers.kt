package eu.darken.apl.map.core.overlay

import eu.darken.apl.server.api.OverlayDto

/**
 * An overlay as the map draws it. It holds nothing the map doesn't draw, so an equal spec means the
 * overlay on the map can stay as it is; a new frame comes with a new [tiles] template.
 */
data class OverlaySpec(
    val id: String,
    /** Absolute, with the literal `{z}/{x}/{y}` placeholders. */
    val tiles: String,
    val minZoom: Int,
    val maxZoom: Int,
    val bounds: Bounds?,
    /** HTML links, empty when the overlay names no source. */
    val attribution: String,
    val drawing: Drawing,
) {

    data class Bounds(val west: Double, val south: Double, val east: Double, val north: Double)

    sealed interface Drawing

    data class Raster(val tileSize: Int, val opacity: Double) : Drawing

    /** Colours are `#rrggbb`. A feature's `#rrggbb` value in [colorProperty] replaces both of them. */
    data class Vector(
        val sourceLayer: String,
        val lineColor: String,
        val lineWidth: Double,
        val fillColor: String,
        val fillOpacity: Double,
        val labelProperty: String?,
        val colorProperty: String?,
    ) : Drawing

    /**
     * Barbs from the vector tiles in [tiles], at the [levels] entry the map's zoom picks; [defaultLevel] stands in
     * for a level the catalog doesn't list. [jet] has its own raster source.
     */
    data class Wind(
        val sourceLayer: String,
        val levels: List<Level>,
        val defaultLevel: String?,
        val jet: Jet?,
    ) : Drawing {

        data class Level(val id: String, val directionProperty: String, val speedProperty: String)

        data class Jet(
            val level: String,
            /** Absolute, as [OverlaySpec.tiles]. */
            val tiles: String,
            val minZoom: Int,
            val maxZoom: Int,
            val tileSize: Int,
        )
    }

    val sourceId: String
        get() = "$ID_PREFIX$id"

    val rasterLayerId: String
        get() = "$sourceId-raster"

    val fillLayerId: String
        get() = "$sourceId-fill"

    val lineLayerId: String
        get() = "$sourceId-line"

    val labelLayerId: String
        get() = "$sourceId-label"

    val barbLayerId: String
        get() = "$sourceId-barbs"

    val jetSourceId: String
        get() = "$sourceId-jet"

    val jetLayerId: String
        get() = "$sourceId$JET_LAYER_SUFFIX"

    val sourceIds: List<String>
        get() = listOfNotNull(sourceId, jetSourceId.takeIf { drawing is Wind && drawing.jet != null })

    /** Bottom to top. */
    val layerIds: List<String>
        get() = when (drawing) {
            is Raster -> listOf(rasterLayerId)
            is Vector -> listOfNotNull(fillLayerId, lineLayerId, labelLayerId.takeIf { drawing.labelProperty != null })
            is Wind -> listOfNotNull(jetLayerId.takeIf { drawing.jet != null }, barbLayerId)
        }

    /** The overlay's lowest layer in the overlay stack, the next lower overlay goes below it. A jet is not in it. */
    val anchorLayerId: String
        get() = if (drawing is Wind) barbLayerId else layerIds.first()

    companion object {
        const val ID_PREFIX = "apl-overlay-"
        const val JET_LAYER_SUFFIX = "-jet-raster"
    }
}

/** A step that brings the overlays on the map to what should be drawn, see [OverlayLayers.reconcile]. */
sealed interface OverlayOp {
    val spec: OverlaySpec

    data class RemoveLayers(override val spec: OverlaySpec) : OverlayOp

    data class RemoveSource(override val spec: OverlaySpec) : OverlayOp

    data class AddSource(override val spec: OverlaySpec) : OverlayOp

    /** Each layer, bottom to top, right below [belowLayerId]; null is right below the app's own layers. */
    data class AddLayers(override val spec: OverlaySpec, val belowLayerId: String?) : OverlayOp
}

object OverlayLayers {

    /** Lets the base map's coastlines and place names show through rain. */
    const val RADAR_OPACITY = 0.7

    private const val APP_LAYER_PREFIX = "apl-"

    /** By kind only, a locked or unavailable overlay comes without tiles or style. */
    fun canDraw(overlay: OverlayDto): Boolean = overlay.isRaster || overlay.isVector || overlay.isWind

    /** What to draw, in catalog order. [baseUrl] is the API base URL the catalog's tile paths belong to. */
    fun drawable(
        overlays: List<OverlayDto>,
        enabled: Set<String>,
        isBlocked: Boolean,
        baseUrl: String,
    ): List<OverlaySpec> {
        if (isBlocked) return emptyList()
        return overlays.mapNotNull { overlay ->
            if (overlay.id !in enabled || !overlay.isAvailable || !overlay.isAllowed) return@mapNotNull null
            val tiles = overlay.tiles ?: return@mapNotNull null
            val drawing = drawingOf(overlay, baseUrl) ?: return@mapNotNull null
            OverlaySpec(
                id = overlay.id,
                tiles = absoluteTiles(baseUrl, tiles),
                minZoom = overlay.minZoom,
                maxZoom = overlay.maxZoom,
                bounds = overlay.bounds
                    ?.takeIf { it.size == 4 }
                    ?.let { (west, south, east, north) -> OverlaySpec.Bounds(west, south, east, north) },
                attribution = overlay.attribution.joinToString(" ") {
                    "<a href=\"${it.url.escapeHtml()}\">${it.text.escapeHtml()}</a>"
                },
                drawing = drawing,
            )
        }
    }

    // Not HttpUrl.resolve(), it would percent-encode the placeholders
    private fun absoluteTiles(baseUrl: String, tiles: String): String = baseUrl.trimEnd('/') + tiles

    /**
     * Null for a kind this build doesn't know, for a vector overlay without its layer or style, and for a wind
     * overlay without its layer or levels.
     */
    private fun drawingOf(overlay: OverlayDto, baseUrl: String): OverlaySpec.Drawing? = when {
        overlay.isRaster -> OverlaySpec.Raster(
            tileSize = overlay.tileSize,
            opacity = if (overlay.id == OverlayDto.ID_RADAR) RADAR_OPACITY else 1.0,
        )

        overlay.isVector -> {
            val sourceLayer = overlay.sourceLayer
            val style = overlay.style
            if (sourceLayer == null || style == null) {
                null
            } else {
                OverlaySpec.Vector(
                    sourceLayer = sourceLayer,
                    lineColor = style.lineColor,
                    lineWidth = style.lineWidth,
                    fillColor = style.fillColor,
                    fillOpacity = style.fillOpacity,
                    labelProperty = style.labelProperty,
                    colorProperty = style.colorProperty,
                )
            }
        }

        overlay.isWind -> {
            val sourceLayer = overlay.sourceLayer
            val wind = overlay.wind
            if (sourceLayer == null || wind == null || wind.levels.isEmpty()) {
                null
            } else {
                OverlaySpec.Wind(
                    sourceLayer = sourceLayer,
                    levels = wind.levels.map {
                        OverlaySpec.Wind.Level(
                            id = it.id,
                            directionProperty = it.directionProperty,
                            speedProperty = it.speedProperty,
                        )
                    },
                    defaultLevel = wind.defaultLevel,
                    jet = wind.jet.tiles?.let { tiles ->
                        OverlaySpec.Wind.Jet(
                            level = wind.jet.level,
                            tiles = absoluteTiles(baseUrl, tiles),
                            minZoom = wind.jet.minZoom,
                            maxZoom = wind.jet.maxZoom,
                            tileSize = wind.jet.tileSize,
                        )
                    },
                )
            }
        }

        else -> null
    }

    private fun String.escapeHtml(): String = this
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /**
     * The layer a jet goes right below, from the style's [layerIds] bottom to top. Below the base map's place
     * names, so the shading doesn't wash them out; a style without them gets it below the overlay stack.
     * Null is right below the app's own layers.
     */
    fun jetBelowLayerId(layerIds: List<String>, symbolLayerIds: Set<String>): String? =
        layerIds.firstOrNull { it in symbolLayerIds && !it.startsWith(APP_LAYER_PREFIX) }
            ?: layerIds.firstOrNull {
                it.startsWith(OverlaySpec.ID_PREFIX) && !it.endsWith(OverlaySpec.JET_LAYER_SUFFIX)
            }

    /**
     * Turns the [applied] overlays into the [wanted] ones, both in catalog order. An equal spec stays.
     * Removals come first, a source can't go while a layer still uses it. Then the overlays to add go in
     * from the top down, each below the next overlay in catalog order, which is already in place by then.
     *
     * Applied `[radar, restrictions, military]`, wanted the same with a new restrictions frame: the old
     * restrictions go, the new ones go in below military's first layer, so above radar again.
     */
    fun reconcile(applied: List<OverlaySpec>, wanted: List<OverlaySpec>): List<OverlayOp> {
        val unchanged = wanted.filter { it in applied }
        // Overlays the catalog now orders differently can't stay where they are
        val kept = if (applied.filter { it in unchanged } == unchanged) unchanged else emptyList()

        val ops = mutableListOf<OverlayOp>()
        applied.filter { it !in kept }.forEach {
            ops += OverlayOp.RemoveLayers(it)
            ops += OverlayOp.RemoveSource(it)
        }

        var above: OverlaySpec? = null
        wanted.asReversed().forEach { spec ->
            if (spec !in kept) {
                ops += OverlayOp.AddSource(spec)
                ops += OverlayOp.AddLayers(spec, above?.anchorLayerId)
            }
            above = spec
        }
        return ops
    }
}

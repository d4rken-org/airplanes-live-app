package eu.darken.apl.map.ui

// The arithmetic behind the sizes of the map's aircraft, badges and labels, shared by its layers and the followed mark.
// Free of Android and MapLibre classes, so plain JVM tests can load it. Sizes in dp, icon sizes as MapLibre's icon-size.

/** MapLibre zoom to the traffic's icon size at icon factor 1. */
internal val ZOOM_SCALES = listOf(2.0 to 0.35f, 6.0 to 0.6f, 9.0 to 0.8f)

/** [ZOOM_SCALES] for something drawn [factor] times the traffic's size, at the icon factor [icon] of [MapScales]. */
internal fun zoomStops(factor: Float, icon: Float): List<Pair<Double, Float>> =
    ZOOM_SCALES.map { (zoom, scale) -> zoom to scale * factor * icon }

/**
 * What the map's zoom interpolation over [zoomStops] gives at [zoom], for drawing outside the map. Like the map, it
 * interpolates [value] between the stops, which is not [value] of the interpolated size.
 */
internal fun zoomScale(zoom: Double, factor: Float, icon: Float, value: (Float) -> Float = { it }): Float {
    val stops = zoomStops(factor, icon)
    val (firstZoom, firstSize) = stops.first()
    if (zoom <= firstZoom) return value(firstSize)
    stops.zipWithNext().forEach { (from, to) ->
        if (zoom <= to.first) {
            val fraction = ((zoom - from.first) / (to.first - from.first)).toFloat()
            val start = value(from.second)
            return start + (value(to.second) - start) * fraction
        }
    }
    return value(stops.last().second)
}

/**
 * A badge's icon size beside an aircraft of icon size [iconSize]. Far out the aircraft get too small to carry a
 * readable badge at their size; the minimum grows with the icon factor [icon], so larger icons get larger badges there too.
 */
internal fun badgeSize(iconSize: Float, icon: Float): Float = maxOf(iconSize, BADGE_MIN_SIZE * icon)

/** A traffic badge's centre from its aircraft's in dp, both ways, at icon size [size]. */
internal fun trafficBadgeShift(size: Float): Float = BADGE_OFFSET * size

/**
 * A selected badge's icon-offset, both ways, at icon size [size] for a halo of [radius] dp at icon size 1. MapLibre
 * multiplies an icon-offset by the badge's own icon size, which [badgeSize] is.
 */
internal fun selectedBadgeIconOffset(size: Float, icon: Float, radius: Float): Float =
    SELECTED_BADGE_OFFSET_PER_RADIUS * radius * size / badgeSize(size, icon)

/** In ems of a [labelSize] dp label: its top [SELECTED_LABEL_GAP] below a halo of [radius] dp at icon size 1, drawn at [size]. */
internal fun haloLabelOffsetEm(size: Float, radius: Float, labelSize: Float): Float =
    (size * radius + SELECTED_LABEL_GAP) / labelSize

/** In ems of the aircraft labels at their full size. */
internal fun aircraftLabelOffsetEm(scales: MapScales): Float = scales.em(LABEL_OFFSET, LABEL_SIZE)

internal const val SELECTED_ICON_FACTOR = 1.25f

/** Between the selected aircraft's halo and its label, whatever the sizes. */
internal const val SELECTED_LABEL_GAP = 4f

/** Badge centre from the aircraft's, in the aircraft image's dp at icon size 1, both ways. */
internal const val BADGE_OFFSET = 10f

/** A selected badge's centre from the aircraft's per dp of halo radius, both ways: [BADGE_OFFSET] beside a 15 dp halo. */
internal const val SELECTED_BADGE_OFFSET_PER_RADIUS = BADGE_OFFSET / 15f
internal const val BADGE_MIN_SIZE = 0.6f

internal const val LABEL_MIN_SIZE = 9f
internal const val LABEL_SIZE = 11f

/** Ems of a [LABEL_SIZE] label below the aircraft. */
private const val LABEL_OFFSET = 1.0f

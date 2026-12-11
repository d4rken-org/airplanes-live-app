package eu.darken.apl.map.ui

import android.graphics.Color

// What the map draws its lines and areas with, shared with its legend. Widths and radii in dp.

/** The selected aircraft's flown path. */
internal const val TRAIL_LINE_WIDTH = 3f

/** The dashed line across a stretch without reception. */
internal const val GAP_LINE_WIDTH = 2f
internal const val GAP_OPACITY = 0.8f
internal val GAP_DASH = listOf(3f, 2f)

/** The dotted line from the selected aircraft to where it is predicted to go, and the marker at its end. */
internal val PREDICTED_PATH_COLOR = Color.parseColor("#37474F")
internal const val PREDICTED_PATH_WIDTH = 3f
internal const val PREDICTED_PATH_OPACITY = 0.9f

// Round caps on zero-length dashes: dots one line width across
internal val PREDICTED_PATH_DASH = listOf(0f, 2f)
internal const val PREDICTED_END_RADIUS = 4f
internal const val PREDICTED_END_STROKE_WIDTH = 2f

// counterpart: the disc of ic_map_watch_badge
internal val WATCH_ZONE_COLOR = Color.parseColor("#1565C0")
internal const val WATCH_ZONE_FILL_OPACITY = 0.06f
internal const val WATCH_ZONE_OUTLINE_WIDTH = 1.5f
internal val WATCH_ZONE_DASH = listOf(3f, 2f)
internal const val WATCH_ZONE_CENTER_RADIUS = 3.5f
internal const val WATCH_ZONE_CENTER_STROKE_WIDTH = 1.5f

/**
 * A MapLibre dash array counts in line widths, it scales `line-dasharray` by `line-width` (MapLibre Android 13.6.1).
 * Drawn outside the map, the same dashes are `[3, 2]` at width 2: `[6, 4]` dp.
 */
internal fun dashIntervalsDp(dash: List<Float>, lineWidth: Float): List<Float> = dash.map { it * lineWidth }

package eu.darken.apl.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.map.core.overlay.WIND_BANDS
import eu.darken.apl.map.core.overlay.resolveWindBand
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import kotlin.math.roundToInt

/**
 * Wind barbs drawn for a north wind, staff pointing up. The station is the bitmap centre, so the map turns a
 * barb about its station. Pennant 50 kt, full feather 10 kt, half feather 5 kt, calm is a circle.
 */
internal object WindBarbs {

    const val MAX_KNOTS = 250
    private const val STEP_KNOTS = 5
    private const val HALF_STEP = STEP_KNOTS / 2.0

    val KNOTS: List<Int> = (0..MAX_KNOTS step STEP_KNOTS).toList()

    private const val PROP_HEMISPHERE = "hemisphere"
    private const val SOUTHERN = "s"

    /** The same thresholds as [iconImage]: 0 below 2.5 kt, then the nearest bin, 2.5 rounding up. */
    fun barbKnots(speedKnots: Double): Int = KNOTS.lastOrNull { it > 0 && speedKnots >= it - HALF_STEP } ?: 0

    fun imageName(knots: Int, southern: Boolean): String =
        if (southern) "apl-wind-barb-$knots-s" else "apl-wind-barb-$knots"

    /** White on transparent. The southern set carries its feathers on the left, as southern charts draw them. */
    fun barb(knots: Int, density: Float, southern: Boolean): Bitmap {
        require(knots in 0..MAX_KNOTS && knots % STEP_KNOTS == 0) { "No barb for $knots kt" }
        val northern = drawNorthern(knots, density)
        return if (southern) northern.mirrored() else northern
    }

    /** By image name, for `addImage(name, bitmap, sdf = true)`, which expects the distance field ready made. */
    fun mapImages(density: Float): Map<String, Bitmap> = buildMap {
        KNOTS.forEach { knots ->
            listOf(false, true).forEach { southern ->
                put(imageName(knots, southern), barb(knots, density, southern).toDistanceField())
            }
        }
    }

    fun iconImage(level: OverlaySpec.Wind.Level): Expression {
        val speed = Expression.toNumber(Expression.get(level.speedProperty))
        fun bins(southern: Boolean): Expression = Expression.step(
            speed,
            Expression.literal(imageName(0, southern)),
            *KNOTS.filter { it > 0 }
                .map { Expression.stop(it - HALF_STEP, Expression.literal(imageName(it, southern))) }
                .toTypedArray(),
        )
        return Expression.switchCase(
            Expression.eq(Expression.get(PROP_HEMISPHERE), SOUTHERN),
            bins(southern = true),
            bins(southern = false),
        )
    }

    /** MapLibre rotates clockwise in degrees, so the direction the wind blows from turns a north wind barb 1:1. */
    fun iconRotate(level: OverlaySpec.Wind.Level): Expression =
        Expression.toNumber(Expression.get(level.directionProperty))

    /** The barb layer's properties, the level following the zoom by [WIND_BANDS]. */
    fun layerProperties(wind: OverlaySpec.Wind): Array<PropertyValue<*>> = arrayOf(
        PropertyFactory.iconImage(byZoom(wind, ::iconImage)),
        PropertyFactory.iconRotate(byZoom(wind, ::iconRotate)),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
        PropertyFactory.iconColor(COLOR),
        PropertyFactory.iconHaloColor(HALO_COLOR),
        PropertyFactory.iconHaloWidth(HALO_WIDTH),
        PropertyFactory.iconOpacity(OPACITY),
    )

    // Symbol layout evaluates zoom per whole tile zoom, so the level switches at the bands' whole steps
    private fun byZoom(wind: OverlaySpec.Wind, levelExpression: (OverlaySpec.Wind.Level) -> Expression): Expression {
        val ids = wind.levels.map { it.id }
        val outputs = WIND_BANDS.map { (from, band) ->
            val id = resolveWindBand(band, ids, wind.defaultLevel)
            from to levelExpression(wind.levels.first { it.id == id })
        }
        return Expression.step(
            Expression.zoom(),
            outputs.first().second,
            *outputs.drop(1).map { (from, output) -> Expression.stop(from, output) }.toTypedArray(),
        )
    }

    fun strokeWidthPx(density: Float): Float = 1.6f * density * STROKE_SCALE

    private fun drawNorthern(knots: Int, density: Float): Bitmap {
        val d = density * SCALE
        val pennants = knots / 50
        val full = (knots % 50) / 10
        val half = (knots % 10) / 5
        val pennantHeight = 4.5f * d
        val spacing = 3f * d
        val needed = pennants * (pennantHeight + d) + (full + half) * spacing + 6f * d
        val staff = maxOf(20f * d, needed)
        val featherDx = 8f * d
        val featherDy = 3.5f * d
        val pad = 2f * density
        val size = (2 * (staff + featherDy + pad)).roundToInt()

        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = strokeWidthPx(density)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        if (knots == 0) {
            canvas.drawCircle(cx, cy, 4f * d, paint)
            return bitmap
        }

        val tip = cy - staff
        canvas.drawLine(cx, cy, cx, tip, paint)
        var y = tip
        repeat(pennants) {
            paint.style = Paint.Style.FILL
            val pennant = Path().apply {
                moveTo(cx, y)
                lineTo(cx + featherDx, y - featherDy * 0.6f)
                lineTo(cx, y + pennantHeight)
                close()
            }
            canvas.drawPath(pennant, paint)
            paint.style = Paint.Style.STROKE
            y += pennantHeight + d
        }
        repeat(full) {
            canvas.drawLine(cx, y, cx + featherDx, y - featherDy, paint)
            y += spacing
        }
        if (half == 1) {
            // A half feather alone at the tip would read as a full one
            if (pennants == 0 && full == 0) y += spacing
            canvas.drawLine(cx, y, cx + featherDx / 2, y - featherDy / 2, paint)
        }
        return bitmap
    }

    // Copies pixels rather than drawing through a flipped canvas, so both sets match pixel for pixel
    private fun Bitmap.mirrored(): Bitmap {
        val pixels = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        val flipped = IntArray(pixels.size)
        for (y in 0 until height) for (x in 0 until width) {
            flipped[y * width + x] = pixels[y * width + width - 1 - x]
        }
        return createBitmap(width, height).apply { setPixels(flipped, 0, width, 0, 0, width, height) }
    }

    private const val COLOR = "#37474F"
    private const val HALO_COLOR = "#FFFFFF"
    private const val HALO_WIDTH = 1.2f
    private const val OPACITY = 0.9f

    private const val SCALE = 0.75f

    // Strokes thin less than the geometry so small barbs stay legible
    private const val STROKE_SCALE = 0.5f + 0.5f * SCALE
}

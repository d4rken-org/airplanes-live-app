package eu.darken.apl.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import eu.darken.apl.common.flagEmoji
import eu.darken.apl.map.core.MapLabel
import org.maplibre.android.maps.Style
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

/** How much larger than their base size the map draws its labels. */
internal const val MAP_TEXT_SCALE = 1f

/**
 * One em in pixels of a label layer drawn at [textSize], the text size its flag emoji is drawn at.
 * MapLibre draws an image inside formatted text at the image's own size, whatever the layer's text size
 * (MapLibre Android 13.6.1, maplibre-native `shaping.cpp`: an image section's scale is multiplied by
 * `ONE_EM / layoutTextSize`).
 */
internal fun flagImagePx(textSize: Float, density: Float, textScale: Float = MAP_TEXT_SCALE): Int =
    (textSize * textScale * density).roundToInt().coerceAtLeast(1)

/** [code] is a lowercase ISO alpha-2 code, a new [px] is a new image rather than a replaced one. */
internal data class FlagImage(val code: String, val px: Int) {
    val id: String = "apl-flag-$code-$px"
}

/**
 * What a label feature carries. [text] is the plain label; with a flag, [flagImage] goes first and
 * [flagText] after it, e.g. " DLH4TK\nA320" with the space only before the first line, absent without text.
 */
internal data class LabelProperties(val text: String, val flagImage: FlagImage?, val flagText: String?)

internal fun labelProperties(label: MapLabel, flagPx: Int): LabelProperties {
    val code = label.flag?.takeIf { flagEmoji(it) != null }?.lowercase(Locale.ROOT)
        ?: return LabelProperties(text = label.text, flagImage = null, flagText = null)
    return LabelProperties(
        text = label.text,
        flagImage = FlagImage(code, flagPx),
        flagText = label.text.takeIf { it.isNotEmpty() }?.let { " $it" },
    )
}

/** Flag bitmaps rendered once, and added to each style before features that show them are written to it. */
internal class FlagImages(private val density: Float) {
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()
    private var style: Style? = null
    private val added = HashSet<String>()

    /** On any thread, so that adding them later on the main thread finds them drawn. */
    fun render(flags: Collection<FlagImage>) {
        flags.forEach { bitmapOf(it) }
    }

    /** On the main thread. */
    fun addTo(style: Style, flag: FlagImage) {
        // A new style starts without our images
        if (this.style !== style) {
            this.style = style
            added.clear()
        }
        if (flag.id in added) return
        style.addImage(flag.id, bitmapOf(flag))
        added.add(flag.id)
    }

    fun addTo(style: Style, flags: Collection<FlagImage>) {
        flags.forEach { addTo(style, it) }
    }

    private fun bitmapOf(flag: FlagImage): Bitmap = bitmaps.getOrPut(flag.id) { renderFlag(flag, density) }
}

/**
 * The flag emoji's drawn pixels at text size [FlagImage.px], cropped to them: the glyph as large as a
 * text label of that size draws it.
 */
private fun renderFlag(flag: FlagImage, density: Float): Bitmap {
    val emoji = flagEmoji(flag.code) ?: flag.code
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = flag.px * FLAG_RENDER_SCALE }
    val metrics = paint.fontMetrics
    val pad = ceil(paint.textSize / 4f).toInt()
    val sourceWidth = ceil(paint.measureText(emoji)).toInt().coerceAtLeast(1) + 2 * pad
    val sourceHeight = ceil(metrics.bottom - metrics.top).toInt().coerceAtLeast(1) + 2 * pad
    val source = createBitmap(sourceWidth, sourceHeight)
    Canvas(source).drawText(emoji, pad.toFloat(), pad - metrics.top, paint)

    val pixels = IntArray(sourceWidth * sourceHeight).also { source.getPixels(it, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight) }
    val box = opaqueExtent(pixels, sourceWidth, sourceHeight).drawn.takeUnless { it.isEmpty }
        ?: PixelBox(0, 0, sourceWidth, sourceHeight)
    val drawnWidth = (box.right - box.left) / FLAG_RENDER_SCALE
    val drawnHeight = (box.bottom - box.top) / FLAG_RENDER_SCALE
    val width = ceil(drawnWidth).toInt().coerceAtLeast(1)
    val height = ceil(drawnHeight).toInt().coerceAtLeast(1)

    val image = createBitmap(width, height)
    // MapLibre Android 13.6.1 takes an image's pixel ratio from its bitmap's density (Style.toImage)
    image.density = (density * DENSITY_DPI_PER_DP).roundToInt()
    Canvas(image).drawBitmap(
        source,
        Rect(box.left, box.top, box.right, box.bottom),
        RectF(0f, 0f, drawnWidth, drawnHeight),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    source.recycle()
    return image
}

/** Drawn larger and scaled down, so the edges stay smooth. */
private const val FLAG_RENDER_SCALE = 2f

private const val DENSITY_DPI_PER_DP = 160f

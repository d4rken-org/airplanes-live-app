package eu.darken.apl.map.ui

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonPrimitive

// Sizing the base map's own labels, which come with the remote style. Works on the values as MapLibre reports
// them (null when unset, a number, or an expression as Gson JSON) and is free of MapLibre classes, so plain JVM
// tests load it.

/** Starts the ids of the app's own layers, counterparts: `LAYER_*` in NativeMapView, `OverlaySpec`. */
internal const val APP_LAYER_PREFIX = "apl-"

internal fun isAppLayer(id: String): Boolean = id.startsWith(APP_LAYER_PREFIX)

/** A base map symbol layer's sizes as its style set them. */
internal class BaseSymbolSizes(val textSize: Any?, val iconSize: Any?, val textOnIcon: Boolean)

/** New sizes for a base map symbol layer, null where the original stays. */
internal data class ScaledSymbolSizes(val textSize: JsonElement?, val iconSize: JsonElement?)

/**
 * The text at [scales]. Text on an icon grows the icon by the factor its own constant text size grows by. With an
 * unset or expression text size it takes the style-spec default size's factor: shields have one icon size, so a
 * single representative factor keeps it simple.
 */
internal fun BaseSymbolSizes.scaled(scales: MapScales): ScaledSymbolSizes {
    val constant = when (textSize) {
        is Number -> textSize.toFloat()
        is JsonPrimitive -> if (textSize.isNumber) textSize.asFloat else null
        else -> null
    }?.takeIf { it > 0f }
    val iconFactor = constant?.let { scales.textSize(it) / it }
        ?: (scales.textSize(DEFAULT_TEXT_SIZE) / DEFAULT_TEXT_SIZE)
    return ScaledSymbolSizes(
        textSize = scaledSize(textSize, DEFAULT_TEXT_SIZE, scales::textSize),
        iconSize = if (textOnIcon) scaledSize(iconSize, DEFAULT_ICON_SIZE) { it * iconFactor } else null,
    )
}

/**
 * [original] with every size it can produce passed through [size], [default] standing in when unset. MapLibre
 * accepts a zoom curve only at the top of an expression, so curves and branches are rewritten output by output.
 * Null when the shape isn't understood.
 */
internal fun scaledSize(original: Any?, default: Float, size: (Float) -> Float): JsonElement? = when (original) {
    null, is JsonNull -> JsonPrimitive(size(default))
    is Number -> JsonPrimitive(size(original.toFloat()))
    is JsonElement -> scaledOutput(original, size(default) / default, size)
    else -> null
}

private fun scaledOutput(value: JsonElement, factor: Float, size: (Float) -> Float): JsonElement? {
    if (value is JsonPrimitive) return if (value.isNumber) JsonPrimitive(size(value.asFloat)) else null
    if (value !is JsonArray || value.size() == 0) return null
    val outputs = when (value.operator) {
        // ["interpolate", type, input, stop, output, ...]
        "interpolate" -> curveOutputs(value) ?: return null
        // ["step", input, output, stop, output, ...]
        "step" -> curveOutputs(value)?.let { listOf(2) + it } ?: return null
        // ["match", input, label, output, ..., fallback]
        "match" -> branchOutputs(value, first = 3) ?: return null
        // ["case", condition, output, ..., fallback]
        "case" -> branchOutputs(value, first = 2) ?: return null
        else -> return if (value.hasZoom()) null else JsonArray().apply {
            add("*")
            add(value)
            add(factor)
        }
    }
    val scaled = value.deepCopy()
    outputs.forEach { index -> scaled.set(index, scaledOutput(value[index], factor, size) ?: return null) }
    return scaled
}

/** The outputs after the curve's numeric stops, which start at index 3, null if it has none or is malformed. */
private fun curveOutputs(curve: JsonArray): List<Int>? {
    if (curve.size() < 5 || (curve.size() - 3) % 2 != 0) return null
    val stops = 3 until curve.size() step 2
    if (stops.any { (curve[it] as? JsonPrimitive)?.isNumber != true }) return null
    return stops.map { it + 1 }
}

/** Every second index from [first], then the fallback; null without a branch or a fallback. */
private fun branchOutputs(branches: JsonArray, first: Int): List<Int>? {
    val last = branches.size() - 1
    if (last < first + 1 || (last - first) % 2 != 1) return null
    return (first until last step 2) + last
}

private val JsonArray.operator: String?
    get() = (get(0) as? JsonPrimitive)?.takeIf { it.isString }?.asString

private fun JsonElement.hasZoom(): Boolean =
    this is JsonArray && size() > 0 && (operator == "zoom" || any { it.hasZoom() })

/**
 * Text drawn centred on its icon, like road shields, as opposed to labels beside an icon (POIs, place dots).
 * Arguments as MapLibre reports them, unset as null.
 */
internal fun isTextOnIcon(iconImage: Any?, textField: Any?, textAnchor: Any?, textOffset: Any?): Boolean {
    if (iconImage == null || iconImage == "" || textField == null) return false
    if (textAnchor != null && textAnchor != "center") return false
    return textOffset == null || textOffset.isZeroOffset()
}

private fun Any.isZeroOffset(): Boolean {
    val values = when (this) {
        is Array<*> -> toList()
        is JsonArray -> map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isNumber)?.asNumber }
        else -> return false
    }
    return values.size == 2 && values.all { it is Number && it.toFloat() == 0f }
}

/** The style spec's text-size when unset. */
private const val DEFAULT_TEXT_SIZE = 16f

/** The style spec's icon-size when unset. */
private const val DEFAULT_ICON_SIZE = 1f

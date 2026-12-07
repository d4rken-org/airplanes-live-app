package eu.darken.apl.common.chart

import com.patrykandpatrick.vico.core.cartesian.CartesianDrawingContext
import com.patrykandpatrick.vico.core.cartesian.CartesianMeasuringContext
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.layer.CartesianLayerDimensions
import com.patrykandpatrick.vico.core.common.component.TextComponent
import kotlin.math.max

enum class DayLabelPolicy {
    /** The last candidate is always labelled, and Vico reserves room for it at the end. */
    KEEP_LAST,

    /** Every label must fit between the plot's start and end; no room is reserved at the end. */
    FIT_BOTH_EDGES,
}

/**
 * Labels every candidate day that fits. Vico 2.1.2 (`HorizontalAxis.drawUnderLayers`) truncates each label to
 * the distance to its neighbouring labels, the first one to twice its distance to the layer's start and the last
 * one to twice its distance to the layer's end, so a label is only placed where both it and its right neighbour fit.
 */
class DayLabelPlacer(
    private val candidates: List<Double>,
    private val label: TextComponent,
    private val text: (Double) -> CharSequence,
    private val policy: DayLabelPolicy,
) : HorizontalAxis.ItemPlacer {

    override fun getShiftExtremeLines(context: CartesianDrawingContext): Boolean = false

    override fun getLastLabelValue(context: CartesianMeasuringContext, maxLabelWidth: Float): Double? = when (policy) {
        DayLabelPolicy.KEEP_LAST -> candidates.lastOrNull()
        DayLabelPolicy.FIT_BOTH_EDGES -> null
    }

    override fun getLabelValues(
        context: CartesianDrawingContext,
        visibleXRange: ClosedFloatingPointRange<Double>,
        fullXRange: ClosedFloatingPointRange<Double>,
        maxLabelWidth: Float,
    ): List<Double> = with(context) {
        fun offset(x: Double) = ((x - fullXRange.start) / ranges.xStep).toFloat() * layerDimensions.xSpacing
        selectDayLabels(
            candidates = candidates,
            offset = ::offset,
            width = { x -> label.getWidth(context = this, text = text(x), pad = true) },
            endOffset = offset(fullXRange.endInclusive),
            gap = LABEL_GAP_DP * density,
            policy = policy,
        )
    }

    override fun getLineValues(
        context: CartesianDrawingContext,
        visibleXRange: ClosedFloatingPointRange<Double>,
        fullXRange: ClosedFloatingPointRange<Double>,
        maxLabelWidth: Float,
    ): List<Double> = candidates

    override fun getWidthMeasurementLabelValues(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        fullXRange: ClosedFloatingPointRange<Double>,
    ): List<Double> = candidates

    // Vico 2.1.2 `HorizontalAxis.getMaxLabelHeight` calls `maxOf` on these, and without a value the axis would
    // reserve no label height.
    override fun getHeightMeasurementLabelValues(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        fullXRange: ClosedFloatingPointRange<Double>,
        maxLabelWidth: Float,
    ): List<Double> = candidates.ifEmpty { listOf(fullXRange.start) }

    override fun getStartLayerMargin(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        tickThickness: Float,
        maxLabelWidth: Float,
    ): Float = (tickThickness / 2 - layerDimensions.unscalableStartPadding).coerceAtLeast(0f)

    override fun getEndLayerMargin(
        context: CartesianMeasuringContext,
        layerDimensions: CartesianLayerDimensions,
        tickThickness: Float,
        maxLabelWidth: Float,
    ): Float = (tickThickness / 2 - layerDimensions.unscalableEndPadding).coerceAtLeast(0f)
}

/**
 * Picks the candidates whose labels can be drawn untruncated, walking from the right. [offset] is a candidate's
 * distance from the plot's start, [endOffset] the plot's end.
 */
fun selectDayLabels(
    candidates: List<Double>,
    offset: (Double) -> Float,
    width: (Double) -> Float,
    endOffset: Float,
    gap: Float,
    policy: DayLabelPolicy,
): List<Double> {
    fun fitsStart(x: Double, labelWidth: Float) = 2 * offset(x) >= labelWidth + gap
    fun fitsEnd(x: Double, labelWidth: Float) = 2 * (endOffset - offset(x)) >= labelWidth + gap

    val eligible = when (policy) {
        DayLabelPolicy.KEEP_LAST -> candidates.dropLast(1).filter { fitsStart(it, width(it)) } + candidates.takeLast(1)
        DayLabelPolicy.FIT_BOTH_EDGES -> candidates.filter {
            val labelWidth = width(it)
            fitsStart(it, labelWidth) && fitsEnd(it, labelWidth)
        }
    }
    if (eligible.isEmpty()) return emptyList()

    val kept = ArrayDeque<Double>()
    var next = eligible.last()
    var nextWidth = width(next)
    kept.addFirst(next)
    for (x in eligible.dropLast(1).asReversed()) {
        val labelWidth = width(x)
        if (offset(next) - offset(x) >= max(labelWidth, nextWidth) + gap) {
            kept.addFirst(x)
            next = x
            nextWidth = labelWidth
        }
    }
    return kept.toList()
}

private const val LABEL_GAP_DP = 6f

package eu.darken.apl.common.chart

import android.icu.text.CompactDecimalFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

/** A y-axis label: whole numbers below 1000, compact above, e.g. en 1500 gives "1.5K". */
fun formatAxisValue(value: Double, locale: Locale): String = if (value < 1000) {
    formatWholeValue(value, locale)
} else {
    CompactDecimalFormat.getInstance(locale, CompactDecimalFormat.CompactStyle.SHORT).format(value)
}

/** Rounded half-up, e.g. 52.5 gives "53". */
fun formatWholeValue(value: Double, locale: Locale): String =
    NumberFormat.getIntegerInstance(locale).format(value.roundToLong())

/** One decimal below 10, whole numbers above, e.g. 0.8 gives "0.8", 9.96 gives "10" and 12.3 gives "12". */
fun formatValueWithDecimalBelowTen(value: Double, locale: Locale): String {
    val rounded = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP)
    if (rounded >= BigDecimal.TEN) return formatWholeValue(value, locale)
    return NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        roundingMode = RoundingMode.HALF_UP
    }.format(rounded)
}

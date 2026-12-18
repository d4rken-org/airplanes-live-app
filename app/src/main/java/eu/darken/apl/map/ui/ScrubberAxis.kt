package eu.darken.apl.map.ui

import eu.darken.apl.map.core.ReplayDay
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToLong

/** A label under the history scrubber at [time], epoch ms; [kind] says how it is written. */
internal data class AxisLabel(val time: Long, val kind: Kind) {
    enum class Kind {
        /** The day's start, written as an hour, e.g. "00". */
        DAY_START,

        /** The day's end, e.g. "24". */
        END_OF_DAY,

        /** A whole hour, e.g. "06". */
        HOUR,

        /** A clock time, e.g. "00:31". */
        TIME,

        /** A day's start on the Stats time axis, written as its date, e.g. "Tue 17". */
        DATE,
    }
}

private val AXIS_STEPS_MINUTES = longArrayOf(15, 30, 60, 120, 180, 360)

/**
 * The labels under a scrubber over `[start, end]` of [day]: both ends, and between them the local times that are
 * multiples of a step from midnight, at most about four steps apart. A full day gives 00, 06, 12, 18 and 24;
 * 00:00 to 00:31 gives 00, 00:15, 00:30 and 00:31; 22:10 to 24:00 gives 22:10, 22:30, 23:00, 23:30 and 24.
 */
internal fun scrubberAxis(start: Long, end: Long, day: ReplayDay, zone: ZoneId): List<AxisLabel> {
    val span = (end - start).toDouble()
    val stepMinutes = AXIS_STEPS_MINUTES.firstOrNull { span / (it * 60_000L) <= 4.5 } ?: AXIS_STEPS_MINUTES.last()
    val interiorKind = if (stepMinutes % 60 == 0L) AxisLabel.Kind.HOUR else AxisLabel.Kind.TIME
    val midnight = day.date.atStartOfDay()
    val rules = zone.rules
    // The DAY_START label is midnight, also where a clock change repeats it
    val firstMinutes = if (start == day.start) stepMinutes else 0L
    // A clock change skips local times (no offset) or repeats them (two offsets, each its own tick)
    val interior = (firstMinutes until 24 * 60L step stepMinutes).flatMap { minutes ->
        val local = midnight.plusMinutes(minutes)
        rules.getValidOffsets(local).map { local.toInstant(it).toEpochMilli() }
    }
        .filter { it > start && it < end }
        .sorted()
        .distinct()
        .map { AxisLabel(it, interiorKind) }
    return buildList {
        add(AxisLabel(start, if (start == day.start) AxisLabel.Kind.DAY_START else AxisLabel.Kind.TIME))
        addAll(interior)
        add(AxisLabel(end, if (end == day.end) AxisLabel.Kind.END_OF_DAY else AxisLabel.Kind.TIME))
    }
}

/** A label to place: [anchor] is where its time lies on the axis, [width] what it measures, px. */
internal data class AxisSlot(val anchor: Float, val width: Float, val kind: AxisLabel.Kind)

/**
 * The left edge of each of [slots] that is drawn, null where it is left out; the first slot is the start, the last
 * the end. The start sits at 0 and the end at the right edge; where both don't fit [gap] apart, only one is drawn: the
 * start if only it is a clipped end ([AxisLabel.Kind.TIME]), else the end. The others centre on their anchor and give
 * way to drawn ones.
 *
 * e.g. three labels 30 px wide, gap 4: anchors 0, 50 and 100 in 100 px give 0, 35 and 70; anchors 0, 45 and 90 in
 * 90 px give 0 and 60, the middle one (30 to 60) gives way.
 */
internal fun placeAxisLabels(slots: List<AxisSlot>, available: Float, gap: Float): List<Float?> {
    val lefts = MutableList<Float?>(slots.size) { null }
    if (slots.isEmpty()) return lefts
    if (slots.size == 1) {
        lefts[0] = 0f
        return lefts
    }
    val first = slots.first()
    val last = slots.last()
    val endLeft = (available - last.width).coerceAtLeast(0f)
    when {
        first.width + gap + last.width <= available -> {
            lefts[0] = 0f
            lefts[slots.lastIndex] = endLeft
        }

        first.kind == AxisLabel.Kind.TIME && last.kind != AxisLabel.Kind.TIME -> lefts[0] = 0f
        else -> lefts[slots.lastIndex] = endLeft
    }
    val drawn = slots.indices.mapNotNull { i -> lefts[i]?.let { it to it + slots[i].width } }.toMutableList()
    for (i in 1 until slots.lastIndex) lefts[i] = drawn.placeCentred(slots[i], available, gap)
    return lefts
}

/**
 * [slot]'s left edge centred on its anchor within `[0, available]`, added to the drawn `left to right` ranges; null
 * where it comes closer than [gap] to one of them.
 */
private fun MutableList<Pair<Float, Float>>.placeCentred(slot: AxisSlot, available: Float, gap: Float): Float? {
    val left = (slot.anchor - slot.width / 2f).coerceIn(0f, (available - slot.width).coerceAtLeast(0f))
    val right = left + slot.width
    if (any { (l, r) -> left < r + gap && right + gap > l }) return null
    add(left to right)
    return left
}

private val RANGE_AXIS_STEPS_MINUTES = longArrayOf(5, 10, 15, 30, 60, 120, 180, 360, 720)

/**
 * The shortest step of the Stats time axis at which times [labelWidth] px wide, spacing included, don't touch over
 * [span] ms drawn [width] px wide; the longest step where none does.
 */
internal fun rangeAxisStepMinutes(span: Long, width: Float, labelWidth: Float): Long {
    val ms = span.coerceAtLeast(1)
    return RANGE_AXIS_STEPS_MINUTES.firstOrNull { it * 60_000f / ms * width >= labelWidth }
        ?: RANGE_AXIS_STEPS_MINUTES.last()
}

/**
 * The ticks of the Stats time axis over `[start, end)`: each day's start ([AxisLabel.Kind.DATE]) and the local times
 * at multiples of [stepMinutes] from midnight ([AxisLabel.Kind.TIME]). A clock change skips local times (no tick) or
 * repeats them (a tick each). e.g. 21:10 to 05:00 at 2 h: 22:00 TIME, 00:00 DATE, 02:00 and 04:00 TIME.
 */
internal fun rangeAxis(start: Long, end: Long, zone: ZoneId, stepMinutes: Long): List<AxisLabel> {
    if (end <= start) return emptyList()
    val rules = zone.rules
    val firstDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
    val lastDate = Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
    val labels = generateSequence(firstDate) { it.plusDays(1) }.takeWhile { it <= lastDate }.flatMap { date ->
        // Not always 00:00: a clock change can skip midnight
        val dayStart = AxisLabel(date.atStartOfDay(zone).toInstant().toEpochMilli(), AxisLabel.Kind.DATE)
        val midnight = date.atStartOfDay()
        val times = (0 until 24 * 60L step stepMinutes).asSequence().flatMap { minutes ->
            val local = midnight.plusMinutes(minutes)
            rules.getValidOffsets(local).map { AxisLabel(local.toInstant(it).toEpochMilli(), AxisLabel.Kind.TIME) }
        }
        sequenceOf(dayStart) + times
    }
    return labels
        .filter { it.time in start until end }
        .sortedWith(compareBy({ it.time }, { if (it.kind == AxisLabel.Kind.DATE) 0 else 1 }))
        .distinctBy { it.time }
        .toList()
}

/**
 * The left edge of each of [slots] drawn on the Stats time axis, null where it is left out. Each centres on its
 * anchor within `[0, available]` and gives way to drawn ones closer than [gap]; [AxisLabel.Kind.DATE] ones are drawn
 * first.
 *
 * e.g. two labels 30 px wide, gap 4, in 100 px: a TIME at 40 and a DATE at 60 give null and 45.
 */
internal fun placeRangeAxisLabels(slots: List<AxisSlot>, available: Float, gap: Float): List<Float?> {
    val lefts = MutableList<Float?>(slots.size) { null }
    val drawn = mutableListOf<Pair<Float, Float>>()
    slots.indices.sortedBy { if (slots[it].kind == AxisLabel.Kind.DATE) 0 else 1 }.forEach { i ->
        lefts[i] = drawn.placeCentred(slots[i], available, gap)
    }
    return lefts
}

/**
 * The time at [fraction] of `[start, end)`, null for an empty range. e.g. over 1000 to 1500: 0f is 1000, 0.5f is
 * 1250, 1f is 1499. Rounded in Double: a Float span of 72_000_003 ms would round to 72_000_000 and miss the end.
 */
internal fun scrubberSeekTime(fraction: Float, start: Long, end: Long): Long? {
    if (end <= start || fraction.isNaN()) return null
    val offset = ((end - start) * fraction.coerceIn(0f, 1f).toDouble()).roundToLong()
    return (start + offset).coerceIn(start, end - 1)
}

/**
 * The part of `[from, to]` within `[start, end)`, null where none of it is. A single instant ([from] == [to]) stays
 * where it lies within; a stretch that only touches an edge does not.
 */
internal fun shownPart(from: Long, to: Long, start: Long, end: Long): Pair<Long, Long>? {
    if (from == to) return if (from in start until end) from to to else null
    val lo = maxOf(from, start)
    val hi = minOf(to, end)
    return if (lo < hi) lo to hi else null
}

package eu.darken.apl.map.core

import eu.darken.apl.server.api.HistoryHourStatus

/** What all aircraft of a replay session together show of one local day, and what of it is still missing. */
data class ReplayCoverage(
    /** Where any aircraft has positions, joined where they overlap or touch: ascending start to end pairs, epoch ms. */
    val stretches: List<Pair<Long, Long>>,
    /** Times of single sightings, ascending and without repeats. */
    val sightings: List<Long>,
    /** What of the day is not loaded yet, see [ReplayLoad.notLoaded]. */
    val notLoaded: List<Pair<Long, Long>>,
    /** An hour of the day failed to load, or to load again. */
    val failed: Boolean,
    /**
     * Hours of the day the whole session was not or only partly recorded in, see [ReplaySnapshot.hours]: only
     * [HistoryTimeline.SpanKind.NOT_RECORDED] and [HistoryTimeline.SpanKind.PARTIAL], in drawing order.
     */
    val spans: List<HistoryTimeline.Span> = emptyList(),
) {
    companion object {
        val EMPTY = ReplayCoverage(emptyList(), emptyList(), emptyList(), failed = false)

        fun of(
            timelines: Collection<HistoryTimeline>,
            load: ReplayLoad,
            day: ReplayDay,
            hours: List<HistoryHourStatus> = emptyList(),
        ): ReplayCoverage {
            val days = timelines.map { it.day(day.date) }
            val merged = mutableListOf<LongArray>()
            days.flatMap { it.stretches }.sortedBy { it.start }.forEach { stretch ->
                val last = merged.lastOrNull()
                if (last != null && stretch.start <= last[1]) {
                    last[1] = maxOf(last[1], stretch.end)
                } else {
                    merged.add(longArrayOf(stretch.start, stretch.end))
                }
            }
            val sightings = days.flatMap { d -> d.sightings.map { it.observedAt } }.distinct().sorted()
            var failed = false
            var hour = ReplayLoad.hourOf(day.start)
            while (hour < day.end && !failed) {
                failed = load.state(hour) == ReplayLoad.HourState.FAILED || hour in load.refreshFailed
                hour += ReplayLoad.HOUR_MS
            }
            val spans = hours.mapNotNull { status ->
                val kind = when (status.coverage) {
                    HistoryHourStatus.COVERAGE_NONE -> HistoryTimeline.SpanKind.NOT_RECORDED
                    HistoryHourStatus.COVERAGE_PARTIAL -> HistoryTimeline.SpanKind.PARTIAL
                    else -> return@mapNotNull null
                }
                val start = maxOf(status.hour, day.start, load.from)
                val end = minOf(status.hour + ReplayLoad.HOUR_MS, day.end, load.until)
                if (end > start) HistoryTimeline.Span(start, end, kind) else null
            }.sortedBy { it.kind }
            return ReplayCoverage(
                stretches = merged.map { it[0] to it[1] },
                sightings = sightings,
                notLoaded = load.notLoaded(day.start, day.end),
                failed = failed,
                spans = spans,
            )
        }
    }
}

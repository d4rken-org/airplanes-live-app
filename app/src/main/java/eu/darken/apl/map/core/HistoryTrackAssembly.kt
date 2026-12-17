package eu.darken.apl.map.core

import eu.darken.apl.map.core.AircraftHistoryTracks.Bounds
import eu.darken.apl.map.core.AircraftHistoryTracks.HistoryPoint
import eu.darken.apl.map.core.AircraftHistoryTracks.Segment
import eu.darken.apl.server.api.HistoryRunSpan

/** Joins one aircraft's hour chunks into the track a [HistoryTimeline] lays out. Times are epoch ms. */
object HistoryTrackAssembly {

    enum class Clip {
        /** By aircraft: unclipped, one segment per aircraft-hour. */
        AIRCRAFT,

        /** Inside a location watch: segments break at circle exits, ground contact and long gaps. */
        AREA,
    }

    /**
     * The track of the aircraft [chunks] belong to over the session window `[from, until)`. Only hours [load] has
     * loaded count; a loaded hour without a chunk is one the aircraft was not in. Nothing joins across an hour that
     * is not loaded, so time not loaded never shows as a reception gap.
     *
     * By aircraft, consecutive loaded hours are one segment, bounded by the time they own: its edges reach a
     * loaded hour's edge, its neighbours beyond are never sightings, and [HistoryTimeline] breaks it at gaps over
     * [maxGapMs] as it does a single answer. In an area a segment continues into the next hour's first segment when
     * it ends at or past its hour's end and that one starts before its hour; it is bounded by its own first and
     * last point, within the hours it spans.
     *
     * Like a single answer, it keeps the newest [maxPoints] points and notes where the dropped ones end; null keeps
     * every point.
     */
    fun track(
        from: Long,
        until: Long,
        maxGapMs: Long,
        load: ReplayLoad,
        chunks: Collection<AircraftHourChunk>,
        clip: Clip,
        maxPoints: Int? = AircraftHistoryTracks.MAX_POINTS,
    ): AircraftHistoryTracks.Track {
        val byHour = chunks.associateBy { it.hour }
        val stretches = loadedStretches(from, until, load).map { hours ->
            hours.map { hour -> Owned(hour, byHour[hour], from, until) }
        }
        val segments = stretches.flatMap { owned ->
            when (clip) {
                Clip.AIRCRAFT -> aircraftSegments(owned)
                Clip.AREA -> areaSegments(owned)
            }
        }
        val (kept, omittedUntil) = if (maxPoints == null) segments to null else AircraftHistoryTracks(maxPoints).cap(segments)
        val loaded = stretches.flatten().mapNotNull { it.chunk }
        val newestFirst = loaded.sortedByDescending { it.hour }
        return AircraftHistoryTracks.Track(
            maxGapMs = maxGapMs,
            from = from,
            until = until,
            segments = kept,
            omittedUntil = omittedUntil,
            runs = joinRuns(stretches, from, until),
            hours = loaded.map { it.status },
            registration = newestFirst.firstNotNullOfOrNull { it.registration },
            aircraftType = newestFirst.firstNotNullOfOrNull { it.aircraftType },
            category = newestFirst.firstNotNullOfOrNull { it.category },
        )
    }

    /** An hour of the window with the time it owns, its chunk's when there is one. */
    private class Owned(val hour: Long, val chunk: AircraftHourChunk?, windowFrom: Long, windowUntil: Long) {
        val start: Long = chunk?.from ?: maxOf(hour, windowFrom)
        val end: Long = chunk?.until ?: minOf(hour + ReplayLoad.HOUR_MS, windowUntil)
    }

    /** The window's loaded hours, consecutive ones together. */
    private fun loadedStretches(from: Long, until: Long, load: ReplayLoad): List<List<Long>> {
        val stretches = mutableListOf<List<Long>>()
        var current = mutableListOf<Long>()
        var hour = ReplayLoad.hourOf(from)
        while (hour < until) {
            if (load.state(hour) == ReplayLoad.HourState.LOADED) {
                current.add(hour)
            } else if (current.isNotEmpty()) {
                stretches.add(current)
                current = mutableListOf()
            }
            hour += ReplayLoad.HOUR_MS
        }
        if (current.isNotEmpty()) stretches.add(current)
        return stretches
    }

    private fun aircraftSegments(stretch: List<Owned>): List<Segment> {
        val points = stretch.flatMap { owned -> owned.chunk?.segments.orEmpty().flatten() }
        if (points.isEmpty()) return emptyList()
        return listOf(Segment.bounded(firstPerTime(points), Bounds(stretch.first().start, stretch.last().end)))
    }

    private fun areaSegments(stretch: List<Owned>): List<Segment> {
        val segments = mutableListOf<Segment>()
        var open: MutableList<HistoryPoint>? = null
        var openStart = 0L
        var openEnd = 0L
        var continues = false

        fun close() {
            val points = open?.let { firstPerTime(it) }
            open = null
            if (points.isNullOrEmpty()) return
            val start = maxOf(points.first().observedAt, openStart)
            val end = minOf(points.last().observedAt, openEnd)
            if (start <= end) segments.add(Segment.bounded(points, Bounds(start, end)))
        }

        stretch.forEach { owned ->
            val hourSegments = owned.chunk?.segments.orEmpty().filter { it.isNotEmpty() }
            if (hourSegments.isEmpty()) close()
            hourSegments.forEachIndexed { index, points ->
                val current = open
                if (index == 0 && current != null && continues && points.first().observedAt < owned.start) {
                    current.addAll(points)
                } else {
                    close()
                    open = points.toMutableList()
                    openStart = owned.start
                }
                openEnd = owned.end
                continues = points.last().observedAt >= owned.end
            }
        }
        close()
        return segments
    }

    /** Ascending, of points sharing a time the one whose provenance comes first: an observed point over a neighbour. */
    private fun firstPerTime(points: List<HistoryPoint>): List<HistoryPoint> = points
        .sortedWith(compareBy<HistoryPoint> { it.observedAt }.thenBy { it.provenance.ordinal })
        .distinctBy { it.observedAt }

    /**
     * Each hour's runs, a run ending at its hour's last ms joined with the next hour's run of the same kind and
     * value starting at that hour's first. Clipped into `[from, until)` and ordered by kind, start, value and end,
     * as a single answer's.
     */
    private fun joinRuns(stretches: List<List<Owned>>, from: Long, until: Long): List<HistoryRunSpan> {
        val runs = mutableListOf<HistoryRunSpan>()
        stretches.forEach { stretch ->
            var open = emptyMap<Pair<String, String>, Int>()
            var previousUntil: Long? = null
            stretch.forEach { owned ->
                val chunk = owned.chunk
                if (chunk == null) {
                    open = emptyMap()
                    previousUntil = null
                    return@forEach
                }
                val adjacent = previousUntil == chunk.from
                val nextOpen = mutableMapOf<Pair<String, String>, Int>()
                chunk.runs.sortedBy { it.startAt }.forEach { run ->
                    val key = run.kind to run.value
                    val joined = open[key]?.takeIf { adjacent && run.startAt == chunk.from }
                    val index = if (joined != null) {
                        runs[joined] = runs[joined].copy(lastSeenAt = run.lastSeenAt)
                        joined
                    } else {
                        runs.add(run)
                        runs.lastIndex
                    }
                    if (run.lastSeenAt == chunk.until - 1) nextOpen[key] = index
                }
                open = nextOpen
                previousUntil = chunk.until
            }
        }
        return runs
            .filter { it.startAt < until && it.lastSeenAt >= from }
            .map { it.copy(startAt = it.startAt.coerceIn(from, until - 1), lastSeenAt = it.lastSeenAt.coerceIn(from, until - 1)) }
            .sortedWith(compareBy({ it.kind }, { it.startAt }, { it.value }, { it.lastSeenAt }))
    }
}

package eu.darken.apl.map.ui

import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.LegEvidence
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftSource.Companion.EXTRA_HOURS_BOUND_MS
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayCoverage
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
import eu.darken.apl.map.core.ReplayTail
import eu.darken.apl.map.core.RequestedHours
import eu.darken.apl.map.core.WatchAreaSource
import eu.darken.apl.server.api.HistoryHourStatus
import java.time.LocalDate
import java.time.ZoneId

/**
 * One replay session's [NativeMapViewModel.HistoryView]s. Playback asks for one every step, what only the session's
 * data and day decide is kept until they change. Not thread safe, one per collection.
 */
internal class HistoryViews(
    private val days: List<LocalDate>,
    private val zone: ZoneId,
    /** The session's `[from, until)`, which cuts its oldest and newest day, see [ReplayDay.shown]. */
    private val from: Long,
    private val until: Long,
    private val airborneOnly: Boolean = false,
    /** See [wholeDayOffered]. */
    private val wholeDayOffered: Boolean = false,
) {

    private var tracks: Map<AircraftHex, HistoryTimeline>? = null
    private var load: ReplayLoad? = null
    private var hours: List<HistoryHourStatus>? = null
    private var day: ReplayDay? = null
    private var coverage = ReplayCoverage.EMPTY
    private var reducedDetail = false
    private var detailWindow: ReplayTail.Window? = null
    private var detailWholeDay = false

    // Of [legsTimeline] alone
    private var legsTimeline: HistoryTimeline? = null
    private val legFlights = HashMap<HistoryFlights.LegBounds, HistoryFlights.LegFlight>()
    private var trackHours: Map<Long, HistoryHourStatus> = emptyMap()

    /** The last [RetainedLeg] a list no longer had, never taken up again. */
    private var dropped: RetainedLeg? = null

    /**
     * [fullFlightListed] see [NativeMapViewModel.HistoryView.fullFlightListed], [stats] that Stats was turned on in
     * this replay, [wholeDay] see [MapFrames.Replay.wholeDay], [drawsWholeDay] see [MapFrames.Replay.drawsWholeDay],
     * [legs] the highlighted aircraft's flight list while Stats is on, [retained] the leg a Stats graph seek was made on.
     */
    fun of(
        state: MapFrames.State,
        snapshot: ReplaySnapshot,
        problem: ReplaySource.Problem = ReplaySource.Problem.NONE,
        fullFlightListed: Boolean = false,
        stats: Boolean = false,
        wholeDay: Boolean = false,
        drawsWholeDay: Boolean = wholeDay,
        legs: StatsLegs = StatsLegs.Off,
        retained: RetainedLeg? = null,
    ): NativeMapViewModel.HistoryView {
        val day = ReplayDay.of(state.day, zone)
        // What the others' layers draw, see ReplayOthersLayer
        val window = if (drawsWholeDay) null else ReplayTail.window(state.cursor, day)
        if (snapshot.tracks !== tracks || day != this.day || window != detailWindow || drawsWholeDay != detailWholeDay) {
            val policy = ReplayOthers.policy(snapshot.tracks.values, day.date, window = window)
            reducedDetail = policy.step > 1 || policy.oneColour
            detailWindow = window
            detailWholeDay = drawsWholeDay
        }
        if (snapshot.tracks !== tracks || snapshot.load !== load || snapshot.hours !== hours || day != this.day) {
            tracks = snapshot.tracks
            load = snapshot.load
            hours = snapshot.hours
            this.day = day
            coverage = ReplayCoverage.of(snapshot.tracks.values, snapshot.load, day, snapshot.hours)
        }
        // A day the session covers none of shows whole, never as an empty range
        val shown = day.shown(from, until) ?: ReplayDay.Shown(day.start, day.end)
        val index = days.indexOf(state.day)
        val timeline = snapshot.highlighted
        val aircraftDay = timeline?.day(state.day)
        val view = NativeMapViewModel.HistoryView(
            zone = zone,
            day = day,
            cursor = state.cursor,
            playing = state.playing,
            speed = state.speed,
            canGoBack = index > 0,
            canGoForward = index in 0 until days.lastIndex,
            hex = snapshot.highlight.takeIf { timeline != null },
            timeline = timeline,
            aircraftDay = aircraftDay,
            aircraftSpans = aircraftDay?.spansWith(snapshot.load).orEmpty(),
            callsign = timeline?.callsignAt(state.cursor),
            coverage = coverage,
            buffering = state.buffering,
            aircraftCount = snapshot.tracks.size,
            reducedDetail = reducedDetail,
            retryable = problem.isRetryable,
            airborneOnly = airborneOnly,
            terminal = problem.isTerminal,
            fullFlightListed = fullFlightListed,
            statsOn = stats,
            wholeDay = wholeDay,
            wholeDayOffered = wholeDayOffered,
            shownStart = shown.start,
            shownEnd = shown.end,
        )
        if (!view.stats || timeline == null || aircraftDay == null) return view
        // The list of the aircraft highlighted before, until the loader follows the highlight
        val ownLegs = if (legs is StatsLegs.Ready && !legs.hex.equals(view.hex, ignoreCase = true)) StatsLegs.Loading else legs
        val ready = ownLegs as? StatsLegs.Ready
            ?: return view.copy(statsEmpty = emptyOf(ownLegs), statsListRetryable = listRetryable(ownLegs))
        val leg = retainedLeg(retained, ready, timeline, state.cursor)
            ?: nearestLeg(ready.legs, timeline, shown, state.cursor)
            ?: return view.copy(statsEmpty = StatsEmpty.NO_FLIGHT)
        val flight = legFlight(timeline, leg)
        val held = snapshot.requested?.held == true ||
            (problem != ReplaySource.Problem.NONE && problem != ReplaySource.Problem.OUT_OF_RANGE)
        val requested = snapshot.requested?.takeIf { it.hex == view.hex }
        fun loaded(hour: Long) = hour in trackHours ||
            requested?.states?.get(hour) == RequestedHours.State.LOADED ||
            snapshot.load.state(hour) == ReplayLoad.HourState.LOADED

        val rangeHours = hoursOver(flight.rangeStart, flight.rangeEnd).filter(::inSession)
        fun failed(hour: Long) = requested?.states?.get(hour) == RequestedHours.State.FAILED ||
            snapshot.load.state(hour) == ReplayLoad.HourState.FAILED
        val notLoaded = rangeHours.filterNot(::loaded).map { hour ->
            HistoryTimeline.Span(
                maxOf(hour, flight.rangeStart),
                minOf(hour + ReplayLoad.HOUR_MS, flight.rangeEnd),
                HistoryTimeline.SpanKind.NOT_LOADED,
            )
        }
        return view.copy(
            statsFlight = StatsFlight(
                leg = leg,
                revision = ready.revision,
                flight = flight,
                cursorInRange = state.cursor in flight.rangeStart until flight.rangeEnd,
            ),
            statsTakeOff = when {
                leg.censoredStart -> StatsEnd.NotKept
                leg.departure.evidence == LegEvidence.OBSERVED -> StatsEnd.Seen(leg.departure.at)
                else -> StatsEnd.NotSeen
            },
            statsLanding = when {
                leg.ongoing -> StatsEnd.InFlight
                else -> leg.arrival?.takeIf { it.evidence == LegEvidence.OBSERVED }?.let { StatsEnd.Seen(it.at) } ?: StatsEnd.NotSeen
            },
            statsGraph = graphOf(leg, flight, day, held, ::loaded, ::failed),
            // Also the padding's hours, which the graph's verification doesn't go by
            statsRangeRetryable = rangeHours.any { inBound(it, day) && !loaded(it) && failed(it) },
            statsSpans = (timeline.spans(flight.rangeStart, flight.rangeEnd) + notLoaded).sortedBy { it.kind },
            statsHours = rangeHours.filterTo(HashSet()) { !inDay(it, day) && inBound(it, day) },
        )
    }

    /**
     * [retained]'s leg in [ready] while [cursor] is in its graph range. Dropped for good once [ready] lacks it, a later
     * list that has it again doesn't bring it back.
     */
    private fun retainedLeg(retained: RetainedLeg?, ready: StatsLegs.Ready, timeline: HistoryTimeline, cursor: Long): FlightLeg? {
        if (retained == null || retained === dropped || !retained.hex.equals(ready.hex, ignoreCase = true)) return null
        val leg = ready.legs.firstOrNull { it.firstAt == retained.firstAt && it.lastAt == retained.lastAt }
        if (leg == null) {
            dropped = retained
            return null
        }
        val flight = legFlight(timeline, leg)
        return leg.takeIf { cursor in flight.rangeStart until flight.rangeEnd }
    }

    /**
     * Of [legs] whose `[firstAt, drawnEnd]` meets [shown], the one nearest [cursor], the earlier of two as near. A
     * cursor inside a leg is nearer to it than to any other.
     */
    private fun nearestLeg(legs: List<FlightLeg>, timeline: HistoryTimeline, shown: ReplayDay.Shown, cursor: Long): FlightLeg? {
        fun drawnEnd(leg: FlightLeg) = if (leg.ongoing) legFlight(timeline, leg).drawnEnd else leg.lastAt
        return legs
            .filter { it.firstAt < shown.end && drawnEnd(it) >= shown.start }
            .minByOrNull { leg ->
                val end = drawnEnd(leg)
                when {
                    cursor < leg.firstAt -> leg.firstAt - cursor
                    cursor > end -> cursor - end
                    else -> 0L
                }
            }
    }

    private fun legFlight(timeline: HistoryTimeline, leg: FlightLeg): HistoryFlights.LegFlight {
        if (timeline !== legsTimeline) {
            legsTimeline = timeline
            legFlights.clear()
            trackHours = timeline.track.hours.associateBy { it.hour }
        }
        val bounds = HistoryFlights.LegBounds(leg.firstAt, leg.lastAt, leg.pointCount, leg.ongoing)
        return legFlights.getOrPut(bounds) { HistoryFlights.legFlight(timeline, bounds, from, until) }
    }

    /**
     * Whether the loaded positions can bear out [leg]: each of its hours in the session [loaded] for the aircraft,
     * and compared only when each has a chunk in [trackHours]. [held] when a problem holds all loading.
     */
    private fun graphOf(
        leg: FlightLeg,
        flight: HistoryFlights.LegFlight,
        day: ReplayDay,
        held: Boolean,
        loaded: (Long) -> Boolean,
        failed: (Long) -> Boolean,
    ): StatsGraph {
        val memberHours = hoursOver(leg.firstAt, leg.lastAt + 1).filter(::inSession)
        var loading = false
        var missing = false
        var retryable = false
        memberHours.filterNot(loaded).forEach { hour ->
            when {
                !inBound(hour, day) -> missing = true
                failed(hour) -> {
                    missing = true
                    retryable = true
                }

                held -> missing = true
                else -> loading = true
            }
        }
        if (missing) return StatsGraph.NotLoaded(retryable)
        if (loading) return StatsGraph.Loading
        // An hour covered without a chunk has no points to compare
        val chunks = memberHours.map { trackHours[it] ?: return StatsGraph.NotVerifiable }
        val settled = !leg.ongoing && !leg.provisional && leg.lastAt < until && leg.firstAt >= from && !flight.capped &&
            chunks.all { it.isFinal }
        return when {
            !settled -> StatsGraph.NotVerifiable
            flight.memberCount == leg.pointCount && flight.firstMemberAt == leg.firstAt && flight.lastMemberAt == leg.lastAt ->
                StatsGraph.Complete

            else -> StatsGraph.Mismatch
        }
    }

    private fun inSession(hour: Long) = hour + ReplayLoad.HOUR_MS > from && hour < until

    companion object {
        /**
         * Whether a session over [source] offers Whole day: an area replay, or several aircraft. Fixed for the session,
         * whatever has loaded or is highlighted.
         */
        internal fun wholeDayOffered(source: ReplaySource?): Boolean =
            source is WatchAreaSource || ((source as? AircraftSource)?.hexes?.size ?: 0) > 1

        private fun inDay(hour: Long, day: ReplayDay) = hour + ReplayLoad.HOUR_MS > day.start && hour < day.end

        private fun inBound(hour: Long, day: ReplayDay) =
            hour >= day.start - EXTRA_HOURS_BOUND_MS && hour < day.end + EXTRA_HOURS_BOUND_MS

        /** The UTC hours overlapping `[start, end)`. */
        private fun hoursOver(start: Long, end: Long): List<Long> =
            generateSequence(ReplayLoad.hourOf(start)) { it + ReplayLoad.HOUR_MS }.takeWhile { it < end }.toList()

        private fun emptyOf(legs: StatsLegs): StatsEmpty = when (legs) {
            StatsLegs.Off, StatsLegs.Loading -> StatsEmpty.LOADING
            StatsLegs.NotListed, StatsLegs.NotReady -> StatsEmpty.NOT_READY
            is StatsLegs.Failed -> StatsEmpty.FAILED
            StatsLegs.AllowanceExhausted -> StatsEmpty.ALLOWANCE
            StatsLegs.NotEntitled -> StatsEmpty.NOT_ENTITLED
            is StatsLegs.Ready -> StatsEmpty.NO_FLIGHT
        }

        private fun listRetryable(legs: StatsLegs): Boolean = when (legs) {
            StatsLegs.NotReady, StatsLegs.NotListed, StatsLegs.AllowanceExhausted, StatsLegs.NotEntitled -> true
            is StatsLegs.Failed -> legs.retryable
            else -> false
        }
    }
}

/**
 * The leg of [hex] a Stats graph seek was made on, by its ends: nothing else identifies a leg across lists. By identity,
 * each one its own: once a list lacks it, [HistoryViews] drops it for good.
 */
internal class RetainedLeg(val hex: AircraftHex, val firstAt: Long, val lastAt: Long) {
    override fun toString() = "RetainedLeg($hex, $firstAt, $lastAt)"
}

/** The leg Stats shows, from the flight list of [revision], its [flight] drawn over `[rangeStart, rangeEnd)`. */
internal data class StatsFlight(
    val leg: FlightLeg,
    val revision: String,
    val flight: HistoryFlights.LegFlight,
    val cursorInRange: Boolean,
) {
    val rangeStart: Long get() = flight.rangeStart
    val rangeEnd: Long get() = flight.rangeEnd
}

/** How a flight's take-off or landing shows while Stats is on, by the leg's evidence alone. */
internal sealed interface StatsEnd {
    data class Seen(val time: Long) : StatsEnd

    data object NotSeen : StatsEnd

    /** The server keeps no earlier history, the flight may have started before it. */
    data object NotKept : StatsEnd

    /** An ongoing flight has not landed. */
    data object InFlight : StatsEnd
}

/** Whether the positions loaded for a leg bear out its figures. */
internal sealed interface StatsGraph {
    /** An hour of the leg is on its way. */
    data object Loading : StatsGraph

    /** An hour of the leg failed, waits for a problem to clear or lies too far from the day; [retryable] by Retry. */
    data class NotLoaded(val retryable: Boolean) : StatsGraph

    /** All of it loaded, but the leg or its positions may still change, or start or end outside what is kept. */
    data object NotVerifiable : StatsGraph

    /** The loaded positions are the leg's points, one for one. */
    data object Complete : StatsGraph

    /** All of it loaded and settled, and the positions aren't the leg's points: history changed or the list is behind. */
    data object Mismatch : StatsGraph
}

/** Why Stats shows no flight. */
internal enum class StatsEmpty {
    LOADING,

    /** Also where the server doesn't list flights. */
    NOT_READY,
    FAILED,
    ALLOWANCE,
    NOT_ENTITLED,
    NO_FLIGHT,
}

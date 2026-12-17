package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.AircraftSource
import eu.darken.apl.map.core.AircraftSource.Companion.EXTRA_HOURS_BOUND_MS
import eu.darken.apl.map.core.HistoryFlights
import eu.darken.apl.map.core.HistoryFlights.FlightEnd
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

    /**
     * [fullFlightListed] see [NativeMapViewModel.HistoryView.fullFlightListed], [stats] that Stats was turned on in
     * this replay, [wholeDay] see [MapFrames.Replay.wholeDay], [drawsWholeDay] see [MapFrames.Replay.drawsWholeDay].
     */
    fun of(
        state: MapFrames.State,
        snapshot: ReplaySnapshot,
        problem: ReplaySource.Problem = ReplaySource.Problem.NONE,
        fullFlightListed: Boolean = false,
        stats: Boolean = false,
        wholeDay: Boolean = false,
        drawsWholeDay: Boolean = wholeDay,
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
        val held = snapshot.requested?.held == true ||
            (problem != ReplaySource.Problem.NONE && problem != ReplaySource.Problem.OUT_OF_RANGE)
        val boundary = boundaryHours(day, from, until)
        val requested = snapshot.requested?.takeIf { it.hex == view.hex }
        val at = timeline.flights.around(shown.start, shown.end, state.cursor)
            ?: return view.copy(
                statsEmpty = statsEmpty(day, snapshot.load, held, boundary, requested),
                statsHours = boundary,
                statsBoundaryFailed = boundary.any { requested?.states?.get(it) == RequestedHours.State.FAILED },
            )
        fun status(end: FlightEnd) = statsEnd(end, day, snapshot.load, requested, held)
        return view.copy(
            statsFlight = at,
            statsTakeOff = status(at.flight.takeOff),
            statsLanding = status(at.flight.landing),
            statsHours = boundary + statsHours(at, day, snapshot.load),
        )
    }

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

        /**
         * The hour before [day] and the one after it, those within the session's `[from, until)`. Loaded with the day,
         * a flight cut at either midnight has the evidence beyond it to be found at all, see [HistoryFlights].
         */
        internal fun boundaryHours(day: ReplayDay, from: Long, until: Long): Set<Long> =
            listOf(ReplayLoad.hourOf(day.start) - ReplayLoad.HOUR_MS, ReplayLoad.hourOf(day.end - 1) + ReplayLoad.HOUR_MS)
                .filterTo(HashSet()) { it + ReplayLoad.HOUR_MS > from && it < until }

        /**
         * Of [at]'s cut hours, those outside the shown day and within [EXTRA_HOURS_BOUND_MS] of it. Only while the
         * cursor is at the flight or the whole day is loaded: until then a nearer flight may still turn up.
         */
        internal fun statsHours(at: HistoryFlights.FlightAt, day: ReplayDay, load: ReplayLoad): Set<Long> {
            val hours = at.flight.cutHours.filterTo(HashSet()) { !inDay(it, day) && inBound(it, day) }
            if (hours.isEmpty()) return emptySet()
            val settled = at.cursorInRange || load.firstNotLoaded(day.start, day.end) == null
            return if (settled) hours else emptySet()
        }

        /**
         * Without a flight on [day]: loading while one of its hours still may, not loaded where one failed or [held]
         * stops the rest, no flight once all of them loaded. Likewise for the [boundary] hours, as [requested] for the
         * highlighted aircraft has them; one [load] has as loaded counts without a request, e.g. in a session handed
         * all its hours.
         */
        internal fun statsEmpty(
            day: ReplayDay,
            load: ReplayLoad,
            held: Boolean,
            boundary: Set<Long>,
            requested: RequestedHours?,
        ): StatsEmpty {
            val loading = if (held) StatsEmpty.NOT_LOADED else StatsEmpty.LOADING
            var failed = false
            var hour = ReplayLoad.hourOf(day.start)
            while (hour < day.end) {
                when (load.state(hour)) {
                    ReplayLoad.HourState.LOADING, ReplayLoad.HourState.UNKNOWN -> return loading
                    ReplayLoad.HourState.FAILED -> failed = true
                    ReplayLoad.HourState.LOADED -> Unit
                }
                hour += ReplayLoad.HOUR_MS
            }
            val beyond = boundary.map { boundaryHour ->
                requested?.states?.get(boundaryHour)
                    ?: RequestedHours.State.LOADED.takeIf { load.state(boundaryHour) == ReplayLoad.HourState.LOADED }
            }
            return when {
                failed || RequestedHours.State.FAILED in beyond -> StatsEmpty.NOT_LOADED
                beyond.any { it != RequestedHours.State.LOADED } -> loading
                else -> StatsEmpty.NO_FLIGHT
            }
        }

        /** [requested] only when it is for the highlighted aircraft; [held] when a problem holds all loading. */
        private fun statsEnd(end: FlightEnd, day: ReplayDay, load: ReplayLoad, requested: RequestedHours?, held: Boolean): StatsEnd {
            val loading = if (held) StatsEnd.NotLoaded(retryable = false) else StatsEnd.Loading
            return when (end) {
                is FlightEnd.Seen -> StatsEnd.Seen(end.time)
                FlightEnd.NotSeen -> StatsEnd.NotSeen
                FlightEnd.Capped -> StatsEnd.NotLoaded(retryable = false)
                is FlightEnd.Cut -> when {
                    inDay(end.hour, day) -> when (load.state(end.hour)) {
                        ReplayLoad.HourState.FAILED -> StatsEnd.NotLoaded(retryable = true)
                        else -> loading
                    }

                    !inBound(end.hour, day) -> StatsEnd.NotLoaded(retryable = false)
                    else -> when (requested?.states?.get(end.hour)) {
                        // The hour came without the rest of the flight
                        RequestedHours.State.LOADED -> StatsEnd.NotSeen
                        RequestedHours.State.FAILED -> StatsEnd.NotLoaded(retryable = true)
                        // Asked for, or not yet: see statsHours
                        RequestedHours.State.LOADING, null -> loading
                    }
                }
            }
        }
    }
}

/** How a flight's take-off or landing shows while Stats is on. */
internal sealed interface StatsEnd {
    data class Seen(val time: Long) : StatsEnd

    /** On its way; the figures that need both ends wait for it. */
    data object Loading : StatsEnd

    /** [retryable]: the Retry control may load it. */
    data class NotLoaded(val retryable: Boolean) : StatsEnd

    data object NotSeen : StatsEnd
}

/** Why Stats shows no flight. */
internal enum class StatsEmpty { LOADING, NOT_LOADED, NO_FLIGHT }

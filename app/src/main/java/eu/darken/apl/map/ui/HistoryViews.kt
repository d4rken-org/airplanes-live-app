package eu.darken.apl.map.ui

import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.map.core.HistoryTimeline
import eu.darken.apl.map.core.MapFrames
import eu.darken.apl.map.core.ReplayCoverage
import eu.darken.apl.map.core.ReplayDay
import eu.darken.apl.map.core.ReplayLoad
import eu.darken.apl.map.core.ReplayOthers
import eu.darken.apl.map.core.ReplaySnapshot
import eu.darken.apl.map.core.ReplaySource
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
    private val airborneOnly: Boolean = false,
) {

    private var tracks: Map<AircraftHex, HistoryTimeline>? = null
    private var load: ReplayLoad? = null
    private var hours: List<HistoryHourStatus>? = null
    private var day: ReplayDay? = null
    private var coverage = ReplayCoverage.EMPTY
    private var reducedDetail = false

    /** [fullFlightListed] see [NativeMapViewModel.HistoryView.fullFlightListed]. */
    fun of(
        state: MapFrames.State,
        snapshot: ReplaySnapshot,
        problem: ReplaySource.Problem = ReplaySource.Problem.NONE,
        fullFlightListed: Boolean = false,
    ): NativeMapViewModel.HistoryView {
        val day = ReplayDay.of(state.day, zone)
        if (snapshot.tracks !== tracks || snapshot.load !== load || snapshot.hours !== hours || day != this.day) {
            if (snapshot.tracks !== tracks || day != this.day) {
                reducedDetail = ReplayOthers.step(snapshot.tracks.values, day.date) > 1
            }
            tracks = snapshot.tracks
            load = snapshot.load
            hours = snapshot.hours
            this.day = day
            coverage = ReplayCoverage.of(snapshot.tracks.values, snapshot.load, day, snapshot.hours)
        }
        val index = days.indexOf(state.day)
        val timeline = snapshot.highlighted
        val aircraftDay = timeline?.day(state.day)
        return NativeMapViewModel.HistoryView(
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
        )
    }
}

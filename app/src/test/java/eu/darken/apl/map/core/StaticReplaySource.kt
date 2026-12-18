package eu.darken.apl.map.core

import eu.darken.apl.main.core.aircraft.AircraftHex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A [ReplaySource] that loads nothing: a session published with it shows what it was published with. */
class StaticReplaySource(
    private val snapshot: ReplaySnapshot = ReplaySnapshot(emptyMap(), ReplayLoad(0, 0), highlight = null, version = 0),
) : ReplaySource {

    override val problem: StateFlow<ReplaySource.Problem> = MutableStateFlow(ReplaySource.Problem.NONE)

    override fun retry() {}

    override fun snapshot(highlight: AircraftHex?): ReplaySnapshot = snapshot.copy(highlight = highlight)

    override suspend fun run(frames: MapFrames, replay: MapFrames.Replay) {}
}

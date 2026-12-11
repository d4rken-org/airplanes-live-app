package eu.darken.apl.map.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.flight.PredictedPath
import eu.darken.apl.common.flight.PredictedPathRepo
import eu.darken.apl.common.flight.PredictedPathResult
import eu.darken.apl.main.core.aircraft.AircraftHex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

/** [callsign] is trimmed and uppercased. */
internal data class PredictedPathKey(val hex: AircraftHex, val callsign: String)

/** The server's path for [key], null while none is known. */
internal data class ServerPathState(val key: PredictedPathKey?, val path: PredictedPath?)

/**
 * Asks for [key]'s path while [allowed], again once an answer is [PredictedPathRepo.ANSWER_TTL_MS] old, and at the
 * retry time when the server couldn't answer. A change of either input starts over with no path, so another
 * aircraft's path never shows for the new key.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun predictedPathRequests(
    key: Flow<PredictedPathKey?>,
    allowed: Flow<Boolean>,
    fetch: suspend (AircraftHex, String) -> PredictedPathResult,
    clock: MonotonicClock,
): Flow<ServerPathState> = combine(key, allowed) { k, a -> k to a }
    .distinctUntilChanged()
    .transformLatest { (current, isAllowed) ->
        emit(ServerPathState(current, null))
        if (current == null || !isAllowed) return@transformLatest
        while (true) {
            val askAgainAt = when (val result = fetch(current.hex, current.callsign)) {
                is PredictedPathResult.Found -> {
                    emit(ServerPathState(current, result.path))
                    result.fetchedAtElapsed + PredictedPathRepo.ANSWER_TTL_MS
                }

                is PredictedPathResult.None -> {
                    emit(ServerPathState(current, null))
                    // Not the server's answer, asking again gives the same until an input changes
                    val fetchedAt = result.fetchedAtElapsed ?: return@transformLatest
                    fetchedAt + PredictedPathRepo.ANSWER_TTL_MS
                }

                // An earlier path for this key stays until the server answers again
                is PredictedPathResult.Unavailable -> result.retryAtElapsed
            }
            delay((askAgainAt - clock.elapsed()).coerceAtLeast(0L))
        }
    }
    .distinctUntilChanged()

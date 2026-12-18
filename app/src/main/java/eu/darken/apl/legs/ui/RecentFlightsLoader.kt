package eu.darken.apl.legs.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegCountResult
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The flights of [hex] for its sheet's Recent flights section or the All flights screen, the newest [limit] of them,
 * all when null. Asks only while [visible]: Pro for the list, Free for the count, decided again whenever [access]
 * changes. Every becoming visible asks again; the repo reuses young answers. Without either operation the state is
 * [RecentFlightsUiState.Hidden] and nothing is asked.
 */
class RecentFlightsLoader(
    scope: CoroutineScope,
    hex: Flow<AircraftHex?>,
    private val visible: Flow<Boolean>,
    private val repo: FlightLegsRepo,
    private val access: Flow<AccessState?>,
    private val clock: MonotonicClock,
    private val limit: Int? = SHOWN_FLIGHTS,
) {

    private val retries = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<RecentFlightsUiState> = hex
        .distinctUntilChanged()
        .flatMapLatest { if (it == null) flowOf(RecentFlightsUiState.Hidden) else Session(it).states() }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(), RecentFlightsUiState.Hidden)

    /** Asks again while visible; a hold the repo still has answers at once. */
    fun retry() {
        retries.update { it + 1 }
    }

    private enum class Path { NONE, LIST, COUNT }

    private fun pathOf(access: AccessState?): Path = when {
        access == null || !access.hasHistoryLegs -> Path.NONE
        access.offersHistoryLegs -> Path.LIST
        access.offersHistoryLegCount -> Path.COUNT
        else -> Path.NONE
    }

    /** One aircraft's section, dropped with everything it learned when the hex changes. */
    private inner class Session(private val hex: AircraftHex) {
        private val out = MutableStateFlow<RecentFlightsUiState>(RecentFlightsUiState.Hidden)
        private var path: Path? = null
        private var handledRetry = retries.value

        /** Not-ready answers in a row on this [path]. */
        private val notReady = NotReadyRetries(clock)

        fun states(): Flow<RecentFlightsUiState> = flow {
            coroutineScope {
                launch { drive() }
                emitAll(out)
            }
        }

        private suspend fun drive() {
            combine(
                visible.distinctUntilChanged(),
                access.map { pathOf(it) }.distinctUntilChanged(),
                retries,
            ) { shown, wanted, retry -> Triple(shown, wanted, retry) }
                .collectLatest { (shown, newPath, retry) ->
                    val retried = retry != handledRetry
                    handledRetry = retry
                    if (newPath != path) {
                        path = newPath
                        notReady.reset()
                        out.value = if (newPath == Path.LIST) RecentFlightsUiState.Loading else RecentFlightsUiState.Hidden
                    }
                    if (!shown) return@collectLatest
                    when (newPath) {
                        Path.NONE -> Unit
                        Path.LIST -> loadList(retried)
                        Path.COUNT -> loadCount()
                    }
                }
        }

        private suspend fun loadList(retried: Boolean) = coroutineScope {
            val cached = repo.cachedLegs(hex).first()
            when {
                cached != null -> out.value = cached.toUiState(hex, limit)
                retried -> out.value = RecentFlightsUiState.Loading
            }
            // A refusal hides the rows; an eviction alone (null from cachedLegs) doesn't
            val cachedRows = launch {
                combine(repo.cachedLegs(hex), repo.listRefused(hex)) { ready, refused ->
                    if (refused) RecentFlightsUiState.Hidden else ready?.toUiState(hex, limit)
                }.filterNotNull().collect { out.value = it }
            }

            var result = repo.legs(hex)
            while (true) {
                when {
                    // Rows of an earlier answer don't stay for a tier that may not see them
                    result == LegsResult.NotEntitled || result == LegsResult.NotOffered -> {
                        cachedRows.cancel()
                        out.value = RecentFlightsUiState.Hidden
                        break
                    }

                    // Unknown: a list once shown stays while it is asked again
                    result == LegsResult.NotReady -> if (!out.value.isList) out.value = RecentFlightsUiState.NotReady

                    // A list once shown stays rather than giving way to a later error
                    result !is LegsResult.Ready && out.value.isList -> break

                    else -> {
                        if (result is LegsResult.Ready) notReady.reset()
                        out.value = result.toUiState(hex, limit)
                    }
                }
                if (result != LegsResult.NotReady || !notReady.await()) break
                result = repo.legs(hex)
            }
        }

        private suspend fun loadCount() {
            var result = repo.count(hex)
            while (true) {
                out.value = when (result) {
                    is LegCountResult.Ready -> {
                        notReady.reset()
                        if (result.endedFlights > 0) RecentFlightsUiState.Locked(result.endedFlights) else RecentFlightsUiState.Hidden
                    }

                    else -> RecentFlightsUiState.Hidden
                }
                if (result != LegCountResult.NotReady || !notReady.await()) break
                result = repo.count(hex)
            }
        }
    }

    private val RecentFlightsUiState.isList: Boolean
        get() = this is RecentFlightsUiState.Flights || this == RecentFlightsUiState.Empty

    class Factory @Inject constructor(
        private val repo: FlightLegsRepo,
        private val accessRepo: AccessRepo,
        private val clock: MonotonicClock,
    ) {
        fun create(
            scope: CoroutineScope,
            hex: Flow<AircraftHex?>,
            visible: Flow<Boolean>,
            limit: Int? = SHOWN_FLIGHTS,
        ) = RecentFlightsLoader(scope, hex, visible, repo, accessRepo.state, clock, limit)
    }

    companion object {
        const val SHOWN_FLIGHTS = 3

        /** How long a not-ready aircraft is asked again, from its first not-ready answer. */
        const val NOT_READY_RETRY_MS = 10 * 60_000L
    }
}

/** Spaces the asks after not-ready answers in a row; [reset] once another answer ends the row. */
internal class NotReadyRetries(private val clock: MonotonicClock) {
    /** [MonotonicClock] reading of the first not-ready answer in a row. */
    private var since: Long? = null

    fun reset() {
        since = null
    }

    /** Waits for the next try, false once not-ready answers kept coming for [RecentFlightsLoader.NOT_READY_RETRY_MS]. */
    suspend fun await(): Boolean {
        val now = clock.elapsed()
        val first = since ?: now.also { since = it }
        if (now - first >= RecentFlightsLoader.NOT_READY_RETRY_MS) return false
        delay(FlightLegsRepo.NOT_READY_WAIT_MS)
        return true
    }
}

/** An ongoing flight first, then newest first by [FlightLeg.firstAt]. */
internal fun List<FlightLeg>.newestFirst(): List<FlightLeg> =
    sortedWith(compareByDescending<FlightLeg> { it.ongoing }.thenByDescending { it.firstAt })

private fun LegsResult.toUiState(hex: AircraftHex, limit: Int?): RecentFlightsUiState = when (this) {
    LegsResult.NotOffered, LegsResult.NotEntitled -> RecentFlightsUiState.Hidden
    LegsResult.AllowanceExhausted -> RecentFlightsUiState.AllowanceExhausted
    LegsResult.NotReady -> RecentFlightsUiState.NotReady
    is LegsResult.Failed -> RecentFlightsUiState.Failed(retryable = retryAtElapsed != null)
    is LegsResult.Ready -> if (legs.isEmpty()) {
        RecentFlightsUiState.Empty
    } else {
        val newest = legs.newestFirst()
        RecentFlightsUiState.Flights(
            hex = hex,
            legs = if (limit == null) newest else newest.take(limit),
            revision = revision,
            hasMore = limit != null && legs.size > limit,
        )
    }
}

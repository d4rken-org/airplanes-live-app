package eu.darken.apl.map.ui

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.legs.core.FlightLeg
import eu.darken.apl.legs.core.FlightLegsRepo
import eu.darken.apl.legs.core.LegsResult
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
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

/** History stats of [hex] in the replay [session]; keys with different session objects differ, also equal ones. */
class StatsLegsKey(val session: Any, val hex: AircraftHex) {
    override fun equals(other: Any?): Boolean = other is StatsLegsKey && other.session === session && other.hex == hex

    override fun hashCode(): Int = 31 * System.identityHashCode(session) + hex.hashCode()

    override fun toString(): String = "StatsLegsKey(${System.identityHashCode(session)}, $hex)"
}

/** The server's flight list for the history stats' aircraft. */
sealed interface StatsLegs {
    /** Stats are off or nothing is highlighted. */
    data object Off : StatsLegs

    data object Loading : StatsLegs

    /** The server doesn't list the flight list; nothing was asked. */
    data object NotListed : StatsLegs

    /** The server can't tell yet; unknown, not zero flights. */
    data object NotReady : StatsLegs

    data class Failed(val retryable: Boolean) : StatsLegs

    data object AllowanceExhausted : StatsLegs

    data object NotEntitled : StatsLegs

    /** [hex]'s list; [legs] is empty when the aircraft didn't fly since [cutoff]. */
    data class Ready(val hex: AircraftHex, val revision: String, val cutoff: Long, val legs: List<FlightLeg>) : StatsLegs
}

/**
 * The flight list of [key]'s aircraft. A ready list is asked once per replay session and aircraft and remembered
 * for that session, until the tier can't see it anymore or [shown] moves on to another replay. Without the list in
 * [access], nothing is asked.
 */
class StatsLegsLoader(
    private val scope: CoroutineScope,
    key: Flow<StatsLegsKey?>,
    private val repo: FlightLegsRepo,
    private val access: Flow<AccessState?>,
    private val clock: MonotonicClock,
    private val refreshAccess: suspend () -> Unit,
    /** The shown replay session, null while none is. */
    shown: Flow<Any?> = emptyFlow(),
    /** Whether the screen shows the stats; a list not ready or failed is asked again only while it does. */
    private val visible: Flow<Boolean> = flowOf(true),
) {

    private val retries = MutableStateFlow(0)

    private val lock = Any()
    private var memorySession: Any? = null
    private val memory = mutableMapOf<AircraftHex, LegsResult.Ready>()

    /** Of [memorySession], in the loader's [scope], so a key leaving and coming back joins the request it started. */
    private val fetches = mutableMapOf<AircraftHex, Deferred<Result<LegsResult>>>()

    init {
        // Also while stats are off, so a tier that lost the list and got it back asks again
        scope.launch { access.collect { if (pathOf(it) != Path.LIST) forgetAll() } }
        scope.launch {
            shown.collect { session ->
                synchronized(lock) { if (session !== memorySession) releaseLocked(null) }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<StatsLegs> = key
        .distinctUntilChanged()
        .flatMapLatest { if (it == null) flowOf(StatsLegs.Off) else Session(it).states() }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, StatsLegs.Off)

    /** Asks again for the current key; without the list listed or the tier entitled to it, refreshes the access state instead. */
    fun retry() {
        retries.update { it + 1 }
    }

    private enum class Path { NOT_LISTED, NOT_ENTITLED, LIST }

    private fun pathOf(access: AccessState?): Path = when {
        access == null || !access.hasHistoryLegs -> Path.NOT_LISTED
        !access.offersHistoryLegs -> Path.NOT_ENTITLED
        else -> Path.LIST
    }

    private fun recall(key: StatsLegsKey): LegsResult.Ready? = synchronized(lock) {
        if (memorySession === key.session) memory[key.hex] else null
    }

    private fun remember(key: StatsLegsKey, ready: LegsResult.Ready) {
        synchronized(lock) {
            if (memorySession === key.session) memory[key.hex] = ready
        }
    }

    private fun forget(key: StatsLegsKey) {
        synchronized(lock) {
            if (memorySession === key.session) memory.remove(key.hex)
        }
    }

    private fun forgetAll() {
        synchronized(lock) { memory.clear() }
    }

    /** Under [lock]: what was kept for [memorySession] goes, [session] is kept for from now on. */
    private fun releaseLocked(session: Any?) {
        memorySession = session
        memory.clear()
        fetches.values.forEach { it.cancel() }
        fetches.clear()
    }

    /**
     * [key]'s request in flight, started unless there is one. Null when [key]'s replay session isn't the one kept for,
     * see [releaseLocked].
     */
    private fun fetch(key: StatsLegsKey): Deferred<Result<LegsResult>>? = synchronized(lock) {
        if (memorySession !== key.session) return null
        fetches[key.hex]?.takeIf { !it.isCompleted }?.let { return it }
        val fetch = scope.async {
            try {
                Result.success(repo.legs(key.hex).also { if (it is LegsResult.Ready) remember(key, it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Thrown to the asking session, not to the loader's scope
                Result.failure(e)
            }
        }
        fetches[key.hex] = fetch
        fetch.invokeOnCompletion { synchronized(lock) { if (fetches[key.hex] === fetch) fetches.remove(key.hex) } }
        fetch
    }

    /** [key]'s request in flight, without starting one. */
    private fun inFlight(key: StatsLegsKey): Deferred<Result<LegsResult>>? = synchronized(lock) {
        if (memorySession !== key.session) null else fetches[key.hex]?.takeIf { !it.isCompleted }
    }

    private suspend fun legs(key: StatsLegsKey): LegsResult = fetch(key)?.await()?.getOrThrow() ?: repo.legs(key.hex)

    /** One key's stats; only the memory outlives it, within its replay session. */
    private inner class Session(private val key: StatsLegsKey) {
        private val hex = key.hex
        private val out = MutableStateFlow<StatsLegs>(StatsLegs.Loading)
        private var handledRetry = retries.value

        init {
            synchronized(lock) {
                if (memorySession !== key.session) releaseLocked(key.session)
            }
        }

        fun states(): Flow<StatsLegs> = flow {
            coroutineScope {
                launch { drive() }
                emitAll(out)
            }
        }

        private suspend fun drive() {
            combine(access.map { pathOf(it) }.distinctUntilChanged(), retries) { newPath, retry -> newPath to retry }
                .collectLatest { (newPath, retry) ->
                    val retried = retry != handledRetry
                    handledRetry = retry
                    when (newPath) {
                        Path.NOT_LISTED -> {
                            forgetAll()
                            out.value = StatsLegs.NotListed
                            if (retried) refreshAccessLater()
                        }

                        Path.NOT_ENTITLED -> {
                            forgetAll()
                            out.value = StatsLegs.NotEntitled
                            if (retried) refreshAccessLater()
                        }

                        Path.LIST -> load(retried)
                    }
                }
        }

        private suspend fun load(retried: Boolean) = coroutineScope {
            // A server refusal shown: the list it refused may still be cached
            val refused = out.value == StatsLegs.NotEntitled || repo.listRefused(hex).first()
            if (refused) forget(key)
            val known = recall(key)
            out.value = known?.toStatsLegs(hex) ?: StatsLegs.Loading

            val asking: Job? = when {
                known == null || retried -> launch { ask() }
                // The request this key started before it left may answer a newer list than the remembered one
                else -> inFlight(key)?.let { fetch -> launch { settle(fetch.await().getOrThrow()) } }
            }

            launch {
                if (refused) asking?.join()
                // An eviction (null) leaves the shown list
                repo.cachedLegs(hex).filterNotNull().collect { ready ->
                    // Against the shown list, not the remembered one: the request remembers its answer before this runs
                    if (ready.revision != (out.value as? StatsLegs.Ready)?.revision) {
                        remember(key, ready)
                        out.value = ready.toStatsLegs(hex)
                    }
                }
            }

            launch {
                // A refusal from before this load was answered by asking again
                repo.listRefused(hex).dropWhile { it }.filter { it }.collect {
                    asking?.cancel()
                    forget(key)
                    out.value = StatsLegs.NotEntitled
                }
            }
        }

        private suspend fun ask() {
            while (true) {
                val seen = access.first()
                val result = legs(key)
                if (settle(result)) return
                when (result) {
                    // Unknown, not zero flights: asked again for as long as this key is shown, while the screen is
                    LegsResult.NotReady -> {
                        delay(FlightLegsRepo.NOT_READY_WAIT_MS)
                        visible.first { it }
                        // A list published by another screen while this waited
                        if (out.value is StatsLegs.Ready) return
                    }
                    // The repo holds a used up allowance, so asking on every access change stays local until it resets
                    LegsResult.AllowanceExhausted -> access.first { it != seen }
                    is LegsResult.Failed -> {
                        delay(((result.retryAtElapsed ?: return) - clock.elapsed()).coerceAtLeast(0L))
                        visible.first { it }
                        if (out.value is StatsLegs.Ready) return
                    }
                    else -> return
                }
            }
        }

        /** Shows [result] unless a shown list outranks it; true when it isn't asked again without Retry. */
        private fun settle(result: LegsResult): Boolean = when (result) {
            is LegsResult.Ready -> {
                remember(key, result)
                out.value = result.toStatsLegs(hex)
                true
            }

            // Rows of an earlier answer don't stay for a tier that may not see them
            LegsResult.NotEntitled, LegsResult.NotOffered -> {
                forget(key)
                out.value = result.toStatsLegs(hex)
                true
            }

            // A list once shown stays rather than giving way to a later answer, and isn't asked on a timer
            else -> if (out.value is StatsLegs.Ready) {
                true
            } else {
                out.value = result.toStatsLegs(hex)
                false
            }
        }
    }

    private fun refreshAccessLater() {
        scope.launch {
            try {
                refreshAccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(TAG, WARN) { "Access refresh failed: ${e.asLog()}" }
            }
        }
    }

    class Factory @Inject constructor(
        private val repo: FlightLegsRepo,
        private val accessRepo: AccessRepo,
        private val clock: MonotonicClock,
    ) {
        fun create(
            scope: CoroutineScope,
            key: Flow<StatsLegsKey?>,
            shown: Flow<Any?>,
            visible: Flow<Boolean>,
        ) = StatsLegsLoader(
            scope = scope,
            key = key,
            repo = repo,
            access = accessRepo.state,
            clock = clock,
            refreshAccess = { accessRepo.refreshThrottled("stats-legs-retry") },
            shown = shown,
            visible = visible,
        )
    }

    companion object {
        private val TAG = logTag("Map", "Stats", "Legs")
    }
}

private fun LegsResult.toStatsLegs(hex: AircraftHex): StatsLegs = when (this) {
    LegsResult.NotOffered -> StatsLegs.NotListed
    LegsResult.NotEntitled -> StatsLegs.NotEntitled
    LegsResult.AllowanceExhausted -> StatsLegs.AllowanceExhausted
    LegsResult.NotReady -> StatsLegs.NotReady
    is LegsResult.Failed -> StatsLegs.Failed(retryable = retryAtElapsed != null)
    is LegsResult.Ready -> StatsLegs.Ready(hex = hex, revision = revision, cutoff = cutoff, legs = legs)
}

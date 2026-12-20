package eu.darken.apl.server.datasource

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import eu.darken.apl.common.datastore.createValue
import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.server.ServerAccessDataStore
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.DataSourcesResponse
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.session.SessionManager
import eu.darken.apl.server.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The third-party data sources the server lists, cached so they show at once. [refresh] runs in the
 * caller's coroutine, cancelling the caller stops a pending retry and request.
 */
@Singleton
class DataSourcesRepo internal constructor(
    dataStore: DataStore<Preferences>,
    json: Json,
    private val accessState: StateFlow<AccessState?>,
    private val sessionState: StateFlow<SessionState>,
    private val compatState: StateFlow<CompatState>,
    private val fetch: suspend () -> DataSourcesResponse,
) {

    @Inject constructor(
        @ServerAccessDataStore dataStore: DataStore<Preferences>,
        json: Json,
        accessRepo: AccessRepo,
        sessionManager: SessionManager,
        compatibility: AppCompatibility,
        endpoint: ServerEndpoint,
    ) : this(
        dataStore = dataStore,
        json = json,
        accessState = accessRepo.state,
        sessionState = sessionManager.state,
        compatState = compatibility.state,
        fetch = { sessionManager.authed { endpoint.dataSources(it) } },
    )

    enum class RefreshResult { UPDATED, NOT_ELIGIBLE, FAILED }

    private val persisted = dataStore.createValue<List<DataSourceDto>?>(
        key = KEY_CACHE,
        defaultValue = null,
        json = json,
        onErrorFallbackToDefault = true,
    )

    /** Null while nothing is cached. An empty list is a cached answer. */
    val sources: Flow<List<DataSourceDto>?> = persisted.flow
        .catch { e ->
            if (e !is IOException) throw e
            log(TAG, WARN) { "Reading the cached data sources failed: ${e.asLog()}" }
            emit(null)
        }
        // The DataStore also holds other values, their writes re-emit an unchanged list
        .distinctUntilChanged()

    suspend fun refresh(): RefreshResult {
        if (!isEligible()) {
            log(TAG) { "refresh(): not offered" }
            return RefreshResult.NOT_ELIGIBLE
        }

        var retries = 0
        while (true) {
            val response = try {
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerApiException) {
                if (e.status !in RETRY_STATUSES || retries >= MAX_RETRIES) {
                    log(TAG, WARN) { "refresh() failed on attempt ${retries + 1}: ${e.asLog()}" }
                    return RefreshResult.FAILED
                }
                retries++
                val wait = e.retryAfterSeconds
                    ?.let { it * 1000L }
                    ?: (INITIAL_BACKOFF_MS shl (retries - 1))
                log(TAG) { "refresh(): HTTP ${e.status}, retry $retries in ${wait}ms" }
                delay(wait.coerceAtLeast(0L))
                if (!isEligible()) {
                    log(TAG, WARN) { "refresh(): no longer offered, not retrying" }
                    return RefreshResult.FAILED
                }
                continue
            } catch (e: Exception) {
                log(TAG, WARN) { "refresh() failed: ${e.asLog()}" }
                return RefreshResult.FAILED
            }

            return try {
                persisted.value(response.sources)
                log(TAG) { "refresh(): stored ${response.sources.size} sources" }
                RefreshResult.UPDATED
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(TAG, WARN) { "refresh(): storing the sources failed: ${e.asLog()}" }
                RefreshResult.FAILED
            }
        }
    }

    private fun isEligible(): Boolean {
        val access = accessState.value ?: return false
        return access.offersDataSources &&
                sessionState.value !is SessionState.Revoked &&
                compatState.value !is CompatState.UpdateRequired
    }

    companion object {
        internal const val KEY_CACHE = "datasources.last"
        private val RETRY_STATUSES = setOf(429, 503)
        private const val MAX_RETRIES = 3
        private const val INITIAL_BACKOFF_MS = 2_000L
        private val TAG = logTag("Server", "DataSources", "Repo")
    }
}

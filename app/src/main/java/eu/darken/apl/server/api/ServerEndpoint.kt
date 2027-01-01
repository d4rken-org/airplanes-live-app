package eu.darken.apl.server.api

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.datastore.valueBlocking
import eu.darken.apl.common.debug.autoreport.DebugSettings
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.server.PrivacyAcceptance
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerJson
import eu.darken.apl.server.compat.AppCompatibility
import eu.darken.apl.server.compat.CompatState
import eu.darken.apl.server.deletion.ServerRequestGate
import eu.darken.apl.server.deletion.UnconfirmedDeletionException
import eu.darken.apl.server.status.ServerStatusTracker
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.Retrofit
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.time.DateTimeException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ServerEndpoint @Inject constructor(
    private val baseClient: OkHttpClient,
    @param:ServerJson private val json: Json,
    private val dispatcherProvider: DispatcherProvider,
    private val serverClock: ServerClock,
    private val compatibility: AppCompatibility,
    private val debugSettings: DebugSettings? = null,
    private val privacyAcceptance: PrivacyAcceptance? = null,
    private val requestGate: ServerRequestGate? = null,
    private val statusTracker: ServerStatusTracker? = null,
) {

    internal var baseUrl: String = BuildConfigWrap.SERVER_BASE_URL

    private val api: ServerApi by lazy { createApi(createClient()) }

    /**
     * Registration is the one call whose source address the server compares against the address its
     * upstream saw the feeder on. That comparison is by raw bytes, so a device reaching us over IPv6
     * can never match a feeder seen over IPv4, and the registration is refused. Pinning this call to
     * IPv4 removes that mismatch; it cannot make the two addresses agree on a multi-WAN network.
     */
    private val ipv4Api: ServerApi by lazy { createApi(createClient(dns = Ipv4OnlyDns())) }

    private fun createApi(client: OkHttpClient): ServerApi = Retrofit.Builder()
        .client(client)
        .baseUrl(baseUrl)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ServerApi::class.java)

    /** Built from [baseClient] either way, so both clients share its connection pool and dispatcher. */
    private fun createClient(dns: Dns? = null): OkHttpClient = baseClient.newBuilder().apply {
        // The shared logger has no redaction, credentials must never reach it
        interceptors().removeAll { it is HttpLoggingInterceptor }
        addInterceptor(appVersionInterceptor())
        addInterceptor(loggingInterceptor())
        addInterceptor(serverClockInterceptor())
        dns?.let { dns(it) }
    }.build()

    private fun loggingInterceptor(): Interceptor {
        val logger = HttpLoggingInterceptor.Logger { log(TAG, VERBOSE) { it } }
        val credentialLogger = HttpLoggingInterceptor(logger).apply {
            level = HttpLoggingInterceptor.Level.HEADERS
            redactHeader("Authorization")
        }
        val defaultLogger = HttpLoggingInterceptor(logger).apply {
            level = when {
                debugSettings?.isDebugMode?.valueBlocking == true -> HttpLoggingInterceptor.Level.BODY
                else -> HttpLoggingInterceptor.Level.BASIC
            }
            redactHeader("Authorization")
        }
        return Interceptor { chain ->
            val path = chain.request().url.encodedPath.trimStart('/')
            val delegate = if (CREDENTIAL_PATHS.contains(path)) credentialLogger else defaultLogger
            delegate.intercept(chain)
        }
    }

    private fun appVersionInterceptor() = Interceptor { chain ->
        chain.proceed(chain.request().newBuilder().appHeaders().build())
    }

    private fun serverClockInterceptor() = Interceptor { chain ->
        chain.proceed(chain.request()).also { response ->
            // A cached answer's date is as old as the cache entry
            if (response.networkResponse == null) return@also
            response.headers.getDate("Date")?.let { serverClock.noteDateHeader(it.time) }
        }
    }

    private enum class RouteKind(val tracked: ServerStatusTracker.Route) {
        META(ServerStatusTracker.Route.META),
        DATA(ServerStatusTracker.Route.DATA),

        /** Its connection failures are IPv4-only ones, they say nothing about the server. */
        IPV4_REGISTRATION(ServerStatusTracker.Route.DATA),
    }

    /** Set by a [request] block whose answer came from the http cache, it then is no server outcome. */
    private class Exchange {
        var cacheOnly = false
    }

    /** For routes the server refuses to an outdated app: once it did, they fail here without a request. */
    private suspend fun <T> call(
        gated: Boolean = true,
        route: RouteKind = RouteKind.DATA,
        block: suspend (Exchange) -> T,
    ): T {
        compatibility.awaitLoaded()
        if (compatibility.state.value is CompatState.UpdateRequired) {
            throw ServerApiException(code = ServerCodes.APP_UPDATE_REQUIRED, status = 403)
        }
        return request(gated, route, block)
    }

    private suspend fun <T> request(
        gated: Boolean = true,
        route: RouteKind = RouteKind.DATA,
        block: suspend (Exchange) -> T,
    ): T = withContext(dispatcherProvider.IO) {
        // Waits instead of failing, so startup work resumes once the privacy screen was accepted
        privacyAcceptance?.await()
        // Requests other than the deletion's own wait while it runs, so they cannot enroll the app again.
        // Token calls are not [gated]: their callers hold the session lock the deletion needs, so they wait
        // before taking it (pinned by SessionManagerTest).
        if (gated) requestGate?.awaitOpen()
        val exchange = Exchange()
        try {
            block(exchange).also {
                if (!exchange.cacheOnly) statusTracker?.onSuccess(route.tracked)
            }
        } catch (e: HttpException) {
            throw e.toApiException().also {
                noteIfRefusal(it)
                if (!exchange.cacheOnly) statusTracker?.onErrorResponse(route.tracked, it)
            }
        } catch (e: ServerApiException) {
            noteIfRefusal(e)
            if (!exchange.cacheOnly) statusTracker?.onErrorResponse(route.tracked, e)
            throw e
        } catch (e: IOException) {
            // A cancelled call's connection is torn down by the app, not lost
            if (route != RouteKind.IPV4_REGISTRATION && isActive) {
                statusTracker?.onConnectionFailure()
            }
            throw e
        }
    }

    private suspend fun noteIfRefusal(e: ServerApiException) {
        if (e.code != ServerCodes.APP_UPDATE_REQUIRED) return
        // The refusal has been observed, a caller that stops waiting must not lose it
        withContext(NonCancellable) { compatibility.noteRefusal() }
    }

    private fun HttpException.toApiException(): ServerApiException = apiException(code(), response())

    /** Routes returning a [Response] get no [HttpException] for a failed status, they are checked here. */
    private fun <T> Response<T>.successOrThrow(): Response<T> =
        if (isSuccessful) this else throw apiException(code(), this)

    private fun apiException(status: Int, response: Response<*>?): ServerApiException {
        val problem = response?.errorBody()
            ?.takeIf { it.contentType()?.subtype?.contains("problem") == true }
            ?.let {
                try {
                    json.decodeFromString<ApiProblem>(it.string())
                } catch (_: Exception) {
                    null
                }
            }
        val headerRetryAfter = response?.headers()?.get("Retry-After")?.toLongOrNull()
        val until = (problem?.until as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.let {
                try {
                    Instant.parse(it.content)
                } catch (_: DateTimeException) {
                    null
                }
            }
        return ServerApiException(
            code = problem?.code ?: "http_$status",
            status = status,
            retryAfterSeconds = problem?.retryAfterSeconds ?: headerRetryAfter,
            detail = problem?.detail,
            until = until,
        )
    }

    private fun bearer(token: String) = "Bearer $token"

    /** With [forceNetwork] the server is asked even while the cached answer is still fresh. */
    suspend fun meta(forceNetwork: Boolean): MetaResponse = request(route = RouteKind.META) { exchange ->
        val response = api.meta(cacheControl = if (forceNetwork) "no-cache" else null)
        exchange.cacheOnly = response.raw().networkResponse == null
        checkNotNull(response.successOrThrow().body()) { "Meta answered ${response.code()} without a body" }
    }

    suspend fun challenge(): ChallengeResponse = call(gated = false) { api.challenge() }

    suspend fun enroll(request: EnrollRequest): TokenResponse = call(gated = false) { api.enroll(request) }

    suspend fun refresh(request: RefreshRequest): TokenResponse = call(gated = false) { api.refresh(request) }

    suspend fun access(token: String): AccessResponse = call { api.access(bearer(token)) }

    suspend fun registerFeeder(token: String, feederId: String): FeederStatusResponse = call(
        route = RouteKind.IPV4_REGISTRATION,
    ) {
        try {
            ipv4Api.registerFeeder(bearer(token), RegisterFeederRequest(feederId))
        } catch (e: NoIpv4AddressException) {
            throw Ipv4UnreachableException(e)
        } catch (e: ConnectException) {
            throw Ipv4UnreachableException(e)
        } catch (e: NoRouteToHostException) {
            throw Ipv4UnreachableException(e)
        }
    }

    suspend fun feederStatus(token: String): FeederStatusResponse = call { api.feederStatus(bearer(token)) }

    suspend fun unlinkFeeder(token: String): FeederStatusResponse = call { api.unlinkFeeder(bearer(token)) }

    suspend fun map(token: String, request: MapRequest): MapResponse = call { api.map(bearer(token), request) }

    suspend fun ar(token: String, request: ArRequest): ViewingResponse = call { api.ar(bearer(token), request) }

    suspend fun search(token: String, request: SearchBatchRequest): BatchResponse = call {
        api.search(bearer(token), request)
    }

    suspend fun checkWatches(token: String, request: WatchBatchRequest): BatchResponse = call {
        api.checkWatches(bearer(token), request)
    }

    suspend fun historyTracks(token: String, request: HistoryTracksRequest): HistoryTracksResponse = call {
        api.historyTracks(bearer(token), request)
    }

    suspend fun historyAreaTracks(token: String, request: HistoryAreaTracksRequest): HistoryTracksResponse = call {
        api.historyAreaTracks(bearer(token), request)
    }

    suspend fun historyLegs(token: String, request: HistoryLegsRequest): HistoryLegsResponse = call {
        api.historyLegs(bearer(token), request)
    }

    suspend fun historyLegCount(token: String, request: HistoryLegCountRequest): HistoryLegCountResponse = call {
        api.historyLegCount(bearer(token), request)
    }

    suspend fun route(token: String, request: RouteLookupRequest): RouteLookupResponse = call {
        api.route(bearer(token), request)
    }

    suspend fun predictedPath(token: String, request: RouteLookupRequest): PredictedPathResponse = call {
        api.predictedPath(bearer(token), request)
    }

    suspend fun searchAirports(token: String, request: AirportSearchRequest): AirportSearchResponse = call {
        api.searchAirports(bearer(token), request)
    }

    suspend fun airportFlights(token: String, request: AirportFlightsRequest): AirportFlightsResponse = call {
        api.airportFlights(bearer(token), request)
    }

    suspend fun watchList(token: String): WatchListResponse = call { api.watchList(bearer(token)) }

    suspend fun upsertWatch(token: String, localId: String, request: WatchUpsertRequest): WatchUpsertResult = call {
        val response = api.upsertWatch(bearer(token), localId, request).successOrThrow()
        WatchUpsertResult(
            created = response.code() == 201,
            mutation = checkNotNull(response.body()) { "Watch upsert answered ${response.code()} without a body" },
        )
    }

    suspend fun putSelection(token: String, request: SelectionRequest): WatchListResponse = call {
        api.putSelection(bearer(token), request)
    }

    suspend fun deleteWatch(token: String, localId: String) {
        call { api.deleteWatch(bearer(token), localId).successOrThrow() }
    }

    suspend fun deleteInstallation(token: String) {
        val status = call { api.deleteInstallation(bearer(token)).successOrThrow().code() }
        if (status != 204) throw UnconfirmedDeletionException(status)
    }

    suspend fun watchEvents(token: String, after: Long, limit: Int? = null): WatchEventsResponse = call {
        api.watchEvents(bearer(token), after, limit)
    }

    suspend fun watchRollups(token: String, after: Long, limit: Int? = null): WatchRollupsResponse = call {
        api.watchRollups(bearer(token), after, limit)
    }

    /**
     * [hour] is the epoch millisecond a UTC hour starts at, [after] the previous page's `next` and [listed] its
     * `listed`.
     */
    suspend fun watchHourAircraft(
        token: String,
        localId: String,
        watchId: String,
        revision: Long,
        hour: Long,
        after: String? = null,
        listed: Int? = null,
    ): WatchHourAircraftResponse = call {
        api.watchHourAircraft(bearer(token), localId, watchId, revision, hour, after, listed)
    }

    suspend fun feederMonitorList(token: String): FeederMonitorListResponse = call {
        api.feederMonitorList(bearer(token))
    }

    suspend fun upsertFeederMonitor(
        token: String,
        feederId: String,
        request: FeederMonitorUpsertRequest,
    ): FeederMonitorUpsertResult = call {
        val response = api.upsertFeederMonitor(bearer(token), feederId, request).successOrThrow()
        FeederMonitorUpsertResult(
            created = response.code() == 201,
            mutation = checkNotNull(response.body()) {
                "Feeder monitor upsert answered ${response.code()} without a body"
            },
        )
    }

    suspend fun deleteFeederMonitor(token: String, feederId: String) {
        call { api.deleteFeederMonitor(bearer(token), feederId).successOrThrow() }
    }

    suspend fun feederMonitorEvents(token: String, after: Long, limit: Int? = null): FeederMonitorEventsResponse =
        call { api.feederMonitorEvents(bearer(token), after, limit) }

    suspend fun feederHistory(token: String, feederId: String, since: Long? = null): FeederHistoryResponse = call {
        api.feederHistory(bearer(token), feederId, since)
    }

    suspend fun overlays(token: String): OverlayCatalogResponse = call { api.overlays(bearer(token)) }

    suspend fun dataSources(token: String): DataSourcesResponse = call { api.dataSources(bearer(token)) }

    suspend fun submitSubscription(token: String, request: SubscriptionRequest): SubscriptionResponse = call {
        api.submitSubscription(bearer(token), request)
    }

    companion object {
        private val CREDENTIAL_PATHS = setOf(
            "api/v1/enrollment/challenge",
            "api/v1/installations",
            "api/v1/sessions/refresh",
            "api/v1/billing/subscription",
        )
        private val TAG = logTag("Server", "Endpoint")
    }
}

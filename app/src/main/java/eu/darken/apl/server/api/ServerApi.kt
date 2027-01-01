package eu.darken.apl.server.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface ServerApi {

    @GET("api/v1/meta")
    suspend fun meta(@Header("Cache-Control") cacheControl: String?): Response<MetaResponse>

    @POST("api/v1/enrollment/challenge")
    suspend fun challenge(): ChallengeResponse

    @POST("api/v1/installations")
    suspend fun enroll(@Body request: EnrollRequest): TokenResponse

    @POST("api/v1/sessions/refresh")
    suspend fun refresh(@Body request: RefreshRequest): TokenResponse

    @GET("api/v1/access")
    suspend fun access(@Header("Authorization") authorization: String): AccessResponse

    @POST("api/v1/feeder")
    suspend fun registerFeeder(
        @Header("Authorization") authorization: String,
        @Body request: RegisterFeederRequest,
    ): FeederStatusResponse

    @GET("api/v1/feeder")
    suspend fun feederStatus(@Header("Authorization") authorization: String): FeederStatusResponse

    @DELETE("api/v1/feeder")
    suspend fun unlinkFeeder(@Header("Authorization") authorization: String): FeederStatusResponse

    @POST("api/v1/aircraft/map")
    suspend fun map(
        @Header("Authorization") authorization: String,
        @Body request: MapRequest,
    ): MapResponse

    @POST("api/v1/aircraft/ar")
    suspend fun ar(
        @Header("Authorization") authorization: String,
        @Body request: ArRequest,
    ): ViewingResponse

    @POST("api/v1/aircraft/search")
    suspend fun search(
        @Header("Authorization") authorization: String,
        @Body request: SearchBatchRequest,
    ): BatchResponse

    @POST("api/v1/watches/check")
    suspend fun checkWatches(
        @Header("Authorization") authorization: String,
        @Body request: WatchBatchRequest,
    ): BatchResponse

    @POST("api/v1/history/tracks")
    suspend fun historyTracks(
        @Header("Authorization") authorization: String,
        @Body request: HistoryTracksRequest,
    ): HistoryTracksResponse

    @POST("api/v1/history/area-tracks")
    suspend fun historyAreaTracks(
        @Header("Authorization") authorization: String,
        @Body request: HistoryAreaTracksRequest,
    ): HistoryTracksResponse

    @POST("api/v1/history/legs")
    suspend fun historyLegs(
        @Header("Authorization") authorization: String,
        @Body request: HistoryLegsRequest,
    ): HistoryLegsResponse

    @POST("api/v1/history/leg-count")
    suspend fun historyLegCount(
        @Header("Authorization") authorization: String,
        @Body request: HistoryLegCountRequest,
    ): HistoryLegCountResponse

    @POST("api/v1/aircraft/route")
    suspend fun route(
        @Header("Authorization") authorization: String,
        @Body request: RouteLookupRequest,
    ): RouteLookupResponse

    @POST("api/v1/aircraft/predicted-path")
    suspend fun predictedPath(
        @Header("Authorization") authorization: String,
        @Body request: RouteLookupRequest,
    ): PredictedPathResponse

    @POST("api/v1/airports/search")
    suspend fun searchAirports(
        @Header("Authorization") authorization: String,
        @Body request: AirportSearchRequest,
    ): AirportSearchResponse

    @POST("api/v1/airports/flights")
    suspend fun airportFlights(
        @Header("Authorization") authorization: String,
        @Body request: AirportFlightsRequest,
    ): AirportFlightsResponse

    @GET("api/v1/watchlist")
    suspend fun watchList(@Header("Authorization") authorization: String): WatchListResponse

    @PUT("api/v1/watchlist/watches/{localId}")
    suspend fun upsertWatch(
        @Header("Authorization") authorization: String,
        @Path("localId") localId: String,
        @Body request: WatchUpsertRequest,
    ): Response<WatchMutationResponse>

    @PUT("api/v1/watchlist/selection")
    suspend fun putSelection(
        @Header("Authorization") authorization: String,
        @Body request: SelectionRequest,
    ): WatchListResponse

    @DELETE("api/v1/watchlist/watches/{localId}")
    suspend fun deleteWatch(
        @Header("Authorization") authorization: String,
        @Path("localId") localId: String,
    ): Response<Unit>

    @DELETE("api/v1/installation")
    suspend fun deleteInstallation(@Header("Authorization") authorization: String): Response<Unit>

    @GET("api/v1/watchlist/events")
    suspend fun watchEvents(
        @Header("Authorization") authorization: String,
        @Query("after") after: Long,
        @Query("limit") limit: Int?,
    ): WatchEventsResponse

    @GET("api/v1/watchlist/rollups")
    suspend fun watchRollups(
        @Header("Authorization") authorization: String,
        @Query("after") after: Long,
        @Query("limit") limit: Int?,
    ): WatchRollupsResponse

    @GET("api/v1/watchlist/watches/{localId}/aircraft")
    suspend fun watchHourAircraft(
        @Header("Authorization") authorization: String,
        @Path("localId") localId: String,
        @Query("watchId") watchId: String,
        @Query("revision") revision: Long,
        @Query("hour") hour: Long,
        @Query("after") after: String?,
        @Query("listed") listed: Int?,
    ): WatchHourAircraftResponse

    @GET("api/v1/feedermonitor")
    suspend fun feederMonitorList(@Header("Authorization") authorization: String): FeederMonitorListResponse

    @PUT("api/v1/feedermonitor/feeders/{feederId}")
    suspend fun upsertFeederMonitor(
        @Header("Authorization") authorization: String,
        @Path("feederId") feederId: String,
        @Body request: FeederMonitorUpsertRequest,
    ): Response<FeederMonitorMutationResponse>

    @DELETE("api/v1/feedermonitor/feeders/{feederId}")
    suspend fun deleteFeederMonitor(
        @Header("Authorization") authorization: String,
        @Path("feederId") feederId: String,
    ): Response<Unit>

    @GET("api/v1/feedermonitor/events")
    suspend fun feederMonitorEvents(
        @Header("Authorization") authorization: String,
        @Query("after") after: Long,
        @Query("limit") limit: Int?,
    ): FeederMonitorEventsResponse

    @GET("api/v1/feedermonitor/feeders/{feederId}/history")
    suspend fun feederHistory(
        @Header("Authorization") authorization: String,
        @Path("feederId") feederId: String,
        @Query("since") since: Long?,
    ): FeederHistoryResponse

    @GET("api/v1/overlays")
    suspend fun overlays(@Header("Authorization") authorization: String): OverlayCatalogResponse

    @GET("api/v1/data-sources")
    suspend fun dataSources(@Header("Authorization") authorization: String): DataSourcesResponse

    @POST("api/v1/billing/subscription")
    suspend fun submitSubscription(
        @Header("Authorization") authorization: String,
        @Body request: SubscriptionRequest,
    ): SubscriptionResponse
}

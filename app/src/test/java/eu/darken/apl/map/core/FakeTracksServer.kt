package eu.darken.apl.map.core

import eu.darken.apl.server.api.Allowance
import eu.darken.apl.server.api.HistoryAreaTracksRequest
import eu.darken.apl.server.api.HistoryHourStatus
import eu.darken.apl.server.api.HistoryTrackAircraft
import eu.darken.apl.server.api.HistoryTrackHour
import eu.darken.apl.server.api.HistoryTrackSegment
import eu.darken.apl.server.api.HistoryTracksCursor
import eu.darken.apl.server.api.HistoryTracksRequest
import eu.darken.apl.server.api.HistoryTracksResponse
import eu.darken.apl.server.api.TrailPoint
import eu.darken.apl.server.api.UsageUpdate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.channels.Channel

/**
 * A [HistoryTracksRepo] answering from where aircraft flew, or from [script] / [areaScript]. Every page that goes out
 * is recorded before it is answered; while [gated], each answer waits for a [permit].
 */
class FakeTracksServer {

    val repo = mockk<HistoryTracksRepo>()
    val requests = mutableListOf<HistoryTracksRequest>()
    val areaRequests = mutableListOf<HistoryAreaTracksRequest>()

    /** Hours answered as not final. */
    val provisional = HashSet<Long>()

    /** Answers a by-aircraft page when it returns non-null, may throw. */
    var script: ((HistoryTracksRequest) -> HistoryTracksResponse?)? = null

    /** Answers an area page when set, may throw. Else every flying aircraft is in the area. */
    var areaScript: ((HistoryAreaTracksRequest) -> HistoryTracksResponse)? = null

    var gated = false
    private val permits = Channel<Unit>(Channel.UNLIMITED)

    // Lowercase hex to the starts of its two minute flights
    private val flights = HashMap<String, MutableList<Pair<Long, Double>>>()

    init {
        every { repo.newPage(any(), any(), any(), any()) } answers {
            HistoryTracksOperation.byAircraft(HistoryTrackPlanning.wireIds(firstArg<Collection<String>>()), secondArg(), thirdArg(), arg(3))
        }
        every { repo.newAreaPage(any(), any(), any()) } answers {
            HistoryTracksOperation.area(firstArg(), secondArg(), thirdArg())
        }
        coEvery { repo.send(any()) } coAnswers {
            when (val page = firstArg<HistoryTracksOperation>().page) {
                is HistoryTracksOperation.Page.ByAircraft -> {
                    requests += page.request
                    if (gated) permits.receive()
                    script?.invoke(page.request) ?: answer(page.request)
                }

                is HistoryTracksOperation.Page.Area -> {
                    areaRequests += page.request
                    if (gated) permits.receive()
                    areaScript?.invoke(page.request) ?: response(listOf(hour(page.request.hour, flights.keys, after = page.request.after)))
                }
            }
        }
    }

    /** Lets one waiting or next answer through. */
    fun permit() {
        permits.trySend(Unit)
    }

    /** Ungates, letting a waiting answer through. */
    fun open() {
        gated = false
        permit()
    }

    /** [hex] flying for two minutes from [start], a point a minute. */
    fun fly(hex: String, start: Long, latitude: Double = 50.0) {
        flights.getOrPut(hex.lowercase()) { mutableListOf() }.add(start to latitude)
    }

    /** [ids] that flew in [hour] after [after] through [through], as a page lists them. */
    fun hour(
        hour: Long,
        ids: Collection<String>,
        after: String? = null,
        through: String? = null,
        final: Boolean = hour !in provisional,
        latitude: Double? = null,
    ) = HistoryTrackHour(
        hour = hour,
        from = hour,
        until = hour + HOUR,
        coverage = HistoryHourStatus.COVERAGE_FULL,
        isFinal = final,
        aircraft = ids.map { it.lowercase() }.distinct().sorted()
            .filter { after == null || it > after }
            .filter { through == null || it <= through }
            .mapNotNull { aircraft(it, hour, latitude) },
    )

    private fun aircraft(id: String, hour: Long, latitude: Double?): HistoryTrackAircraft? {
        val points = flights[id].orEmpty()
            .flatMap { (start, lat) -> (0..2).map { TrailPoint(latitude ?: lat, 8.0, 35_000.0, start + it * 60_000L) } }
            .filter { it.observedAt >= hour && it.observedAt < hour + HOUR }
            .sortedBy { it.observedAt }
        if (points.isEmpty()) return null
        return HistoryTrackAircraft(aircraftId = id, runs = emptyList(), segments = listOf(HistoryTrackSegment(points)))
    }

    /** Every hour of [request] from its cursor on, in one page. */
    fun answer(request: HistoryTracksRequest): HistoryTracksResponse {
        val start = request.cursor?.hour ?: request.from
        val hours = (start until request.until step HOUR).map { hour ->
            hour(hour, request.aircraftIds, after = request.cursor?.takeIf { it.hour == hour }?.afterAircraftId)
        }
        return response(hours)
    }

    fun response(hours: List<HistoryTrackHour>, next: HistoryTracksCursor? = null) = HistoryTracksResponse(
        operationId = "op",
        serverTime = 0,
        from = hours.firstOrNull()?.from ?: 0,
        until = hours.lastOrNull()?.until ?: 0,
        maxGapMs = 300_000L,
        hours = hours,
        next = next,
        usage = USAGE,
    )

    companion object {
        const val HOUR = 3_600_000L

        private val USAGE = UsageUpdate(
            scope = "principal",
            bucket = "VIEWING",
            resetsAt = 1_794_787_200_000L,
            allowance = Allowance(used = 1, remaining = 99),
        )
    }
}

package eu.darken.apl.server.api

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.http.HttpModule
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider

class HistoryLegsEndpointTest : BaseTest() {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var endpoint: ServerEndpoint
    private val compatStore = TestCompatibilityStore()

    private val fakeMonotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = 1_000L
    }

    @BeforeEach
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()

        endpoint = ServerEndpoint(
            baseClient = HttpModule().baseHttpClient(),
            json = ServerModule.serverJson(),
            dispatcherProvider = TestDispatcherProvider(),
            serverClock = ServerClock(fakeMonotonicClock),
            compatibility = compatStore.holder(),
        ).apply {
            baseUrl = mockWebServer.url("/").toString()
        }
    }

    @AfterEach
    fun teardown() {
        mockWebServer.shutdown()
        compatStore.close()
    }

    private fun answer(body: String) {
        mockWebServer.enqueue(MockResponse().setBody(body))
    }

    private fun problem(status: Int, code: String, retryAfter: Long? = null) {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(status)
                .setHeader("Content-Type", "application/problem+json")
                .apply { retryAfter?.let { setHeader("Retry-After", it.toString()) } }
                .setBody("""{"type": "about:blank", "title": "Problem", "status": $status, "code": "$code"}""")
        )
    }

    private suspend fun legs(): HistoryLegsResponse = endpoint.historyLegs("token", HistoryLegsRequest("3c6444"))

    @Test
    fun `the list posts the lowercase aircraft id`() = runTest {
        answer(readyList(legs = "[]"))

        endpoint.historyLegs("token-value", HistoryLegsRequest(aircraftId = "3c6444"))

        val request = mockWebServer.takeRequest()
        request.method shouldBe "POST"
        request.path shouldBe "/api/v1/history/legs"
        request.getHeader("Authorization") shouldBe "Bearer token-value"
        request.body.readUtf8() shouldBe """{"aircraftId":"3c6444"}"""
    }

    @Test
    fun `the count posts the lowercase aircraft id`() = runTest {
        answer(COUNT_READY)

        endpoint.historyLegCount("token-value", HistoryLegCountRequest(aircraftId = "3c6444"))

        val request = mockWebServer.takeRequest()
        request.method shouldBe "POST"
        request.path shouldBe "/api/v1/history/leg-count"
        request.getHeader("Authorization") shouldBe "Bearer token-value"
        request.body.readUtf8() shouldBe """{"aircraftId":"3c6444"}"""
    }

    @Test
    fun `a ready list decodes a full leg with both ends`() = runTest {
        answer(readyList(legs = "[$ENDED_LEG]"))

        val response = legs()

        response.serverTime shouldBe SERVER_TIME
        response.aircraftId shouldBe "3c6444"
        response.status shouldBe HistoryLegsResponse.STATUS_READY
        response.cutoff shouldBe CUTOFF
        response.revision shouldBe "rev-1"
        response.usage.bucket shouldBe "viewing"

        val leg = response.legs.shouldNotBeNull().single()
        leg.key shouldBe "0"
        leg.firstAt shouldBe 1_794_736_800_000L
        leg.lastAt shouldBe 1_794_744_000_000L
        leg.pointCount shouldBe 812
        leg.lifecycle shouldBe HistoryLegDto.LIFECYCLE_ENDED
        leg.startKind shouldBe HistoryLegDto.START_GROUND_STOP
        leg.endKind shouldBe HistoryLegDto.END_GROUND_STOP
        leg.censoredStart shouldBe false
        leg.unresolvedGaps shouldBe 1
        leg.longestUnresolvedGapMs shouldBe 240_000L
        leg.touchAndGoes shouldBe 0
        leg.callsign shouldBe "DLH400"
        leg.callsignPoints shouldBe 800
        leg.callsignEligiblePoints shouldBe 810
        leg.provisional shouldBe false

        leg.departure.evidence shouldBe HistoryLegEndDto.EVIDENCE_GROUND_STOP
        leg.departure.at shouldBe 1_794_736_800_000L
        leg.departure.latitude shouldBe 50.0333
        leg.departure.longitude shouldBe 8.5706
        leg.departure.altitudeFeet shouldBe 364.0
        leg.departure.onGround shouldBe true
        leg.departure.airport.match shouldBe HistoryLegAirportDto.MATCH_MATCHED
        leg.departure.airport.source shouldBe HistoryLegAirportDto.SOURCE_SCHEDULED
        leg.departure.airport.airport.shouldNotBeNull().apply {
            id shouldBe "EDDF"
            icao shouldBe "EDDF"
            iata shouldBe "FRA"
            timeZone shouldBe "Europe/Berlin"
        }

        val arrival = leg.arrival.shouldNotBeNull()
        arrival.evidence shouldBe HistoryLegEndDto.EVIDENCE_AIRBORNE_END
        arrival.altitudeFeet.shouldBeNull()
        arrival.onGround.shouldBeNull()
        arrival.airport.match shouldBe HistoryLegAirportDto.MATCH_AMBIGUOUS
        arrival.airport.source shouldBe HistoryLegAirportDto.SOURCE_ALL_AIRPORTS
        arrival.airport.airport.shouldBeNull()
    }

    @Test
    fun `an empty ready list decodes as no legs`() = runTest {
        answer(readyList(legs = "[]"))

        val response = legs()

        response.status shouldBe HistoryLegsResponse.STATUS_READY
        response.legs.shouldNotBeNull().shouldBeEmpty()
    }

    @Test
    fun `a not ready list decodes without cutoff, revision and legs`() = runTest {
        answer(
            """
            {
              "serverTime": $SERVER_TIME,
              "aircraftId": "3c6444",
              "status": "not_ready",
              "usage": $USAGE
            }
            """.trimIndent()
        )

        val response = legs()

        response.status shouldBe HistoryLegsResponse.STATUS_NOT_READY
        response.cutoff.shouldBeNull()
        response.revision.shouldBeNull()
        response.legs.shouldBeNull()
    }

    @Test
    fun `an ongoing leg decodes without an arrival`() = runTest {
        answer(readyList(legs = "[$ONGOING_LEG]"))

        val leg = legs().legs.shouldNotBeNull().single()

        leg.lifecycle shouldBe HistoryLegDto.LIFECYCLE_ONGOING
        leg.endKind shouldBe HistoryLegDto.END_OPEN
        leg.arrival.shouldBeNull()
        leg.callsign.shouldBeNull()
        leg.provisional shouldBe true
    }

    @Test
    fun `a heliport decodes without a time zone`() = runTest {
        answer(readyList(legs = "[$HELIPORT_LEG]"))

        val departure = legs().legs.shouldNotBeNull().single().departure

        departure.airport.source shouldBe HistoryLegAirportDto.SOURCE_HELIPORT
        departure.airport.airport.shouldNotBeNull().apply {
            type shouldBe AirportSummaryDto.TYPE_HELIPORT
            timeZone.shouldBeNull()
        }
    }

    @Test
    fun `a censored match decodes without a source`() = runTest {
        answer(readyList(legs = "[$CENSORED_LEG]"))

        val leg = legs().legs.shouldNotBeNull().single()

        leg.censoredStart shouldBe true
        leg.startKind shouldBe HistoryLegDto.START_STREAM_START
        leg.departure.evidence shouldBe HistoryLegEndDto.EVIDENCE_UNOBSERVED
        leg.departure.airport.match shouldBe HistoryLegAirportDto.MATCH_CENSORED
        leg.departure.airport.source.shouldBeNull()
        leg.departure.airport.airport.shouldBeNull()
    }

    @Test
    fun `unknown enum strings decode as they came`() = runTest {
        answer(readyList(legs = "[$UNKNOWN_ENUMS_LEG]"))

        val leg = legs().legs.shouldNotBeNull().single()

        leg.lifecycle shouldBe "paused"
        leg.startKind shouldBe "teleport"
        leg.endKind shouldBe "vanished"
        leg.departure.evidence shouldBe "radar"
        leg.departure.airport.match shouldBe "guessed"
        leg.departure.airport.source shouldBe "seaplane_bases"
    }

    @Test
    fun `a ready count decodes`() = runTest {
        answer(COUNT_READY)

        val response = endpoint.historyLegCount("token", HistoryLegCountRequest("3c6444"))

        response.serverTime shouldBe SERVER_TIME
        response.aircraftId shouldBe "3c6444"
        response.status shouldBe HistoryLegCountResponse.STATUS_READY
        response.cutoff shouldBe CUTOFF
        response.endedFlights shouldBe 4
        response.ongoing shouldBe true
    }

    @Test
    fun `a not ready count decodes without numbers`() = runTest {
        answer("""{"serverTime": $SERVER_TIME, "aircraftId": "3c6444", "status": "not_ready"}""")

        val response = endpoint.historyLegCount("token", HistoryLegCountRequest("3c6444"))

        response.status shouldBe HistoryLegCountResponse.STATUS_NOT_READY
        response.cutoff.shouldBeNull()
        response.endedFlights.shouldBeNull()
        response.ongoing.shouldBeNull()
    }

    @Test
    fun `a tier restriction comes back as its code`() = runTest {
        problem(403, ServerCodes.TIER_RESTRICTED)

        val error = shouldThrow<ServerApiException> { legs() }

        error.status shouldBe 403
        error.code shouldBe ServerCodes.TIER_RESTRICTED
    }

    @Test
    fun `a throttled count comes back with its code and Retry-After`() = runTest {
        problem(429, ServerCodes.INSTALLATION_RATE_EXCEEDED, retryAfter = 7)

        val error = shouldThrow<ServerApiException> {
            endpoint.historyLegCount("token", HistoryLegCountRequest("3c6444"))
        }

        error.status shouldBe 429
        error.code shouldBe ServerCodes.INSTALLATION_RATE_EXCEEDED
        error.retryAfterSeconds shouldBe 7L
    }

    companion object {
        private const val SERVER_TIME = 1_794_787_200_000L
        private const val CUTOFF = SERVER_TIME - 7 * 24 * 3_600_000L

        private const val USAGE =
            """{"scope": "principal", "bucket": "viewing", "resetsAt": 1794787200000, "allowance": {"used": 4, "remaining": 36}}"""

        private val COUNT_READY = """
            {"serverTime": $SERVER_TIME, "aircraftId": "3c6444", "status": "ready", "cutoff": $CUTOFF,
             "endedFlights": 4, "ongoing": true}
        """

        private const val EDDF = """
            {"id": "EDDF", "name": "Frankfurt am Main Airport", "type": "large", "ident": "EDDF",
             "latitude": 50.0333, "longitude": 8.5706, "municipality": "Frankfurt am Main", "country": "DE",
             "icao": "EDDF", "iata": "FRA", "timeZone": "Europe/Berlin"}
        """

        private val ENDED_LEG = """
            {
              "key": "0", "firstAt": 1794736800000, "lastAt": 1794744000000, "pointCount": 812,
              "lifecycle": "ended", "startKind": "ground_stop", "endKind": "ground_stop",
              "departure": {
                "evidence": "ground_stop", "at": 1794736800000, "latitude": 50.0333, "longitude": 8.5706,
                "altitudeFeet": 364.0, "onGround": true,
                "airport": {"match": "matched", "source": "scheduled", "airport": $EDDF}
              },
              "arrival": {
                "evidence": "airborne_end", "at": 1794744000000, "latitude": 51.47, "longitude": -0.45,
                "airport": {"match": "ambiguous", "source": "all_airports"}
              },
              "censoredStart": false, "unresolvedGaps": 1, "longestUnresolvedGapMs": 240000, "touchAndGoes": 0,
              "callsign": "DLH400", "callsignPoints": 800, "callsignEligiblePoints": 810, "provisional": false
            }
        """

        private const val ONGOING_LEG = """
            {
              "key": "0", "firstAt": 1794780000000, "lastAt": 1794787000000, "pointCount": 120,
              "lifecycle": "ongoing", "startKind": "gap", "endKind": "open",
              "departure": {
                "evidence": "airborne_end", "at": 1794780000000, "latitude": 48.1, "longitude": 11.5,
                "airport": {"match": "no_candidate", "source": "scheduled"}
              },
              "censoredStart": false, "unresolvedGaps": 0, "longestUnresolvedGapMs": 0, "touchAndGoes": 0,
              "callsignPoints": 0, "callsignEligiblePoints": 120, "provisional": true
            }
        """

        private const val HELIPORT_LEG = """
            {
              "key": "0", "firstAt": 1794736800000, "lastAt": 1794737400000, "pointCount": 40,
              "lifecycle": "ended", "startKind": "ground_stop", "endKind": "disappearance",
              "departure": {
                "evidence": "ground_stop", "at": 1794736800000, "latitude": 52.5, "longitude": 13.4,
                "onGround": true,
                "airport": {"match": "matched", "source": "heliport", "airport": {
                  "id": "DE-0001", "name": "Some Hospital Heliport", "type": "heliport", "ident": "DE-0001",
                  "latitude": 52.5, "longitude": 13.4, "country": "DE"
                }}
              },
              "arrival": {
                "evidence": "unobserved", "at": 1794737400000, "latitude": 52.6, "longitude": 13.5,
                "airport": {"match": "insufficient_evidence", "source": "heliport"}
              },
              "censoredStart": false, "unresolvedGaps": 0, "longestUnresolvedGapMs": 0, "touchAndGoes": 0,
              "callsignPoints": 0, "callsignEligiblePoints": 0, "provisional": false
            }
        """

        private const val CENSORED_LEG = """
            {
              "key": "0", "firstAt": 1794182400000, "lastAt": 1794190000000, "pointCount": 300,
              "lifecycle": "ended", "startKind": "stream_start", "endKind": "gap",
              "departure": {
                "evidence": "unobserved", "at": 1794182400000, "latitude": 40.0, "longitude": -3.7,
                "airport": {"match": "censored"}
              },
              "arrival": {
                "evidence": "airborne_end", "at": 1794190000000, "latitude": 41.0, "longitude": 2.0,
                "airport": {"match": "no_candidate", "source": "scheduled"}
              },
              "censoredStart": true, "unresolvedGaps": 0, "longestUnresolvedGapMs": 0, "touchAndGoes": 0,
              "callsignPoints": 0, "callsignEligiblePoints": 0, "provisional": false
            }
        """

        private const val UNKNOWN_ENUMS_LEG = """
            {
              "key": "0", "firstAt": 1794736800000, "lastAt": 1794737400000, "pointCount": 2,
              "lifecycle": "paused", "startKind": "teleport", "endKind": "vanished",
              "departure": {
                "evidence": "radar", "at": 1794736800000, "latitude": 1.0, "longitude": 2.0,
                "airport": {"match": "guessed", "source": "seaplane_bases"}
              },
              "censoredStart": false, "unresolvedGaps": 0, "longestUnresolvedGapMs": 0, "touchAndGoes": 0,
              "callsignPoints": 0, "callsignEligiblePoints": 0, "provisional": false,
              "someFutureField": {"nested": true}
            }
        """

        private fun readyList(legs: String) = """
            {
              "serverTime": $SERVER_TIME,
              "aircraftId": "3c6444",
              "status": "ready",
              "cutoff": $CUTOFF,
              "revision": "rev-1",
              "legs": $legs,
              "usage": $USAGE
            }
        """.trimIndent()
    }
}

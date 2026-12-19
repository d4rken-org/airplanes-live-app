package eu.darken.apl.server.api

import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.http.HttpModule
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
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

class HistoryTracksEndpointTest : BaseTest() {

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

    @Test
    fun `a first by-aircraft page posts the ids and range without a cursor`() = runTest {
        answer(EMPTY_PAGE)

        endpoint.historyTracks(
            "token-value",
            HistoryTracksRequest(
                operationId = "op-1",
                aircraftIds = listOf("3c6444", "4b1805"),
                from = HOUR_10,
                until = HOUR_12,
            ),
        )

        val request = mockWebServer.takeRequest()
        request.method shouldBe "POST"
        request.path shouldBe "/api/v1/history/tracks"
        request.getHeader("Authorization") shouldBe "Bearer token-value"
        request.body.readUtf8() shouldBe
                """{"operationId":"op-1","aircraftIds":["3c6444","4b1805"],"from":$HOUR_10,"until":$HOUR_12}"""
    }

    @Test
    fun `a following by-aircraft page sends the cursor`() = runTest {
        answer(EMPTY_PAGE)

        endpoint.historyTracks(
            "token",
            HistoryTracksRequest(
                operationId = "op-2",
                aircraftIds = listOf("3c6444"),
                from = HOUR_10,
                until = HOUR_12,
                cursor = HistoryTracksCursor(hour = HOUR_11, afterAircraftId = "3c6444"),
            ),
        )

        mockWebServer.takeRequest().body.readUtf8() shouldBe
                """{"operationId":"op-2","aircraftIds":["3c6444"],"from":$HOUR_10,"until":$HOUR_12,""" +
                """"cursor":{"hour":$HOUR_11,"afterAircraftId":"3c6444"}}"""
    }

    @Test
    fun `a cursor at an hour's start omits the aircraft`() = runTest {
        answer(EMPTY_PAGE)

        endpoint.historyTracks(
            "token",
            HistoryTracksRequest(
                operationId = "op-3",
                aircraftIds = listOf("3c6444"),
                from = HOUR_10,
                until = HOUR_12,
                cursor = HistoryTracksCursor(hour = HOUR_11),
            ),
        )

        mockWebServer.takeRequest().body.readUtf8() shouldBe
                """{"operationId":"op-3","aircraftIds":["3c6444"],"from":$HOUR_10,"until":$HOUR_12,""" +
                """"cursor":{"hour":$HOUR_11}}"""
    }

    @Test
    fun `a first area page posts the watch and hour without after`() = runTest {
        answer(EMPTY_PAGE)

        endpoint.historyAreaTracks(
            "token-value",
            HistoryAreaTracksRequest(
                operationId = "op-4",
                localId = "local-1",
                watchId = "w-9",
                revision = 3,
                hour = HOUR_10,
            ),
        )

        val request = mockWebServer.takeRequest()
        request.method shouldBe "POST"
        request.path shouldBe "/api/v1/history/area-tracks"
        request.getHeader("Authorization") shouldBe "Bearer token-value"
        request.body.readUtf8() shouldBe
                """{"operationId":"op-4","localId":"local-1","watchId":"w-9","revision":3,"hour":$HOUR_10}"""
    }

    @Test
    fun `a following area page sends after`() = runTest {
        answer(EMPTY_PAGE)

        endpoint.historyAreaTracks(
            "token",
            HistoryAreaTracksRequest(
                operationId = "op-5",
                localId = "local-1",
                watchId = "w-9",
                revision = 3,
                hour = HOUR_10,
                after = "3c6444",
            ),
        )

        mockWebServer.takeRequest().body.readUtf8() shouldBe
                """{"operationId":"op-5","localId":"local-1","watchId":"w-9","revision":3,"hour":$HOUR_10,"after":"3c6444"}"""
    }

    @Test
    fun `a by-aircraft page decodes with its defaults omitted`() = runTest {
        answer(
            """
            {
              "operationId": "op-1",
              "serverTime": ${HOUR_12 + 5_000},
              "from": $HOUR_10,
              "until": $HOUR_12,
              "maxGapMs": 300000,
              "hours": [
                {
                  "hour": $HOUR_10, "from": $HOUR_10, "until": $HOUR_11, "coverage": "full", "final": true,
                  "aircraft": [
                    {
                      "aircraftId": "3c6444",
                      "registration": "D-AIBA",
                      "aircraftType": "A319",
                      "category": "A3",
                      "runs": [{"kind": "callsign", "value": "DLH1", "startAt": ${HOUR_10 + 60_000}, "lastSeenAt": ${HOUR_11 - 1}}],
                      "segments": [
                        {"points": [
                          {"latitude": 50.0, "longitude": 8.0, "altitudeFeet": 3000.0, "observedAt": ${HOUR_10 + 60_000}},
                          {"latitude": 50.1, "longitude": 8.1, "observedAt": ${HOUR_11 + 30_000}}
                        ]}
                      ]
                    },
                    {"aircraftId": "4b1805", "runs": [{"kind": "squawk", "value": "7000", "startAt": $HOUR_10, "lastSeenAt": ${HOUR_10 + 1}}], "segments": []}
                  ]
                },
                {"hour": $HOUR_11, "from": $HOUR_11, "until": $HOUR_12, "coverage": "partial", "final": false, "aircraft": []}
              ],
              "usage": {"scope": "principal", "bucket": "VIEWING", "resetsAt": 1794614400000, "allowance": {"used": 4, "remaining": 36}}
            }
            """.trimIndent()
        )

        val response = endpoint.historyTracks(
            "token",
            HistoryTracksRequest(operationId = "op-1", aircraftIds = listOf("3c6444"), from = HOUR_10, until = HOUR_12),
        )

        response.operationId shouldBe "op-1"
        response.serverTime shouldBe HOUR_12 + 5_000
        response.maxGapMs shouldBe 300_000L
        response.clip.shouldBeNull()
        response.watchId.shouldBeNull()
        response.localId.shouldBeNull()
        response.revision.shouldBeNull()
        response.next.shouldBeNull()
        response.replayed shouldBe false
        response.usage shouldBe UsageUpdate(
            scope = "principal",
            bucket = "VIEWING",
            resetsAt = 1_794_614_400_000L,
            allowance = Allowance(used = 4, remaining = 36),
        )
        response.hours shouldBe listOf(
            HistoryTrackHour(
                hour = HOUR_10,
                from = HOUR_10,
                until = HOUR_11,
                coverage = HistoryHourStatus.COVERAGE_FULL,
                isFinal = true,
                aircraft = listOf(
                    HistoryTrackAircraft(
                        aircraftId = "3c6444",
                        registration = "D-AIBA",
                        aircraftType = "A319",
                        category = "A3",
                        runs = listOf(HistoryRunSpan("callsign", "DLH1", HOUR_10 + 60_000, HOUR_11 - 1)),
                        segments = listOf(
                            HistoryTrackSegment(
                                points = listOf(
                                    TrailPoint(50.0, 8.0, 3000.0, HOUR_10 + 60_000),
                                    TrailPoint(50.1, 8.1, null, HOUR_11 + 30_000),
                                ),
                                clippedStart = false,
                                clippedEnd = false,
                            ),
                        ),
                    ),
                    HistoryTrackAircraft(
                        aircraftId = "4b1805",
                        runs = listOf(HistoryRunSpan("squawk", "7000", HOUR_10, HOUR_10 + 1)),
                        segments = emptyList(),
                    ),
                ),
            ),
            HistoryTrackHour(
                hour = HOUR_11,
                from = HOUR_11,
                until = HOUR_12,
                coverage = HistoryHourStatus.COVERAGE_PARTIAL,
                isFinal = false,
                aircraft = emptyList(),
            ),
        )
    }

    @Test
    fun `an area page decodes its watch fields, clipped points, next and a replay`() = runTest {
        answer(
            """
            {
              "operationId": "op-4",
              "serverTime": ${HOUR_12 + 5_000},
              "from": $HOUR_10,
              "until": $HOUR_11,
              "maxGapMs": 300000,
              "clip": "watch",
              "watchId": "w-9",
              "localId": "local-1",
              "revision": 3,
              "hours": [
                {
                  "hour": $HOUR_10, "from": $HOUR_10, "until": $HOUR_11, "coverage": "full", "final": true,
                  "aircraft": [
                    {
                      "aircraftId": "3c6444",
                      "runs": [],
                      "segments": [
                        {"points": [
                          {"latitude": 50.0, "longitude": 8.0, "observedAt": ${HOUR_10 + 60_000}},
                          {"latitude": 50.1, "longitude": 8.1, "observedAt": ${HOUR_10 + 120_000}}
                        ], "clippedStart": true, "clippedEnd": true}
                      ]
                    }
                  ]
                }
              ],
              "next": {"hour": $HOUR_10, "afterAircraftId": "3c6444"},
              "replayed": true,
              "usage": {"scope": "principal", "bucket": "VIEWING", "resetsAt": 1794614400000, "allowance": {"used": 4, "remaining": 36}}
            }
            """.trimIndent()
        )

        val response = endpoint.historyAreaTracks(
            "token",
            HistoryAreaTracksRequest(operationId = "op-4", localId = "local-1", watchId = "w-9", revision = 3, hour = HOUR_10),
        )

        response.clip shouldBe HistoryTracksResponse.CLIP_WATCH
        response.watchId shouldBe "w-9"
        response.localId shouldBe "local-1"
        response.revision shouldBe 3
        response.replayed shouldBe true
        response.next shouldBe HistoryTracksCursor(hour = HOUR_10, afterAircraftId = "3c6444")
        val aircraft = response.hours.single().aircraft.single()
        aircraft.registration.shouldBeNull()
        aircraft.runs.shouldBeEmpty()
        val segment = aircraft.segments.single()
        segment.clippedStart shouldBe true
        segment.clippedEnd shouldBe true
        segment.points.map { it.observedAt } shouldBe listOf(HOUR_10 + 60_000, HOUR_10 + 120_000)
    }

    @Test
    fun `an aircraft's kind decodes as sent, absent as null and an unknown value without failing`() = runTest {
        answer(
            """
            {
              "operationId": "op-4",
              "serverTime": ${HOUR_12 + 5_000},
              "from": $HOUR_10,
              "until": $HOUR_11,
              "maxGapMs": 300000,
              "clip": "watch",
              "watchId": "w-9",
              "localId": "local-1",
              "revision": 3,
              "hours": [
                {
                  "hour": $HOUR_10, "from": $HOUR_10, "until": $HOUR_11, "coverage": "full", "final": true,
                  "aircraft": [
                    {"aircraftId": "3c6444", "kind": "helicopter", "runs": [], "segments": []},
                    {"aircraftId": "3c6445", "runs": [], "segments": []},
                    {"aircraftId": "3c6446", "kind": "zeppelin", "runs": [], "segments": []}
                  ]
                }
              ],
              "usage": {"scope": "principal", "bucket": "VIEWING", "resetsAt": 1794614400000, "allowance": {"used": 4, "remaining": 36}}
            }
            """.trimIndent()
        )

        val response = endpoint.historyAreaTracks(
            "token",
            HistoryAreaTracksRequest(operationId = "op-4", localId = "local-1", watchId = "w-9", revision = 3, hour = HOUR_10),
        )

        response.hours.single().aircraft.map { it.aircraftId to it.kind } shouldBe listOf(
            "3c6444" to "helicopter",
            "3c6445" to null,
            "3c6446" to "zeppelin",
        )
    }

    @Test
    fun `a by-aircraft page decodes an aircraft's kind`() = runTest {
        answer(
            EMPTY_PAGE.replace(
                "\"hours\": []",
                """"hours": [{"hour": $HOUR_10, "from": $HOUR_10, "until": $HOUR_11, "coverage": "full", "final": true,""" +
                        """ "aircraft": [{"aircraftId": "3c6444", "kind": "helicopter", "runs": [], "segments": []}]}]""",
            )
        )

        val response = endpoint.historyTracks(
            "token",
            HistoryTracksRequest(operationId = "op-1", aircraftIds = listOf("3c6444"), from = HOUR_10, until = HOUR_12),
        )

        response.hours.single().aircraft.single().kind shouldBe "helicopter"
    }

    @Test
    fun `a next at an hour's start decodes without an aircraft`() = runTest {
        answer(EMPTY_PAGE.replace("\"hours\": []", "\"hours\": [], \"next\": {\"hour\": $HOUR_11}"))

        val response = endpoint.historyTracks(
            "token",
            HistoryTracksRequest(operationId = "op-1", aircraftIds = listOf("3c6444"), from = HOUR_10, until = HOUR_12),
        )

        response.hours.shouldBeEmpty()
        response.next shouldBe HistoryTracksCursor(hour = HOUR_11, afterAircraftId = null)
    }

    @Test
    fun `an operation conflict comes back as its code`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setHeader("Content-Type", "application/problem+json")
                .setBody("""{"type": "about:blank", "title": "Problem", "status": 409, "code": "access_changed"}""")
        )

        val error = shouldThrow<ServerApiException> {
            endpoint.historyTracks(
                "token",
                HistoryTracksRequest(operationId = "op-1", aircraftIds = listOf("3c6444"), from = HOUR_10, until = HOUR_12),
            )
        }

        error.status shouldBe 409
        error.code shouldBe ServerCodes.ACCESS_CHANGED
    }

    companion object {
        /** 2026-11-15T10:00Z. */
        private const val HOUR_10 = 1_794_736_800_000L
        private const val HOUR_11 = HOUR_10 + 3_600_000L
        private const val HOUR_12 = HOUR_11 + 3_600_000L

        private val EMPTY_PAGE = """
            {
              "operationId": "op",
              "serverTime": $HOUR_12,
              "from": $HOUR_10,
              "until": $HOUR_12,
              "maxGapMs": 300000,
              "hours": [],
              "usage": {"scope": "principal", "bucket": "VIEWING", "resetsAt": 1794614400000, "allowance": {"used": 4, "remaining": 36}}
            }
        """.trimIndent()
    }
}

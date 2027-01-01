package eu.darken.apl.server.api

import eu.darken.apl.server.ServerModule
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class WatchListDtosTest : BaseTest() {

    private val json = ServerModule.serverJson()

    private fun eventsWith(aircraft: String?): WatchEvent {
        val aircraftField = aircraft?.let { ""","aircraft": $it""" } ?: ""
        val response = json.decodeFromString<WatchEventsResponse>(
            """
            {
              "serverTime": 1760000000000,
              "events": [
                {"seq": 7, "kind": "matched", "observedAt": 1759999990000, "watchId": "w-1", "localId": "local-1",
                 "revision": 2, "aircraftIds": ["3c65a3", "4b1805"], "totalMatching": 2, "callsign": "DLH4AB"$aircraftField}
              ],
              "cursor": 7,
              "hasMore": false,
              "listRevision": 3
            }
            """.trimIndent()
        )
        return response.events.single()
    }

    @Test
    fun `a matched event reads a full aircraft snapshot`() {
        val event = eventsWith(
            """
            {"registration": "D-AIBL", "aircraftType": "A319", "operator": "Lufthansa", "squawk": "7700",
             "emergency": "general", "altitudeFeet": 35012.6, "onGround": false, "groundSpeedKnots": 451.5,
             "verticalRateFeetPerMinute": -640.4, "trackDegrees": 271.3}
            """.trimIndent()
        )

        event.callsign shouldBe "DLH4AB"
        event.aircraft shouldBe WatchEventAircraft(
            registration = "D-AIBL",
            aircraftType = "A319",
            operator = "Lufthansa",
            squawk = "7700",
            emergency = "general",
            altitudeFeet = 35012.6,
            onGround = false,
            groundSpeedKnots = 451.5,
            verticalRateFeetPerMinute = -640.4,
            trackDegrees = 271.3,
        )
    }

    @Test
    fun `a matched event without an aircraft snapshot has none`() {
        val event = eventsWith(null)

        event.aircraftIds shouldBe listOf("3c65a3", "4b1805")
        event.aircraft.shouldBeNull()
    }

    @Test
    fun `a partial aircraft snapshot leaves the absent fields null`() {
        val event = eventsWith("""{"registration": "D-AIBL", "altitudeFeet": 0, "onGround": true}""")

        event.aircraft shouldBe WatchEventAircraft(registration = "D-AIBL", altitudeFeet = 0.0, onGround = true)
    }

    @Test
    fun `an aircraft snapshot with an unknown key decodes`() {
        val event = eventsWith("""{"registration": "D-AIBL", "category": "A3", "squawk": "1000"}""")

        event.aircraft shouldBe WatchEventAircraft(registration = "D-AIBL", squawk = "1000")
    }

    @Test
    fun `aircraft events read the aircraft, the reason and the cap, a presence event has none of them`() {
        val events = json.decodeFromString<WatchEventsResponse>(
            """
            {
              "serverTime": 1760000000000,
              "events": [
                {"seq": 8, "kind": "aircraft_matched", "observedAt": 1759999990000, "watchId": "w-1",
                 "localId": "local-1", "revision": 2, "aircraftId": "3c65a3", "callsign": "DLH4AB",
                 "aircraft": {"registration": "D-AIBL"}},
                {"seq": 9, "kind": "aircraft_unmatched", "observedAt": 1759999995000, "watchId": "w-1",
                 "localId": "local-1", "revision": 2, "aircraftId": "4b1805", "reason": "lost", "capReached": true},
                {"seq": 10, "kind": "matched", "observedAt": 1759999996000, "watchId": "w-1", "localId": "local-1",
                 "revision": 2, "aircraftIds": ["3c65a3"], "totalMatching": 1}
              ],
              "cursor": 10,
              "hasMore": false,
              "listRevision": 3
            }
            """.trimIndent()
        ).events

        events[0].apply {
            aircraftId shouldBe "3c65a3"
            reason.shouldBeNull()
            capReached.shouldBeNull()
            callsign shouldBe "DLH4AB"
            aircraft shouldBe WatchEventAircraft(registration = "D-AIBL")
        }
        events[1].apply {
            aircraftId shouldBe "4b1805"
            reason shouldBe "lost"
            capReached shouldBe true
        }
        events[2].apply {
            aircraftId.shouldBeNull()
            reason.shouldBeNull()
            capReached.shouldBeNull()
        }
    }
    private fun body(request: WatchUpsertRequest): String = json.encodeToString(WatchUpsertRequest.serializer(), request)

    @Test
    fun `legacy upsert bodies of the four kinds stay as they are`() {
        body(WatchUpsertRequest(type = "hex", value = "3C65A3")) shouldBe """{"type":"hex","value":"3C65A3"}"""
        body(WatchUpsertRequest(type = "callsign", value = "DLH123")) shouldBe """{"type":"callsign","value":"DLH123"}"""
        body(WatchUpsertRequest(type = "squawk", value = "7700")) shouldBe """{"type":"squawk","value":"7700"}"""
        body(WatchUpsertRequest(type = "location", latitude = 50.0, longitude = 8.5, radiusKm = 5.0)) shouldBe
                """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":5.0}"""
    }

    @Test
    fun `a legacy location body carries only the band sides it has`() {
        val area = WatchUpsertRequest(type = "location", latitude = 50.0, longitude = 8.5, radiusKm = 5.0)

        body(area.copy(minAltitudeFt = 1000)) shouldBe
                """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":5.0,"minAltitudeFt":1000}"""
        body(area.copy(maxAltitudeFt = 5000)) shouldBe
                """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":5.0,"maxAltitudeFt":5000}"""
        body(area.copy(minAltitudeFt = 1000, maxAltitudeFt = 5000)) shouldBe
                """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":5.0,"minAltitudeFt":1000,"maxAltitudeFt":5000}"""
    }

    @Test
    fun `a fractional radius is written with every digit`() {
        body(WatchUpsertRequest(type = "location", latitude = 50.0, longitude = 8.5, radiusKm = 3.333300048828125)) shouldBe
                """{"type":"location","latitude":50.0,"longitude":8.5,"radiusKm":3.333300048828125}"""
    }

    @Test
    fun `a legacy create carries its baseline and an edit its expected revision`() {
        body(WatchUpsertRequest(type = "hex", value = "3C65A3", baseline = "absent")) shouldBe
                """{"type":"hex","value":"3C65A3","baseline":"absent"}"""
        body(WatchUpsertRequest(type = "hex", value = "3C65A3", expectedWatchRevision = 3)) shouldBe
                """{"type":"hex","value":"3C65A3","expectedWatchRevision":3}"""
    }

    @Test
    fun `a filter body carries the canonical filter object and no legacy field`() {
        val filter = WatchFilter(squawk = listOf("7600", "7700"), area = WatchFilter.Area(50.03, 8.57, 25.0))

        val create = body(WatchUpsertRequest(filter = WatchFilterCodec.canonicalObject(filter), baseline = "present"))
        val edit = body(WatchUpsertRequest(filter = WatchFilterCodec.canonicalObject(filter), expectedWatchRevision = 2))

        create shouldBe
                """{"filter":{"squawk":["7600","7700"],"area":{"latitude":50.03,"longitude":8.57,"radiusKm":25.0}},"baseline":"present"}"""
        edit shouldBe
                """{"filter":{"squawk":["7600","7700"],"area":{"latitude":50.03,"longitude":8.57,"radiusKm":25.0}},"expectedWatchRevision":2}"""
        edit shouldContain "\"filter\":${WatchFilterCodec.encodeCanonical(filter)},"
    }

    @Test
    fun `a filter watch reads its filter, breadth and enabled state`() {
        val watch = json.decodeFromString<WatchListWatch>(
            """
            {"localId": "local-1", "watchId": "w-1", "type": "filter", "filter": {"squawk": ["7700"], "military": true},
             "revision": 1, "status": "active", "createdAt": 1, "updatedAt": 2, "presence": "unknown", "eventSeq": 0,
             "backfill": "done", "enabled": true,
             "breadth": {"state": "too_broad", "cause": "candidates", "candidates": 1234, "candidateLimit": 1000}}
            """.trimIndent()
        )

        watch.type shouldBe "filter"
        watch.value.shouldBeNull()
        watch.enabled shouldBe true
        watch.filter shouldBe buildJsonObject {
            put("squawk", JsonArray(listOf(JsonPrimitive("7700"))))
            put("military", JsonPrimitive(true))
        }
        watch.breadth shouldBe WatchListBreadth(state = "too_broad", cause = "candidates", candidates = 1234, candidateLimit = 1000)
    }

    @Test
    fun `a legacy watch has no breadth and a rollup without countCapped is not capped`() {
        val watch = json.decodeFromString<WatchListWatch>(
            """
            {"localId": "local-1", "watchId": "w-1", "type": "hex", "value": "3C65A3", "revision": 1, "status": "active",
             "createdAt": 1, "updatedAt": 2, "presence": "unknown", "eventSeq": 0, "backfill": "done"}
            """.trimIndent()
        )
        watch.breadth.shouldBeNull()
        watch.filter.shouldBeNull()
        watch.enabled.shouldBeNull()

        val rollup = """{"seq": 1, "watchId": "w-1", "localId": "local-1", "revision": 1, "hour": 0, "source": "live",
            "evaluationBasis": "recent_messages", "aircraftCount": 3, "coverage": "full", "final": true}"""
        json.decodeFromString<WatchRollup>(rollup).countCapped shouldBe false
        json.decodeFromString<WatchRollup>(rollup.replace("\"final\": true", "\"final\": true, \"countCapped\": true"))
            .countCapped shouldBe true
    }

    @Test
    fun `an hour page without listed and capped is not capped, one with them reads both`() {
        val page = """{"serverTime": 1, "watchId": "w-1", "localId": "local-1", "revision": 1, "hour": 0,
            "evaluationBasis": "estimated_path", "coverage": "full", "final": true, "aircraft": []}"""
        json.decodeFromString<WatchHourAircraftResponse>(page).apply {
            listed.shouldBeNull()
            capped shouldBe false
        }
        json.decodeFromString<WatchHourAircraftResponse>(page.replace("\"final\": true", "\"final\": true, \"listed\": 7, \"capped\": true"))
            .apply {
                listed shouldBe 7
                capped shouldBe true
            }
    }
}

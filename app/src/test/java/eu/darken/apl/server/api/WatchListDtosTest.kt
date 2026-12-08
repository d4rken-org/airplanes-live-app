package eu.darken.apl.server.api

import eu.darken.apl.server.ServerModule
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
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
}

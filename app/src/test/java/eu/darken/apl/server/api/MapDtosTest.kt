package eu.darken.apl.server.api

import eu.darken.apl.server.ServerModule
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapDtosTest : BaseTest() {

    private val json = ServerModule.serverJson()

    @Test
    fun `a map aircraft without label data has neither registration nor airline`() {
        val aircraft = json.decodeFromString<MapAircraft>(
            """{"id": "3c65a3", "position": {"latitude": 50.0, "longitude": 8.0}}"""
        )

        aircraft.registration.shouldBeNull()
        aircraft.airline.shouldBeNull()
    }

    @Test
    fun `a map aircraft reads its registration and airline`() {
        val aircraft = json.decodeFromString<MapAircraft>(
            """
            {"id": "3c65a3", "position": {"latitude": 50.0, "longitude": 8.0},
             "registration": "D-AIBL", "airline": {"designator": "DLH", "name": "Lufthansa"}}
            """.trimIndent()
        )

        aircraft.registration shouldBe "D-AIBL"
        aircraft.airline shouldBe AircraftAirline(designator = "DLH", name = "Lufthansa")
    }

    @Test
    fun `a map request without label fields sends no label fields`() {
        json.encodeToString(MapRequest.serializer(), MapRequest(49.0, 51.0, 7.0, 9.0)) shouldNotContain "labelFields"
    }

    @Test
    fun `a map request carries the requested label fields`() {
        val body = json.encodeToString(
            MapRequest.serializer(),
            MapRequest(49.0, 51.0, 7.0, 9.0, labelFields = listOf("registration", "airline")),
        )

        body shouldContain "\"labelFields\":[\"registration\",\"airline\"]"
    }
}

package eu.darken.apl.server.api

import eu.darken.apl.server.ServerModule
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class TrailPointDtoTest : BaseTest() {

    private val json = ServerModule.serverJson()

    private fun decode(body: String): TrailPoint = json.decodeFromString(TrailPoint.serializer(), body)

    @Test
    fun `a history point reported on the ground is on the ground`() {
        decode("""{"latitude": 50.0, "longitude": 8.0, "observedAt": 1000, "onGround": true}""") shouldBe
            TrailPoint(50.0, 8.0, null, 1000, onGround = true)
    }

    @Test
    fun `a history point with a barometric altitude is airborne`() {
        decode("""{"latitude": 50.0, "longitude": 8.0, "altitudeFeet": 35000.0, "observedAt": 1000, "onGround": false}""") shouldBe
            TrailPoint(50.0, 8.0, 35_000.0, 1000, onGround = false)
    }

    @Test
    fun `a history point without a ground state is unknown`() {
        decode("""{"latitude": 50.0, "longitude": 8.0, "altitudeFeet": 1200.0, "observedAt": 1000}""") shouldBe
            TrailPoint(50.0, 8.0, 1_200.0, 1000, onGround = null)
        decode("""{"latitude": 50.0, "longitude": 8.0, "observedAt": 1000, "onGround": null}""") shouldBe
            TrailPoint(50.0, 8.0, null, 1000, onGround = null)
    }

    @Test
    fun `a ground point keeps its geometric altitude`() {
        decode("""{"latitude": 50.0, "longitude": 8.0, "altitudeFeet": 400.0, "observedAt": 1000, "onGround": true}""") shouldBe
            TrailPoint(50.0, 8.0, 400.0, 1000, onGround = true)
    }

    @Test
    fun `track segment points carry their ground state`() {
        val segment = json.decodeFromString(
            HistoryTrackSegment.serializer(),
            """
            {"points": [
              {"latitude": 50.0, "longitude": 8.0, "observedAt": 1000, "onGround": true},
              {"latitude": 50.1, "longitude": 8.0, "altitudeFeet": 1500.0, "observedAt": 2000, "onGround": false},
              {"latitude": 50.2, "longitude": 8.0, "observedAt": 3000}
            ]}
            """.trimIndent()
        )

        segment.points.map { it.onGround } shouldBe listOf(true, false, null)
    }

    @Test
    fun `a selected trail point has no ground state`() {
        val response = json.decodeFromString(
            MapResponse.serializer(),
            """
            {
              "serverTime": 2000,
              "metadata": {"sourceTime": 2000, "fetchedAt": 2000, "expiresAt": 3000, "complete": true, "stale": false},
              "aircraft": [],
              "capped": false,
              "usage": {"scope": "principal", "bucket": "VIEWING", "resetsAt": 5000, "allowance": {"used": 1, "remaining": 9}},
              "selectedTrail": [{"latitude": 50.0, "longitude": 8.0, "altitudeFeet": 35000.0, "observedAt": 1000}]
            }
            """.trimIndent()
        )

        response.selectedTrail shouldBe listOf(TrailPoint(50.0, 8.0, 35_000.0, 1000, onGround = null))
    }
}

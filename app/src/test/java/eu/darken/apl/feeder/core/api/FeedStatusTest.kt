package eu.darken.apl.feeder.core.api

import eu.darken.apl.common.serialization.SerializationModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.util.UUID

class FeedStatusTest : BaseTest() {

    private val json: Json = SerializationModule().json()

    private val uuidA = "235c2662-9fbe-40db-a295-e42349e924a4"
    private val uuidB = "0199a1f2-1111-7000-8000-b2c3d4e5f6a7"

    /** Each shape a broken uuid arrived in or could; the empty entry leaves the field out. */
    private val unusable = listOf(""""uuid": "",""", """"uuid": "   ",""", """"uuid": "not-a-uuid",""", """"uuid": null,""", "")

    private fun body(beastUuid: String, mlatUuid: String) = """
        {
          "host": "203.0.113.7",
          "beast_clients": [
            {"uuid": "$uuidA", "host": "10.0.0.2"},
            {$beastUuid "host": "10.0.0.3"}
          ],
          "mlat_clients": [
            {"uuid": "$uuidA", "user": "someone", "lat": 50.8, "lon": 6.06},
            {$mlatUuid "user": "other", "lat": 1.0, "lon": 2.0}
          ]
        }
    """.trimIndent()

    @Test
    fun `an unusable beast uuid reads as null and keeps the other entries`() {
        unusable.forEach { shape ->
            val status = json.decodeFromString(FeedStatus.serializer(), body(shape, """"uuid": "$uuidB","""))

            withClue(shape) {
                status.beastClients.map { it.uuid } shouldBe listOf(UUID.fromString(uuidA), null)
                status.beastClients[1].host shouldBe "10.0.0.3"
                status.mlatClients.map { it.uuid } shouldBe listOf(UUID.fromString(uuidA), UUID.fromString(uuidB))
            }
        }
    }

    @Test
    fun `an unusable mlat uuid reads as null and keeps the other entries`() {
        unusable.forEach { shape ->
            val status = json.decodeFromString(FeedStatus.serializer(), body(""""uuid": "$uuidB",""", shape))

            withClue(shape) {
                status.mlatClients.map { it.uuid } shouldBe listOf(UUID.fromString(uuidA), null)
                status.mlatClients[1].user shouldBe "other"
                status.beastClients.map { it.uuid } shouldBe listOf(UUID.fromString(uuidA), UUID.fromString(uuidB))
            }
        }
    }

    @Test
    fun `an uppercase uuid is read`() {
        val upper = """"uuid": "${uuidB.uppercase()}","""

        val status = json.decodeFromString(FeedStatus.serializer(), body(upper, upper))

        status.beastClients[1].uuid shouldBe UUID.fromString(uuidB)
        status.mlatClients[1].uuid shouldBe UUID.fromString(uuidB)
    }

    @Test
    fun `other malformed fields still fail`() {
        val missingHost = body(""""uuid": "$uuidB",""", """"uuid": "$uuidB",""")
            .replace("""{"uuid": "$uuidB", "host": "10.0.0.3"}""", """{"uuid": "$uuidB"}""")

        shouldThrow<SerializationException> {
            json.decodeFromString(FeedStatus.serializer(), missingHost)
        }
    }
}

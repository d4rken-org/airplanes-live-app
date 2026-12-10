package eu.darken.apl.feeder.core.api

import eu.darken.apl.common.serialization.SerializationModule
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.util.UUID

class FeedInfosTest : BaseTest() {

    private val json: Json = SerializationModule().json()

    /** Trimmed capture of a live `GET /feed?id=...` answer. */
    private val live = """
        {
          "beast_clients": [
            {
              "uuid": "235c2662-9fbe-40db-a295-e42349e924a4",
              "host": "198.51.100.7", "port": 12345, "ingest_id": "in-1",
              "avg_kbit_s": 12.5, "conn_time": 3600, "msgs_s": 42.5, "pos_s": 1.25,
              "reduce": 1, "rtt": 30, "pos": 17
            }
          ],
          "mlat_clients": [
            {
              "uuid": "235c2662-9fbe-40db-a295-e42349e924a4",
              "user": "T-EDKA146", "privacy": false,
              "host": "198.51.100.7", "port": 23456, "ingest_id": "in-1",
              "lat": 50.8, "lon": 6.06, "alt": 180.0,
              "message_rate": 3.5, "peer_count": 12, "bad_sync_timeout": 0,
              "outlier_percent": 0.2,
              "bad_peer_list": [],
              "sync_interest": ["471dc1"],
              "mlat_interest": ["3c65a3"]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `a live feed answer deserializes`() {
        val infos = json.decodeFromString(FeedInfos.serializer(), live)

        infos.beast.single().apply {
            uuid shouldBe UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")
            messageRate shouldBe 42.5
            positions shouldBe 17
            avgKBitsPerSecond shouldBe 12.5
        }
        infos.mlat.single().apply {
            user shouldBe "T-EDKA146"
            messageRate shouldBe 3.5
            peerCount shouldBe 12
            outlierPercent shouldBe 0.2f
            syncInterest shouldBe listOf("471dc1")
        }
    }

    @Test
    fun `stats survive whatever shape an unread field arrives in`() {
        // Nothing reads bad_peer_list, so no shape it arrives in may cost us the stats alongside it
        val shapes = listOf(
            """"bad_peer_list": [],""",
            """"bad_peer_list": ["a1b2c3", "d4e5f6"],""",
            """"bad_peer_list": "a1b2c3",""",
            """"bad_peer_list": null,""",
            """"bad_peer_list": [{"peer": "a1b2c3"}],""",
            "",
        )

        shapes.forEach { shape ->
            val body = live.replace(""""bad_peer_list": [],""", shape)

            val infos = json.decodeFromString(FeedInfos.serializer(), body)

            withClue(shape) { infos.mlat.single().peerCount shouldBe 12 }
        }
    }

    @Test
    fun `an unusable uuid reads as null and keeps the stats and the label`() {
        val uuid = """"uuid": "235c2662-9fbe-40db-a295-e42349e924a4","""
        val shapes = listOf(""""uuid": "",""", """"uuid": "   ",""", """"uuid": "not-a-uuid",""", """"uuid": null,""", "")

        shapes.forEach { shape ->
            val beastBroken = json.decodeFromString(FeedInfos.serializer(), live.replaceFirst(uuid, shape))
            val mlatBroken = json.decodeFromString(FeedInfos.serializer(), live.replaceLast(uuid, shape))

            withClue(shape) {
                beastBroken.beast.single().uuid shouldBe null
                beastBroken.beast.single().messageRate shouldBe 42.5
                beastBroken.mlat.single().uuid shouldBe UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")
                mlatBroken.mlat.single().uuid shouldBe null
                mlatBroken.mlat.single().user shouldBe "T-EDKA146"
                mlatBroken.beast.single().uuid shouldBe UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")
            }
        }
    }

    @Test
    fun `an uppercase uuid is read`() {
        val body = live.replace("235c2662-9fbe-40db-a295-e42349e924a4", "235C2662-9FBE-40DB-A295-E42349E924A4")

        val infos = json.decodeFromString(FeedInfos.serializer(), body)

        infos.beast.single().uuid shouldBe UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")
        infos.mlat.single().uuid shouldBe UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")
    }

    private fun String.replaceLast(old: String, new: String): String {
        val index = lastIndexOf(old)
        return substring(0, index) + new + substring(index + old.length)
    }
}

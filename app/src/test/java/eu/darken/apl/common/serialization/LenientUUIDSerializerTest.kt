package eu.darken.apl.common.serialization

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.util.UUID

class LenientUUIDSerializerTest : BaseTest() {

    private val json: Json = SerializationModule().json()

    private val valid = UUID.fromString("235c2662-9fbe-40db-a295-e42349e924a4")

    @Serializable
    data class Lenient(
        @Serializable(with = LenientUUIDSerializer::class) @SerialName("uuid") val uuid: UUID? = null,
        @SerialName("name") val name: String,
    )

    @Serializable
    data class Strict(
        @Contextual @SerialName("uuid") val uuid: UUID,
    )

    @Test
    fun `unusable values read as null`() {
        val values = listOf("\"\"", "\"   \"", "\"not-a-uuid\"", "null")

        values.forEach { value ->
            val decoded = json.decodeFromString(Lenient.serializer(), """{"uuid": $value, "name": "a"}""")

            withClue(value) { decoded shouldBe Lenient(uuid = null, name = "a") }
        }
    }

    @Test
    fun `a missing value reads as null`() {
        json.decodeFromString(Lenient.serializer(), """{"name": "a"}""") shouldBe Lenient(uuid = null, name = "a")
    }

    @Test
    fun `an uppercase or padded uuid is read`() {
        listOf(valid.toString().uppercase(), " $valid ").forEach { value ->
            val decoded = json.decodeFromString(Lenient.serializer(), """{"uuid": "$value", "name": "a"}""")

            withClue(value) { decoded.uuid shouldBe valid }
        }
    }

    @Test
    fun `round trip`() {
        listOf(Lenient(uuid = valid, name = "a"), Lenient(uuid = null, name = "a")).forEach { value ->
            val encoded = json.encodeToString(Lenient.serializer(), value)

            withClue(encoded) { json.decodeFromString(Lenient.serializer(), encoded) shouldBe value }
        }

        json.encodeToString(LenientUUIDSerializer, valid) shouldBe "\"$valid\""
        json.decodeFromString(LenientUUIDSerializer, "\"$valid\"") shouldBe valid
        json.encodeToString(LenientUUIDSerializer, null) shouldBe "null"
        json.decodeFromString(LenientUUIDSerializer, "null") shouldBe null
    }

    @Test
    fun `the shared uuid serializer stays strict`() {
        shouldThrow<IllegalArgumentException> {
            json.decodeFromString(Strict.serializer(), """{"uuid": ""}""")
        }
        json.decodeFromString(Strict.serializer(), """{"uuid": "$valid"}""").uuid shouldBe valid
    }
}

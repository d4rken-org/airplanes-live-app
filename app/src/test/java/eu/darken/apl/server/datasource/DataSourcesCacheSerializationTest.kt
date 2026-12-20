package eu.darken.apl.server.datasource

import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.LicenceDto
import io.kotest.matchers.shouldBe
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class DataSourcesCacheSerializationTest : BaseTest() {

    private val json = SerializationModule().json()
    private val serializer = ListSerializer(DataSourceDto.serializer())

    private val sources = listOf(
        DataSourceDto(
            id = "a",
            name = "A",
            url = "https://a.example",
            licence = LicenceDto(name = "CC BY 4.0", url = "https://l.example"),
            notice = "N",
            supplies = "S",
        ),
        DataSourceDto(
            id = "b",
            name = "B",
            url = "https://b.example",
            licence = null,
            notice = null,
            supplies = "T",
        ),
    )

    @Test
    fun `cached sources round trip`() {
        json.decodeFromString(serializer, json.encodeToString(serializer, sources)) shouldBe sources
    }

    @Test
    fun `the stored form decodes`() {
        json.decodeFromString(serializer, STORED) shouldBe sources
    }

    @Test
    fun `sources are stored in the pinned form`() {
        json.encodeToString(serializer, sources) shouldBe STORED
    }

    companion object {
        private const val STORED = """[{"id":"a","name":"A","url":"https://a.example","licence":{"name":"CC BY 4.0","url":"https://l.example"},"notice":"N","supplies":"S"},{"id":"b","name":"B","url":"https://b.example","supplies":"T"}]"""
    }
}

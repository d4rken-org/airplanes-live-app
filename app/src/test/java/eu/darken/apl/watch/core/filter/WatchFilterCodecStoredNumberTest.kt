package eu.darken.apl.watch.core.filter

import eu.darken.apl.watch.core.filter.WatchFilterCodec.StoredResult
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class WatchFilterCodecStoredNumberTest : BaseTest() {

    private fun opaqueRawOf(text: String): String? =
        (WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION) as? StoredResult.Opaque)?.raw

    @Test
    fun `a number that only equals its re-encoding after rounding to a Double stays opaque`() {
        // 50.030000000000001 rounds to the Double 50.03, which encodes as "50.03": not the stored text
        val text = """{"area":{"latitude":50.030000000000001,"longitude":8.57,"radiusKm":25}}"""
        withClue("decodeStored($text) = ${WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION)}") {
            opaqueRawOf(text) shouldBe text
        }
    }

    @Test
    fun `a nonzero number that underflows to zero stays opaque`() {
        val text = """{"area":{"latitude":1e-400,"longitude":8.57,"radiusKm":25}}"""
        withClue("decodeStored($text) = ${WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION)}") {
            opaqueRawOf(text) shouldBe text
        }
    }

    @Test
    fun `numbers with the same decimal value in another notation stay decoded`() {
        listOf("25", "25.0", "2.5e1").forEach { radius ->
            val text = """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":$radius}}"""
            withClue(text) {
                val decoded = WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION) as? StoredResult.Decoded
                decoded?.filter?.area shouldBe WatchFilter.Area(50.03, 8.57, 25.0)
            }
        }
    }
}

package eu.darken.apl.watch.core.filter

import eu.darken.apl.watch.core.filter.WatchFilterCodec.StoredResult
import eu.darken.apl.watch.core.filter.WatchFilterCodec.StrictResult
import eu.darken.apl.watch.core.filter.WatchFilterVectors.dynamicCases
import eu.darken.apl.watch.core.filter.WatchFilterVectors.expect
import eu.darken.apl.watch.core.filter.WatchFilterVectors.expectedError
import eu.darken.apl.watch.core.filter.WatchFilterVectors.summary
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import testhelper.BaseTest

class WatchFilterCodecTest : BaseTest() {

    private fun StrictResult.summary(): String = when (this) {
        is StrictResult.Valid -> "filter=${WatchFilterCodec.encodeCanonical(filter)} " +
            "canonical=${WatchFilterCodec.encodeDefinition(filter)}"

        is StrictResult.Invalid -> error.summary()
    }

    // `lacks` is ignored: tier eligibility comes from the server's access policy, not from the app.
    @TestFactory
    fun `strict decode matches filters vectors`(): List<DynamicTest> = dynamicCases("filters.json") { case ->
        val expect = case.expect()
        val expected = expect.expectedError()
            ?: "filter=${expect.getValue("filter")} canonical=${expect.getValue("canonical").jsonPrimitive.content}"

        WatchFilterCodec.decodeStrict(case.getValue("input").jsonPrimitive.content).summary() shouldBe expected
    }

    @TestFactory
    fun `stored decode keeps every canonical vector filter`(): List<DynamicTest> =
        dynamicCases("filters.json", where = { it.expect()["filter"] != null }) { case ->
            val text = case.expect().getValue("filter").toString()
            val result = WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION)
            (result as? StoredResult.Decoded)?.filter?.let(WatchFilterCodec::encodeCanonical) shouldBe text
        }

    @Test
    fun `stored decode keeps what this build can't represent opaque`() {
        val area = """"area":{"latitude":50.03,"longitude":8.57,"radiusKm":25.0}"""
        val cases = listOf(
            """{"area":{"latitude":50.03,"longitude":8.57,"radiusKm":25.0,"radius":5}}""" to
                StoredResult.Cause.NOT_REPRESENTABLE,
            """{$area,"altitudeFt":{"min":0,"maximum":5000}}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"hex":["3C6444"],"registration":"DABCD"}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"hex":["3C6444"],"registration":null}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"hex":["3C6444"],"military":false}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"hex":[]}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"squawk":[7700]}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"squawk":["7700",null]}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"squawk":"7700"}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"military":"true"}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"area":{"latitude":"50.03","longitude":8.57,"radiusKm":25.0}}""" to
                StoredResult.Cause.NOT_REPRESENTABLE,
            """{"area":{"latitude":50.03,"longitude":8.57}}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{$area,"altitudeFt":{"min":5000.0}}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{$area,"altitudeFt":{}}""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """[{"hex":["3C6444"]}]""" to StoredResult.Cause.NOT_REPRESENTABLE,
            """{"hex":["3C6444"]""" to StoredResult.Cause.MALFORMED_JSON,
            """not json""" to StoredResult.Cause.MALFORMED_JSON,
        )
        cases.forEach { (text, cause) ->
            withClue(text) {
                WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION) shouldBe
                    StoredResult.Opaque(text, cause)
            }
        }
    }

    @Test
    fun `stored decode of a newer format version is opaque`() {
        val text = """{"hex":["3C6444"]}"""
        WatchFilterCodec.decodeStored(text, 2) shouldBe StoredResult.Opaque(text, StoredResult.Cause.UNSUPPORTED_FORMAT)
    }

    @Test
    fun `stored decode normalizes without validating values`() {
        val cases = listOf(
            """{"hex":[" 3c6444","3C6444"],"callsign":null,"area":{"latitude":50,"longitude":8,"radiusKm":25}}""" to
                WatchFilter(hex = listOf("3C6444"), area = WatchFilter.Area(50.0, 8.0, 25.0)),
            """{"squawk":["8888"]}""" to WatchFilter(squawk = listOf("8888")),
            """{"area":{"latitude":50.0,"longitude":8.0,"radiusKm":1000.0}}""" to
                WatchFilter(area = WatchFilter.Area(50.0, 8.0, 1000.0)),
            """{"category":["A7"],"altitudeFt":{"min":null,"max":3000}}""" to
                WatchFilter(category = listOf("A7"), altitudeFt = WatchFilter.AltitudeBand(max = 3000)),
        )
        cases.forEach { (text, filter) ->
            withClue(text) {
                WatchFilterCodec.decodeStored(text, WatchFilterCodec.FORMAT_VERSION) shouldBe
                    StoredResult.Decoded(filter)
            }
        }
    }
}

package eu.darken.apl.watch.core.filter

import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.filter.LegacyWatchFilter.DefinitionResult
import eu.darken.apl.watch.core.filter.WatchFilterVectors.cases
import eu.darken.apl.watch.core.filter.WatchFilterVectors.dynamicCases
import eu.darken.apl.watch.core.filter.WatchFilterVectors.expect
import eu.darken.apl.watch.core.filter.WatchFilterVectors.expectedError
import eu.darken.apl.watch.core.filter.WatchFilterVectors.name
import eu.darken.apl.watch.core.filter.WatchFilterVectors.summary
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import testhelper.BaseTest

class LegacyWatchFilterTest : BaseTest() {

    private fun DefinitionResult.summary(): String = when (this) {
        is DefinitionResult.Legacy -> "shape=legacy filter=${WatchFilterCodec.encodeCanonical(filter)}"
        is DefinitionResult.Filter -> "shape=filter filter=${WatchFilterCodec.encodeCanonical(filter)}"
        is DefinitionResult.Invalid -> error.summary()
        DefinitionResult.UnmappableLegacy -> "unmappable"
    }

    private fun JsonObject.definition(): JsonObject = getValue("definition").jsonObject

    private fun JsonObject.isLegacy(): Boolean = expect()["shape"]?.jsonPrimitive?.content == "legacy"

    private fun JsonObject.expectedFilter(): WatchFilter =
        (WatchFilterCodec.decodeStrict(expect().getValue("filter")) as WatchFilterCodec.StrictResult.Valid).filter

    @TestFactory
    fun `definitions match the vectors`(): List<DynamicTest> = dynamicCases("definitions.json") { case ->
        val expect = case.expect()
        val expected = expect.expectedError()
            ?: "shape=${expect.getValue("shape").jsonPrimitive.content} filter=${expect.getValue("filter")}"

        LegacyWatchFilter.decodeDefinition(case.definition()).summary() shouldBe expected
    }

    // The app's own uploads must come back byte for byte, so its legacy identity survives a migration.
    @TestFactory
    fun `app legacy definitions come back from their filter`(): List<DynamicTest> =
        dynamicCases("definitions.json", where = { it.isLegacy() && it.name.startsWith("app ") }) { case ->
            val definition = Json.decodeFromJsonElement(WatchDefinition.serializer(), case.definition())
            LegacyWatchFilter.definitionOf(case.expectedFilter()) shouldBe definition
        }

    @TestFactory
    fun `legacy vector filters round-trip through a legacy definition`(): List<DynamicTest> =
        dynamicCases("definitions.json", where = { it.isLegacy() }) { case ->
            val filter = case.expectedFilter()
            LegacyWatchFilter.definitionOf(filter)?.let(LegacyWatchFilter::of) shouldBe filter
        }

    @Test
    fun `filters a legacy definition can't express have none`() {
        val area = WatchFilter.Area(50.03, 8.57, 25.0)
        val filters = listOf(
            WatchFilter(squawk = listOf("7600", "7700")),
            WatchFilter(hex = listOf("3C6444", "3C6445")),
            WatchFilter(hex = listOf("3C6444"), callsign = listOf("DLH400")),
            WatchFilter(squawk = listOf("7700"), area = area),
            WatchFilter(hex = listOf("3C6444"), aircraftType = listOf("A388")),
            WatchFilter(hex = listOf("3C6444"), category = listOf("A7")),
            WatchFilter(airline = listOf("DLH")),
            WatchFilter(aircraftType = listOf("A388")),
            WatchFilter(military = true),
            WatchFilter(area = area, military = true),
            WatchFilter(hex = listOf("3C6444"), altitudeFt = WatchFilter.AltitudeBand(min = 0)),
            WatchFilter(altitudeFt = WatchFilter.AltitudeBand(min = 0, max = 5000)),
            WatchFilter(),
        )
        filters.forEach { filter ->
            withClue(filter) { LegacyWatchFilter.definitionOf(filter) shouldBe null }
        }
    }

    @Test
    fun `filters a legacy definition expresses`() {
        val cases = listOf(
            WatchFilter(hex = listOf("~A1B2C3")) to WatchDefinition(type = "hex", value = "~A1B2C3"),
            WatchFilter(callsign = listOf("DLH400")) to WatchDefinition(type = "callsign", value = "DLH400"),
            WatchFilter(squawk = listOf("7700")) to WatchDefinition(type = "squawk", value = "7700"),
            WatchFilter(area = WatchFilter.Area(50.03, 8.57, 25.0)) to
                WatchDefinition(type = "location", latitude = 50.03, longitude = 8.57, radiusKm = 25.0),
            WatchFilter(
                area = WatchFilter.Area(50.03, 8.57, 25.0),
                altitudeFt = WatchFilter.AltitudeBand(max = 3000),
            ) to WatchDefinition(
                type = "location",
                latitude = 50.03,
                longitude = 8.57,
                radiusKm = 25.0,
                maxAltitudeFt = 3000,
            ),
        )
        cases.forEach { (filter, definition) ->
            withClue(filter) { LegacyWatchFilter.definitionOf(filter) shouldBe definition }
        }
    }

    @Test
    fun `location radius metres survive the trip through km`() {
        listOf(3333.3f, 2500.7f, 1234.5f, 100.1f, 2000f, 25000f, 250000f).forEach { metres ->
            val radiusKm = metres / 1000.0
            withClue(metres) { (radiusKm * 1000).toFloat() shouldBe metres }
        }
    }

    @Test
    fun `app location vectors carry the Float metres divided by 1000`() {
        val metresByCase = mapOf(
            "app location from 3333.3f metres" to 3333.3f,
            "app location from 25000f metres with a band" to 25000f,
            "app location from 2500.7f metres with a minimum" to 2500.7f,
            "app location from 1234.5f metres with a maximum" to 1234.5f,
            "app location from 100.1f metres" to 100.1f,
            "app location from 250000f metres" to 250000f,
        )
        val cases = cases("definitions.json").associateBy { it.name }
        metresByCase.forEach { (name, metres) ->
            val radiusKm = cases.getValue(name).definition().getValue("radiusKm").jsonPrimitive.double
            withClue(name) { radiusKm shouldBe metres / 1000.0 }
        }
    }
}

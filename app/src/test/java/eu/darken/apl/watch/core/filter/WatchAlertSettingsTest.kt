package eu.darken.apl.watch.core.filter

import eu.darken.apl.watch.core.filter.WatchAlertSettings.AircraftEvent
import eu.darken.apl.watch.core.filter.WatchFilterVectors.dynamicCases
import eu.darken.apl.watch.core.filter.WatchFilterVectors.expect
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import testhelper.BaseTest

class WatchAlertSettingsTest : BaseTest() {

    @TestFactory
    fun `alert settings match the vectors`(): List<DynamicTest> = dynamicCases("alert-settings.json") { case ->
        val expected = case.expect()["settings"]?.let { "settings=$it" } ?: "invalid"
        val actual = WatchAlertSettings.decode(case.getValue("input").jsonPrimitive.content)
            ?.let { "settings=${it.encode()}" }
            ?: "invalid"
        actual shouldBe expected
    }

    @Test
    fun `encoding sorts by wire value`() {
        WatchAlertSettings(setOf(AircraftEvent.MATCHED, AircraftEvent.LOST, AircraftEvent.LEFT)).encode() shouldBe
            """{"aircraftEvents":["left","lost","matched"]}"""
        WatchAlertSettings().encode() shouldBe """{"aircraftEvents":[]}"""
    }
}

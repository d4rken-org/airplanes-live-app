package eu.darken.apl.map.core.overlay

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class WindLevelsTest : BaseTest() {

    private val levels = listOf("sfc", "fl100", "fl180", "fl340")

    @Test
    fun `the band changes at whole zoom steps`() {
        mapOf(
            0.0 to "fl340",
            5.0 to "fl340",
            5.99 to "fl340",
            6.0 to "fl180",
            7.0 to "fl180",
            7.99 to "fl180",
            8.0 to "fl100",
            9.0 to "fl100",
            9.99 to "fl100",
            10.0 to "sfc",
            13.4 to "sfc",
        ).forEach { (zoom, band) ->
            withClue("zoom $zoom") { windBand(zoom) shouldBe band }
        }
    }

    @Test
    fun `a band the catalog lists is shown`() {
        levels.forEach { resolveWindBand(it, levels, defaultLevel = "fl180") shouldBe it }
    }

    @Test
    fun `a band the catalog doesn't list falls back to the catalog's default`() {
        resolveWindBand("sfc", listOf("fl100", "fl180", "fl340"), defaultLevel = "fl180") shouldBe "fl180"
    }

    @Test
    fun `without a listed default a missing band falls back to the catalog's first level`() {
        resolveWindBand("sfc", listOf("fl180", "fl340"), defaultLevel = "fl390") shouldBe "fl180"
        resolveWindBand("sfc", listOf("fl180", "fl340"), defaultLevel = null) shouldBe "fl180"
    }

    @Test
    fun `no level without catalog levels`() {
        resolveWindBand("fl340", emptyList(), defaultLevel = "fl340") shouldBe null
    }
}

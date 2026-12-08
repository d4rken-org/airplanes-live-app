package eu.darken.apl.map.ui

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class GlanceRegistrationCountryTest : BaseTest() {

    private val irishFlag = "🇮🇪"

    @Test
    fun `registration and country show the flag before the country`() {
        glanceRegistrationCountry("EI-ABC", "Ireland", irishFlag) shouldBe GlanceLineText(
            visible = "EI-ABC · $irishFlag Ireland",
            spoken = "EI-ABC · Ireland",
        )
    }

    @Test
    fun `a country alone has no leading separator`() {
        glanceRegistrationCountry(null, "Ireland", irishFlag) shouldBe GlanceLineText(
            visible = "$irishFlag Ireland",
            spoken = "Ireland",
        )
    }

    @Test
    fun `a registration alone has no trailing separator`() {
        glanceRegistrationCountry("EI-ABC", null, irishFlag) shouldBe GlanceLineText(
            visible = "EI-ABC",
            spoken = "EI-ABC",
        )
    }

    @Test
    fun `without registration and country there is no line`() {
        glanceRegistrationCountry(null, null, irishFlag).shouldBeNull()
    }

    @Test
    fun `a country without a flag is shown and spoken the same`() {
        glanceRegistrationCountry("EI-ABC", "Ireland", null) shouldBe GlanceLineText(
            visible = "EI-ABC · Ireland",
            spoken = "EI-ABC · Ireland",
        )
    }
}

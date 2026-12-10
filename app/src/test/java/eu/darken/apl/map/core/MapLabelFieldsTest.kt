package eu.darken.apl.map.core

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapLabelFieldsTest : BaseTest() {

    @Test
    fun `defaults are all off`() {
        val defaults = MapLabelFields()
        MapLabelField.entries.filter { defaults.isEnabled(it) } shouldBe emptyList()
        defaults.hasAny shouldBe false
    }

    @Test
    fun `any enabled field counts`() {
        MapLabelField.entries.forEach { field ->
            MapLabelFields().with(field, true).hasAny shouldBe true
        }
        MapLabelFields(callsign = true, speed = true).hasAny shouldBe true
    }

    @Test
    fun `with sets one field`() {
        MapLabelFields().with(MapLabelField.ALTITUDE, true) shouldBe MapLabelFields(altitude = true)
        MapLabelFields(callsign = true).with(MapLabelField.ALTITUDE, true) shouldBe MapLabelFields(callsign = true, altitude = true)
        MapLabelFields(type = true).with(MapLabelField.CALLSIGN, false) shouldBe MapLabelFields(callsign = false, type = true)
    }

    @Test
    fun `only altitude or speed make a label change while in view`() {
        MapLabelFields().hasMotion shouldBe false
        MapLabelFields(callsign = true).hasMotion shouldBe false
        MapLabelFields(type = true).hasMotion shouldBe false
        MapLabelFields(altitude = true).hasMotion shouldBe true
        MapLabelFields(speed = true).hasMotion shouldBe true
        MapLabelFields(altitude = true, speed = true).hasMotion shouldBe true
    }

    @Test
    fun `the Pro fields read and write their own flag`() {
        MapLabelFields().with(MapLabelField.FLAG, true) shouldBe MapLabelFields(flag = true)
        MapLabelFields().with(MapLabelField.REGISTRATION, true) shouldBe MapLabelFields(registration = true)
        MapLabelFields().with(MapLabelField.AIRLINE, true) shouldBe MapLabelFields(airline = true)
        MapLabelFields(flag = true, registration = true, airline = true).with(MapLabelField.REGISTRATION, false) shouldBe
                MapLabelFields(flag = true, airline = true)

        MapLabelFields(flag = true).isEnabled(MapLabelField.FLAG) shouldBe true
        MapLabelFields(registration = true).isEnabled(MapLabelField.REGISTRATION) shouldBe true
        MapLabelFields(airline = true).isEnabled(MapLabelField.AIRLINE) shouldBe true
        MapLabelFields(flag = true).isEnabled(MapLabelField.AIRLINE) shouldBe false
    }

    @Test
    fun `only flag, registration and airline are Pro`() {
        MapLabelField.entries.filter { it.isPro } shouldBe listOf(MapLabelField.FLAG, MapLabelField.REGISTRATION, MapLabelField.AIRLINE)
    }

    @Test
    fun `a Pro field alone counts as a label`() {
        MapLabelFields(flag = true).hasAny shouldBe true
        MapLabelFields(registration = true).hasAny shouldBe true
        MapLabelFields(airline = true).hasAny shouldBe true
    }

    private val everything = MapLabelFields(
        callsign = true, type = true, altitude = true, speed = true, flag = true, registration = true, airline = true,
    )

    @Test
    fun `without a list every Pro field is off`() {
        everything.restrictedTo(null) shouldBe MapLabelFields(callsign = true, type = true, altitude = true, speed = true)
        MapLabelFields(flag = true).restrictedTo(null).hasAny shouldBe false
    }

    @Test
    fun `a list keeps only the Pro fields it names`() {
        everything.restrictedTo(setOf(MapLabelField.FLAG)) shouldBe
                MapLabelFields(callsign = true, type = true, altitude = true, speed = true, flag = true)
        everything.restrictedTo(emptySet()) shouldBe MapLabelFields(callsign = true, type = true, altitude = true, speed = true)
    }

    @Test
    fun `a list of all Pro fields changes nothing`() {
        val allPro = setOf(MapLabelField.FLAG, MapLabelField.REGISTRATION, MapLabelField.AIRLINE)
        everything.restrictedTo(allPro) shouldBe everything
        MapLabelFields(registration = true).restrictedTo(allPro) shouldBe MapLabelFields(registration = true)
    }

    @Test
    fun `restricting never switches a field on`() {
        MapLabelFields().restrictedTo(MapLabelField.entries.toSet()) shouldBe MapLabelFields()
    }

    @Test
    fun `no access list maps to none`() {
        MapLabelField.fromWire(null) shouldBe null
    }

    @Test
    fun `an access list maps to the Pro fields it names`() {
        MapLabelField.fromWire(setOf("flag", "airline")) shouldBe setOf(MapLabelField.FLAG, MapLabelField.AIRLINE)
        MapLabelField.fromWire(setOf("flag", "registration", "airline")) shouldBe
                setOf(MapLabelField.FLAG, MapLabelField.REGISTRATION, MapLabelField.AIRLINE)
    }

    @Test
    fun `an empty access list maps to an empty set`() {
        MapLabelField.fromWire(emptySet()) shouldBe emptySet()
    }

    @Test
    fun `unknown and free field names in an access list are ignored`() {
        MapLabelField.fromWire(setOf("operator", "registration")) shouldBe setOf(MapLabelField.REGISTRATION)
        MapLabelField.fromWire(setOf("callsign", "type", "altitude", "speed", "CALLSIGN")) shouldBe emptySet()
    }

    @Test
    fun `only Pro fields have a wire name`() {
        MapLabelField.entries.filter { it.wire != null } shouldBe MapLabelField.entries.filter { it.isPro }
        MapLabelField.FLAG.wire shouldBe "flag"
        MapLabelField.REGISTRATION.wire shouldBe "registration"
        MapLabelField.AIRLINE.wire shouldBe "airline"
    }
}

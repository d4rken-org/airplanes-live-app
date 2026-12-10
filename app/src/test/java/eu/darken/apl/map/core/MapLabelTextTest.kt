package eu.darken.apl.map.core

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapLabelTextTest : BaseTest() {

    private fun plane(
        callsign: String? = "DLH453",
        aircraftType: String? = "A320",
        altitudeFt: Int? = 36_000,
        groundSpeedKnots: Int? = 450,
        onGround: Boolean = false,
        hex: String = "3C65A3",
        registration: String? = "D-AIUA",
        airlineName: String? = "Lufthansa",
    ) = MapPlane(
        hex = hex,
        latitude = 50.0,
        longitude = 8.0,
        trackDegrees = 90f,
        altitudeFt = altitudeFt,
        groundSpeedKnots = groundSpeedKnots,
        onGround = onGround,
        callsign = callsign,
        squawk = null,
        aircraftType = aircraftType,
        category = null,
        military = false,
        opacity = 1f,
        registration = registration,
        airlineName = airlineName,
    )

    private fun text(fields: MapLabelFields) = MapLabelText(
        fields = fields,
        altitudeText = { "$it ft" },
        groundText = "GND",
        speedText = { "$it kt" },
    )

    private val all = MapLabelFields(callsign = true, type = true, altitude = true, speed = true)

    private val none = MapLabelFields(callsign = false, type = false, altitude = false, speed = false)

    @Test
    fun `callsign shows the callsign`() {
        text(MapLabelFields(callsign = true)).label(plane(), selected = false).text shouldBe "DLH453"
    }

    @Test
    fun `without a callsign the hex shows`() {
        text(MapLabelFields(callsign = true)).label(plane(callsign = null), selected = false).text shouldBe "3C65A3"
    }

    @Test
    fun `no fields give unselected aircraft no label`() {
        text(none).label(plane(), selected = false).text shouldBe ""
    }

    @Test
    fun `no fields still name the selected aircraft`() {
        text(none).label(plane(), selected = true) shouldBe MapLabel(flag = null, text = "DLH453")
    }

    @Test
    fun `no fields name a selected aircraft without callsign by its hex`() {
        text(none).label(plane(callsign = null), selected = true).text shouldBe "3C65A3"
    }

    @Test
    fun `a selected aircraft missing its only field gets no fallback`() {
        text(MapLabelFields(type = true)).label(plane(aircraftType = null), selected = true).text shouldBe ""
    }

    @Test
    fun `all fields stack top to bottom`() {
        text(all).label(plane(), selected = false).text shouldBe "DLH453\nA320\n36000 ft  450 kt"
    }

    @Test
    fun `disabled fields drop out`() {
        text(all.copy(callsign = false)).label(plane(), selected = false).text shouldBe "A320\n36000 ft  450 kt"
        text(all.copy(type = false)).label(plane(), selected = false).text shouldBe "DLH453\n36000 ft  450 kt"
        text(all.copy(altitude = false)).label(plane(), selected = false).text shouldBe "DLH453\nA320\n450 kt"
        text(all.copy(speed = false)).label(plane(), selected = false).text shouldBe "DLH453\nA320\n36000 ft"
    }

    @Test
    fun `unknown values drop out`() {
        text(all).label(plane(aircraftType = null), selected = false).text shouldBe "DLH453\n36000 ft  450 kt"
        text(all).label(plane(aircraftType = " "), selected = false).text shouldBe "DLH453\n36000 ft  450 kt"
        text(all).label(plane(altitudeFt = null), selected = false).text shouldBe "DLH453\nA320\n450 kt"
        text(all).label(plane(groundSpeedKnots = null), selected = false).text shouldBe "DLH453\nA320\n36000 ft"
        text(all).label(plane(altitudeFt = null, groundSpeedKnots = null), selected = false).text shouldBe "DLH453\nA320"
    }

    @Test
    fun `altitude only`() {
        text(MapLabelFields(callsign = false, altitude = true)).label(plane(), selected = false).text shouldBe "36000 ft"
    }

    @Test
    fun `speed only`() {
        text(MapLabelFields(callsign = false, speed = true)).label(plane(), selected = false).text shouldBe "450 kt"
    }

    @Test
    fun `nothing applicable gives an empty label`() {
        val fields = MapLabelFields(callsign = false, type = true, altitude = true)
        text(fields).label(plane(aircraftType = null, altitudeFt = null), selected = false).text shouldBe ""
    }

    @Test
    fun `slow on the ground hides altitude and speed unless selected`() {
        val slow = plane(groundSpeedKnots = 18, onGround = true)
        text(all).label(slow, selected = false).text shouldBe "DLH453\nA320"
        text(all).label(slow, selected = true).text shouldBe "DLH453\nA320\nGND  18 kt"
    }

    @Test
    fun `unknown speed on the ground hides altitude unless selected`() {
        val parked = plane(groundSpeedKnots = null, onGround = true)
        text(all).label(parked, selected = false).text shouldBe "DLH453\nA320"
        text(all).label(parked, selected = true).text shouldBe "DLH453\nA320\nGND"
    }

    @Test
    fun `moving on the ground shows the ground text and speed`() {
        text(all).label(plane(groundSpeedKnots = 19, onGround = true), selected = false).text shouldBe "DLH453\nA320\nGND  19 kt"
    }

    @Test
    fun `formatting goes through the supplied functions`() {
        val custom = MapLabelText(
            fields = MapLabelFields(callsign = false, altitude = true, speed = true),
            altitudeText = { "alt=$it" },
            groundText = "on ground",
            speedText = { "spd=$it" },
        )
        custom.label(plane(altitudeFt = 1200, groundSpeedKnots = 140), selected = false).text shouldBe "alt=1200  spd=140"
        custom.label(plane(groundSpeedKnots = 25, onGround = true), selected = false).text shouldBe "on ground  spd=25"
    }

    private val pro = MapLabelFields(flag = true, registration = true, airline = true)

    @Test
    fun `every field stacks callsign, airline, type with registration, motion`() {
        text(all.copy(flag = true, registration = true, airline = true)).label(plane(), selected = false) shouldBe
                MapLabel(flag = "de", text = "DLH453\nLufthansa\nA320 D-AIUA\n36000 ft  450 kt")
    }

    @Test
    fun `flag only is a label with just the flag`() {
        text(MapLabelFields(flag = true)).label(plane(), selected = false) shouldBe MapLabel(flag = "de", text = "")
    }

    @Test
    fun `the flag leaves the text as it is, whatever line comes first`() {
        text(MapLabelFields(flag = true, callsign = true)).label(plane(), selected = false) shouldBe MapLabel("de", "DLH453")
        text(MapLabelFields(flag = true, airline = true)).label(plane(), selected = false) shouldBe MapLabel("de", "Lufthansa")
        text(MapLabelFields(flag = true, type = true)).label(plane(), selected = false) shouldBe MapLabel("de", "A320")
        text(MapLabelFields(flag = true, altitude = true)).label(plane(), selected = false) shouldBe MapLabel("de", "36000 ft")
    }

    @Test
    fun `no flag where the country is unknown`() {
        text(MapLabelFields(flag = true, callsign = true)).label(plane(hex = "~3C65A3"), selected = false) shouldBe
                MapLabel(flag = null, text = "DLH453")
        text(MapLabelFields(flag = true, callsign = true)).label(plane(hex = "000001"), selected = false) shouldBe
                MapLabel(flag = null, text = "DLH453")
        text(MapLabelFields(flag = true)).label(plane(hex = "~3C65A3"), selected = false) shouldBe MapLabel(flag = null, text = "")
    }

    @Test
    fun `without the flag field there is no flag`() {
        text(all.copy(registration = true, airline = true)).label(plane(), selected = false).flag shouldBe null
    }

    @Test
    fun `no fields give the selected aircraft its callsign without a flag`() {
        text(MapLabelFields()).label(plane(), selected = true) shouldBe MapLabel(flag = null, text = "DLH453")
    }

    @Test
    fun `registration alone and joined to the type`() {
        text(MapLabelFields(registration = true)).label(plane(), selected = false).text shouldBe "D-AIUA"
        text(MapLabelFields(type = true, registration = true)).label(plane(), selected = false).text shouldBe "A320 D-AIUA"
        text(MapLabelFields(type = true, registration = true)).label(plane(aircraftType = null), selected = false).text shouldBe "D-AIUA"
        text(MapLabelFields(type = true, registration = true)).label(plane(registration = null), selected = false).text shouldBe "A320"
    }

    @Test
    fun `airline gets its own line after the callsign`() {
        text(MapLabelFields(callsign = true, airline = true, type = true)).label(plane(), selected = false).text shouldBe
                "DLH453\nLufthansa\nA320"
    }

    @Test
    fun `an airline of 16 code points is kept whole`() {
        text(MapLabelFields(airline = true)).label(plane(airlineName = "Lufthansa CityLi"), selected = false).text shouldBe
                "Lufthansa CityLi"
    }

    @Test
    fun `a longer airline is cut to 16 code points`() {
        text(MapLabelFields(airline = true)).label(plane(airlineName = "Lufthansa CityLin"), selected = false).text shouldBe
                "Lufthansa CityLi…"
        text(MapLabelFields(airline = true)).label(plane(airlineName = "Lufthansa CityLine"), selected = false).text shouldBe
                "Lufthansa CityLi…"
    }

    @Test
    fun `the airline cut never splits a surrogate pair`() {
        val fifteen = "A".repeat(15)
        // 16 code points in 17 chars
        text(MapLabelFields(airline = true)).label(plane(airlineName = "$fifteen😀"), selected = false).text shouldBe
                "$fifteen😀"
        // The 16th code point is a pair, the 17th is cut
        text(MapLabelFields(airline = true)).label(plane(airlineName = "$fifteen😀B"), selected = false).text shouldBe
                "$fifteen😀…"
    }

    @Test
    fun `registration and airline are trimmed and collapsed to one line`() {
        val fields = MapLabelFields(registration = true, airline = true)
        text(fields).label(plane(registration = " D-AIUA\n", airlineName = "Air\n\tDolomiti  "), selected = false).text shouldBe
                "Air Dolomiti\nD-AIUA"
        text(fields).label(plane(registration = "D-\r\nAIUA", airlineName = "Lufthansa City  Line"), selected = false).text shouldBe
                "Lufthansa City L…\nD- AIUA"
    }

    @Test
    fun `blank registration and airline are absent`() {
        text(pro.copy(type = true)).label(plane(registration = " \n ", airlineName = "\t"), selected = false) shouldBe
                MapLabel(flag = "de", text = "A320")
        text(MapLabelFields(registration = true, airline = true)).label(plane(registration = "", airlineName = " "), selected = false).text shouldBe ""
    }

    @Test
    fun `the only enabled field missing gives an empty text`() {
        text(MapLabelFields(airline = true)).label(plane(airlineName = null), selected = true).text shouldBe ""
        text(MapLabelFields(registration = true)).label(plane(registration = null), selected = false).text shouldBe ""
    }

    @Test
    fun `display puts the flag before the first line`() {
        MapLabel(flag = "de", text = "DLH453\nA320").display shouldBe "🇩🇪 DLH453\nA320"
        MapLabel(flag = "de", text = "").display shouldBe "🇩🇪"
        MapLabel(flag = null, text = "DLH453").display shouldBe "DLH453"
        MapLabel(flag = null, text = "").display shouldBe ""
    }
}

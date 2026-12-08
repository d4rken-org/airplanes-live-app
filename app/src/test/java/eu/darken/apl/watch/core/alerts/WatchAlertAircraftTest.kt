package eu.darken.apl.watch.core.alerts

import eu.darken.apl.common.compose.preview.FakeAircraft
import eu.darken.apl.server.api.WatchEventAircraft
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class WatchAlertAircraftTest : BaseTest() {

    private val full = WatchAlertAircraft(
        registration = "D-AIBL",
        aircraftType = "A319",
        operator = "Lufthansa",
        squawk = "7700",
        emergency = "general",
        altitudeFt = 35_013,
        onGround = false,
        groundSpeedKt = 451.5,
        verticalRateFpm = -640,
        trackDeg = 271.3,
    )

    @Test
    fun `a stored snapshot keeps every field`() {
        WatchAlertAircraft.decodeOrNull(full.encode()) shouldBe full
    }

    @Test
    fun `an empty snapshot round trips`() {
        WatchAlertAircraft.decodeOrNull(WatchAlertAircraft().encode()) shouldBe WatchAlertAircraft()
    }

    @Test
    fun `the stored names stay fixed`() {
        WatchAlertAircraft.decodeOrNull(
            """
            {"registration": "D-AIBL", "aircraftType": "A319", "operator": "Lufthansa", "squawk": "7700",
             "emergency": "general", "altitudeFt": 35013, "onGround": false, "groundSpeedKt": 451.5,
             "verticalRateFpm": -640, "trackDeg": 271.3}
            """.trimIndent()
        ) shouldBe full
    }

    @Test
    fun `garbage decodes to null`() {
        WatchAlertAircraft.decodeOrNull("{not json").shouldBeNull()
        WatchAlertAircraft.decodeOrNull("").shouldBeNull()
        WatchAlertAircraft.decodeOrNull("""{"altitudeFt": "high"}""").shouldBeNull()
    }

    @Test
    fun `a stored snapshot with an unknown key decodes`() {
        WatchAlertAircraft.decodeOrNull("""{"registration": "D-AIBL", "photoUrl": "x", "altitudeFt": 1200}""") shouldBe
                WatchAlertAircraft(registration = "D-AIBL", altitudeFt = 1200)
    }

    @Test
    fun `a server snapshot rounds altitude and vertical rate and drops blank text`() {
        WatchEventAircraft(
            registration = " ",
            aircraftType = "A319",
            operator = "",
            squawk = "7700",
            emergency = "",
            altitudeFeet = 35_012.5,
            onGround = false,
            groundSpeedKnots = 451.5,
            verticalRateFeetPerMinute = -640.6,
            trackDegrees = 271.3,
        ).toAlertAircraft() shouldBe WatchAlertAircraft(
            registration = null,
            aircraftType = "A319",
            operator = null,
            squawk = "7700",
            emergency = null,
            altitudeFt = 35_013,
            onGround = false,
            groundSpeedKt = 451.5,
            verticalRateFpm = -641,
            trackDeg = 271.3,
        )
    }

    @Test
    fun `an empty server snapshot maps to an empty one`() {
        WatchEventAircraft().toAlertAircraft() shouldBe WatchAlertAircraft()
    }

    @Test
    fun `a cached aircraft gives only its identity`() {
        FakeAircraft(
            registration = "D-AIBL",
            airframe = "A319",
            operator = "Lufthansa",
            squawk = "7700",
            emergency = "general",
            altitudeFt = 35_000,
            onGround = false,
            altitudeRate = -640,
            groundSpeed = 450f,
            trackheading = 271.0,
            groundTrack = 271f,
        ).toAlertAircraft() shouldBe WatchAlertAircraft(
            registration = "D-AIBL",
            aircraftType = "A319",
            operator = "Lufthansa",
        )
    }

    @Test
    fun `a cached aircraft drops blank identity text`() {
        FakeAircraft(registration = "", airframe = " ", operator = null).toAlertAircraft() shouldBe WatchAlertAircraft()
    }
}

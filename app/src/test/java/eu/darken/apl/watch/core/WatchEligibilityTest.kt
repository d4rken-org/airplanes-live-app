package eu.darken.apl.watch.core

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.session.SessionState
import eu.darken.apl.watch.core.filter.LegacyWatchFilter
import eu.darken.apl.watch.core.filter.WatchFilter
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.watch.locationWatch

class WatchEligibilityTest : BaseTest() {

    private val active = SessionState.Active("install-1")

    private val free = setOf("hex", "callsign")
    private val pro = setOf("hex", "callsign", "squawk", "location")
    private val noSquawk = setOf("hex", "callsign", "location")

    private fun access(
        installationId: String = "install-1",
        restricted: Boolean = false,
        watchTypes: Set<String> = setOf("aircraft", "squawk", "location"),
        maxRadiusKm: Int? = 25,
    ) = mockk<AccessState> {
        every { this@mockk.installationId } returns installationId
        every { this@mockk.restricted } returns restricted
        every { allowsWatchType(any()) } answers { firstArg<String>() in watchTypes }
        every { maxLocationWatchRadiusKm } returns maxRadiusKm
    }

    private val area = WatchFilter.Area(latitude = 50.0, longitude = 8.5, radiusKm = 10.0)

    private fun eligibility(access: AccessState?, session: SessionState) =
        watchEligibility(setOf(WatchFilterField.AREA), access, session)

    @Test
    fun `a revoked session is revoked even with a cached policy that allows location watches`() {
        eligibility(access(), SessionState.Revoked) shouldBe WatchEligibility.REVOKED
        eligibility(null, SessionState.Revoked) shouldBe WatchEligibility.REVOKED
    }

    @Test
    fun `a session that is not active is unusable`() {
        listOf(SessionState.Unknown, SessionState.NoSession, SessionState.KeyLost).forEach { session ->
            eligibility(access(), session) shouldBe WatchEligibility.SESSION_UNUSABLE
            eligibility(null, session) shouldBe WatchEligibility.SESSION_UNUSABLE
        }
    }

    @Test
    fun `a restricted policy is restricted even when it allows location watches`() {
        eligibility(access(restricted = true), active) shouldBe WatchEligibility.RESTRICTED
    }

    @Test
    fun `without a policy availability is not loaded`() {
        eligibility(null, active) shouldBe WatchEligibility.NOT_LOADED
    }

    @Test
    fun `a policy for another installation is not loaded`() {
        eligibility(access(installationId = "install-0"), active) shouldBe WatchEligibility.NOT_LOADED
    }

    @Test
    fun `a policy without location watches excludes them by tier`() {
        eligibility(access(watchTypes = setOf("aircraft", "squawk")), active) shouldBe WatchEligibility.TIER_EXCLUDED
    }

    @Test
    fun `a matching policy with location watches makes them available`() {
        eligibility(access(), active) shouldBe WatchEligibility.AVAILABLE
    }

    @Test
    fun `any field the tier leaves out excludes the watch`() {
        watchEligibility(setOf(WatchFilterField.HEX), access(watchTypes = free), active) shouldBe
            WatchEligibility.AVAILABLE
        watchEligibility(setOf(WatchFilterField.HEX, WatchFilterField.SQUAWK), access(watchTypes = free), active) shouldBe
            WatchEligibility.TIER_EXCLUDED
        watchEligibility(setOf(WatchFilterField.AIRLINE, WatchFilterField.AREA), access(watchTypes = pro), active) shouldBe
            WatchEligibility.AVAILABLE
    }

    @Test
    fun `a filter has only the fields it sets`() {
        WatchFilter(squawk = listOf("7700"), military = true).fields shouldBe
            setOf(WatchFilterField.SQUAWK, WatchFilterField.MILITARY)
        WatchFilter(area = area, altitudeFt = WatchFilter.AltitudeBand(max = 10_000)).fields shouldBe
            setOf(WatchFilterField.AREA, WatchFilterField.ALTITUDE)
        WatchFilter(
            hex = listOf("3C6444"),
            callsign = listOf("DLH1"),
            aircraftType = listOf("A320"),
            category = listOf("A3"),
            airline = listOf("DLH"),
        ).fields shouldBe setOf(
            WatchFilterField.HEX,
            WatchFilterField.CALLSIGN,
            WatchFilterField.AIRCRAFT_TYPE,
            WatchFilterField.CATEGORY,
            WatchFilterField.AIRLINE,
        )
        WatchFilter().fields shouldBe emptySet()
    }

    @Test
    fun `a free policy allows hex and callsign only`() {
        val access = access(watchTypes = free)
        WatchFilterField.entries.filter { access.allowsFilterField(it) }.toSet() shouldBe
            setOf(WatchFilterField.HEX, WatchFilterField.CALLSIGN)
    }

    @Test
    fun `a pro policy allows every field`() {
        val access = access(watchTypes = pro)
        WatchFilterField.entries.filter { access.allowsFilterField(it) } shouldBe WatchFilterField.entries
    }

    @Test
    fun `a policy without squawk allows a banded location but no other altitude filter`() {
        val access = access(watchTypes = noSquawk)
        WatchFilterField.entries.filter { access.allowsFilterField(it) }.toSet() shouldBe
            setOf(WatchFilterField.HEX, WatchFilterField.CALLSIGN, WatchFilterField.AREA)

        val banded = WatchFilter(area = area, altitudeFt = WatchFilter.AltitudeBand(min = 1_000, max = 5_000))
        LegacyWatchFilter.definitionOf(banded).shouldNotBeNull()
        access.allowsFilter(banded) shouldBe true
        val bandedWatch = locationWatch(
            latitude = 50.0,
            longitude = 8.5,
            radiusInMeters = 10_000f,
            minAltitudeFt = 1_000,
            maxAltitudeFt = 5_000,
        )
        access.takesActiveSlot(bandedWatch) shouldBe true

        val callsignBelow = WatchFilter(callsign = listOf("DLH1"), altitudeFt = WatchFilter.AltitudeBand(max = 5_000))
        LegacyWatchFilter.definitionOf(callsignBelow).shouldBeNull()
        access.allowsFilter(callsignBelow) shouldBe false
    }

    @Test
    fun `a legacy filter goes by its type`() {
        val access = access(watchTypes = free)
        access.allowsFilter(WatchFilter(hex = listOf("3C6444"))) shouldBe true
        access.allowsFilter(WatchFilter(callsign = listOf("DLH1"))) shouldBe true
        access.allowsFilter(WatchFilter(squawk = listOf("7700"))) shouldBe false
        access.allowsFilter(WatchFilter(area = area)) shouldBe false
    }

    @Test
    fun `a filter without a legacy definition goes by its fields`() {
        val twoHexes = WatchFilter(hex = listOf("3C6444", "3C6445"))
        access(watchTypes = free).allowsFilter(twoHexes) shouldBe true

        val military = WatchFilter(squawk = listOf("7700"), military = true)
        access(watchTypes = free).allowsFilter(military) shouldBe false
        access(watchTypes = pro).allowsFilter(military) shouldBe true
    }

    @Test
    fun `an area may reach the radius cap but not pass it`() {
        val access = access(watchTypes = pro, maxRadiusKm = 25)
        access.allowsFilter(WatchFilter(area = area.copy(radiusKm = 25.0))) shouldBe true
        access.allowsFilter(WatchFilter(area = area.copy(radiusKm = 25.001))) shouldBe false
        access.allowsFilter(WatchFilter(airline = listOf("DLH"), area = area.copy(radiusKm = 25.0))) shouldBe true
        access.allowsFilter(WatchFilter(airline = listOf("DLH"), area = area.copy(radiusKm = 25.001))) shouldBe false
    }

    @Test
    fun `without a radius cap any area radius is allowed`() {
        val access = access(watchTypes = pro, maxRadiusKm = null)
        access.allowsFilter(WatchFilter(area = area.copy(radiusKm = 1_000.0))) shouldBe true
        access.allowsFilter(WatchFilter(airline = listOf("DLH"), area = area.copy(radiusKm = 1_000.0))) shouldBe true
    }
}

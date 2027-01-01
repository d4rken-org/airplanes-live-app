package eu.darken.apl.watch.core

import eu.darken.apl.server.access.AccessState
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.watch.FILTER_WITHOUT_LEGACY
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.aircraftWatch
import testhelper.watch.filterWatch
import testhelper.watch.filterWatchRow
import testhelper.watch.flightWatch
import testhelper.watch.locationWatch
import testhelper.watch.squawkWatch
import java.time.Instant

class WatchActiveSlotTest : BaseTest() {

    private fun access(watchTypes: Set<String>, maxRadiusKm: Int? = 25) = mockk<AccessState> {
        every { allowsWatchType(any()) } answers { firstArg<String>() in watchTypes }
        every { maxLocationWatchRadiusKm } returns maxRadiusKm
    }

    private val free = access(setOf("hex", "callsign"))
    private val pro = access(setOf("hex", "callsign", "squawk", "location"), maxRadiusKm = 250)

    private fun location(radiusKm: Int) =
        locationWatch(latitude = 50.0, longitude = 8.5, radiusInMeters = radiusKm * 1000f)

    private fun areaFilterWatch(radiusKm: Double) = Watch.from(
        WatchEntity.of(
            WatchFilter(
                airline = listOf("DLH"),
                area = WatchFilter.Area(latitude = 50.0, longitude = 8.5, radiusKm = radiusKm),
            )
        )
    )

    private fun server(
        watch: Watch,
        uploadState: String = WatchServerStateEntity.UPLOAD_SYNCED,
        ackedDefinitionRevision: Long? = watch.definitionRevision,
        breadthState: String? = null,
    ) = WatchServerStateEntity(
        watchId = watch.id,
        installationId = "installation",
        uploadState = uploadState,
        ackedDefinitionRevision = ackedDefinitionRevision,
        breadthState = breadthState,
        updatedAt = Instant.EPOCH,
    )

    @Test
    fun `each legacy shape takes a slot by its type`() {
        free.takesActiveSlot(aircraftWatch(hex = "3C6444")) shouldBe true
        free.takesActiveSlot(flightWatch(callsign = "DLH1")) shouldBe true
        free.takesActiveSlot(squawkWatch(code = "7700")) shouldBe false
        free.takesActiveSlot(location(radiusKm = 10)) shouldBe false

        pro.takesActiveSlot(squawkWatch(code = "7700")) shouldBe true
        pro.takesActiveSlot(location(radiusKm = 250)) shouldBe true
        pro.takesActiveSlot(location(radiusKm = 300)) shouldBe false
    }

    @Test
    fun `a filter with a pro only field takes no slot on free`() {
        val watch = filterWatch(filter = FILTER_WITHOUT_LEGACY)

        free.takesActiveSlot(watch) shouldBe false
        pro.takesActiveSlot(watch) shouldBe true
    }

    @Test
    fun `a filter area over the radius cap takes no slot`() {
        pro.takesActiveSlot(areaFilterWatch(radiusKm = 250.0)) shouldBe true
        pro.takesActiveSlot(areaFilterWatch(radiusKm = 300.0)) shouldBe false
    }

    @Test
    fun `an opaque watch takes no slot`() {
        pro.takesActiveSlot(Watch.from(filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED))) shouldBe false
    }

    @Test
    fun `a watch the server has not seen counts`() {
        free.countsAgainstActiveCap(aircraftWatch(hex = "3C6444"), server = null) shouldBe true
    }

    @Test
    fun `a refused upload takes no slot`() {
        val watch = aircraftWatch(hex = "3C6444")
        WatchServerStateEntity.UPLOAD_REFUSED.forEach { state ->
            free.countsAgainstActiveCap(watch, server(watch, uploadState = state)) shouldBe false
        }
        free.countsAgainstActiveCap(watch, server(watch)) shouldBe true
    }

    @Test
    fun `a watch too broad in its current definition takes no slot`() {
        val watch = aircraftWatch(hex = "3C6444", definitionRevision = 3)

        free.countsAgainstActiveCap(
            watch,
            server(watch, ackedDefinitionRevision = 3, breadthState = WatchServerStateEntity.BREADTH_TOO_BROAD),
        ) shouldBe false
        free.countsAgainstActiveCap(watch, server(watch, ackedDefinitionRevision = 3, breadthState = "ok")) shouldBe true
    }

    @Test
    fun `too broad for an older acknowledged revision still counts`() {
        val watch = aircraftWatch(hex = "3C6444", definitionRevision = 3)

        free.countsAgainstActiveCap(
            watch,
            server(watch, ackedDefinitionRevision = 2, breadthState = WatchServerStateEntity.BREADTH_TOO_BROAD),
        ) shouldBe true
    }

    @Test
    fun `a watch outside the tier takes no slot whatever the server says`() {
        val watch = squawkWatch(code = "7700")

        free.countsAgainstActiveCap(watch, server(watch)) shouldBe false
    }
}

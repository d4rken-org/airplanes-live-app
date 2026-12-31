package eu.darken.apl.watch.ui

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.history.HistoryFill
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.FilterWatch
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatch
import java.time.Instant

class WatchServerLabelOpaqueTest : BaseTest() {

    private val opaque = filterWatch(id = "w1", filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED)

    @Test
    fun `an unmapped opaque watch is not checked rather than waiting for the server`() {
        opaque.decodedFilter shouldBe null

        WatchServerLabel.of(FilterWatch.Status(opaque, lastHit = null, server = null), isServerMode = true) shouldBe
                WatchServerLabel.NOT_CHECKED
    }

    @Test
    fun `an opaque watch the server holds without an acknowledgement is not being filled`() {
        val held = WatchServerStateEntity(
            watchId = opaque.id,
            installationId = "installation",
            serverWatchId = "server-1",
            serverRevision = 1,
            uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
            ackedDefinitionRevision = null,
            backfill = "done",
            updatedAt = Instant.EPOCH,
        )
        val mode = WatchServerMode.State(access = null, isActive = true, states = mapOf(opaque.id to held))

        HistoryFill.of(opaque, mode, period = null, now = Instant.parse("2026-12-08T12:00:00Z")) shouldBe null
    }

    @Test
    fun `a decoded watch the server doesn't hold yet waits, one held without an acknowledgement recalculates`() {
        val decoded = filterWatch(id = "w2")
        decoded.decodedFilter shouldNotBe null

        WatchServerLabel.of(FilterWatch.Status(decoded, lastHit = null, server = null), isServerMode = true) shouldBe
                WatchServerLabel.WAITING

        val held = WatchServerStateEntity(
            watchId = decoded.id,
            installationId = "installation",
            serverWatchId = "server-2",
            serverRevision = 1,
            uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
            ackedDefinitionRevision = null,
            backfill = "done",
            updatedAt = Instant.EPOCH,
        )
        val mode = WatchServerMode.State(access = null, isActive = true, states = mapOf(decoded.id to held))

        HistoryFill.of(decoded, mode, period = null, now = Instant.parse("2026-12-08T12:00:00Z")) shouldBe
                HistoryFill.RECALCULATING
    }
}

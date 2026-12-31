package eu.darken.apl.watch.core.history

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.BACKFILL_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_NOT_COMPARABLE
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_PENDING
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.server.BackfillFollowUpPeriod
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import eu.darken.apl.watch.core.server.WatchServerMode
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.watch.aircraftWatch
import java.time.Instant

class HistoryFillNotComparableTest : BaseTest() {

    private val since = Instant.parse("2026-12-08T12:00:00Z")
    private val openAt = since.plusSeconds(60)

    private val watch = aircraftWatch(id = WATCH_ID, hex = "3C65A3", definitionRevision = 2)

    private fun row(upload: String) = WatchServerStateEntity(
        watchId = WATCH_ID,
        installationId = "installation",
        serverWatchId = SERVER_WATCH_ID,
        serverRevision = 2,
        uploadState = upload,
        ackedDefinitionRevision = null,
        backfill = BACKFILL_PENDING,
        updatedAt = Instant.EPOCH,
    )

    private fun active(row: WatchServerStateEntity) =
        WatchServerMode.State(access = null, isActive = true, states = mapOf(row.watchId to row))

    private val openPeriod = BackfillFollowUpPeriod(
        keys = setOf(PendingBackfill(WATCH_ID, SERVER_WATCH_ID, 2)),
        since = since,
    )

    @Test
    fun `a held watch whose server copy this build can't read is not being filled`() {
        watch.decodedFilter shouldNotBe null

        HistoryFill.of(watch, active(row(UPLOAD_NOT_COMPARABLE)), openPeriod, openAt) shouldBe null
    }

    @Test
    fun `the same held watch waiting for its upload is recalculating`() {
        HistoryFill.of(watch, active(row(UPLOAD_PENDING)), openPeriod, openAt) shouldBe HistoryFill.RECALCULATING
    }

    companion object {
        private const val WATCH_ID = "watch-a"
        private const val SERVER_WATCH_ID = "srv-a"
    }
}

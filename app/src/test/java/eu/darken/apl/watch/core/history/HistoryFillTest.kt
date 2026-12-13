package eu.darken.apl.watch.core.history

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.BACKFILL_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_REJECTED_INVALID
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_REJECTED_STORAGE
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_SYNCED
import eu.darken.apl.watch.core.db.types.AircraftWatchEntity
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.server.BackfillFollowUpPeriod
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.AircraftWatch
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.time.Instant

class HistoryFillTest : BaseTest() {

    private val since = Instant.parse("2026-12-08T12:00:00Z")
    private val openAt = since.plusSeconds(60)
    private val closedAt = since.plusSeconds(871)

    private fun watch(definitionRevision: Long, note: String = "") = AircraftWatch(
        BaseWatchEntity(
            id = WATCH_ID,
            watchType = AircraftWatchEntity.TYPE_KEY,
            userNote = note,
            definitionRevision = definitionRevision,
        ),
        AircraftWatchEntity(id = WATCH_ID, hexCode = "3C65A3"),
    )

    private fun row(
        acked: Long?,
        upload: String = UPLOAD_SYNCED,
        backfill: String? = DONE,
        revision: Long? = 1,
        serverWatchId: String? = SERVER_WATCH_ID,
    ) = WatchServerStateEntity(
        watchId = WATCH_ID,
        installationId = "installation",
        serverWatchId = serverWatchId,
        serverRevision = revision,
        uploadState = upload,
        ackedDefinitionRevision = acked,
        backfill = backfill,
        updatedAt = Instant.EPOCH,
    )

    private fun active(vararg rows: WatchServerStateEntity) =
        WatchServerMode.State(access = null, isActive = true, states = rows.associateBy { it.watchId })

    private fun key(revision: Long) = PendingBackfill(WATCH_ID, SERVER_WATCH_ID, revision)

    private fun period(vararg keys: PendingBackfill) = BackfillFollowUpPeriod(keys = keys.toSet(), since = since)

    private fun fill(
        def: Long,
        row: WatchServerStateEntity,
        period: BackfillFollowUpPeriod? = null,
        now: Instant = openAt,
    ) = HistoryFill.of(watch(def), active(row), period, now)

    @Test
    fun `acked definition with a done backfill shows the history as is`() {
        fill(def = 1, row(acked = 1)) shouldBe null
    }

    @Test
    fun `a just saved definition is recalculating before the upload is prepared`() {
        fill(def = 2, row(acked = 1)) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a definition waiting for its upload is recalculating`() {
        fill(def = 2, row(acked = 1, upload = UPLOAD_PENDING)) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a refused upload shows the history as is`() {
        fill(def = 2, row(acked = 1, upload = UPLOAD_REJECTED_INVALID, backfill = BACKFILL_PENDING)) shouldBe null
        fill(def = 2, row(acked = 1, upload = UPLOAD_REJECTED_STORAGE, backfill = BACKFILL_PENDING)) shouldBe null
    }

    @Test
    fun `an unknown acked definition after a reread is recalculating`() {
        fill(def = 2, row(acked = null, upload = UPLOAD_PENDING)) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a pending backfill without a period is recalculating`() {
        fill(def = 2, row(acked = 2, backfill = BACKFILL_PENDING, revision = 2)) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a pending backfill in an open period is recalculating`() {
        fill(
            def = 2,
            row(acked = 2, backfill = BACKFILL_PENDING, revision = 2),
            period(key(2)),
        ) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a pending backfill whose period closed shows the history as is`() {
        fill(
            def = 2,
            row(acked = 2, backfill = BACKFILL_PENDING, revision = 2),
            period(key(2)),
            now = closedAt,
        ) shouldBe null
    }

    @Test
    fun `a pending backfill is recalculating when the closed period only holds the older revision`() {
        fill(
            def = 2,
            row(acked = 2, backfill = BACKFILL_PENDING, revision = 2),
            period(key(1)),
            now = closedAt,
        ) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a done backfill is recalculating while its key is in an open period`() {
        fill(def = 2, row(acked = 2, revision = 2), period(key(2))) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `a done backfill without its key in the period shows the history as is`() {
        val other = PendingBackfill("other-watch", "other-server-watch", 2)

        fill(def = 2, row(acked = 2, revision = 2), period(other)) shouldBe null
    }

    @Test
    fun `a skipped backfill shows the history as is`() {
        fill(def = 2, row(acked = 2, backfill = SKIPPED, revision = 2)) shouldBe null
    }

    @Test
    fun `the first revision is loading`() {
        fill(
            def = 1,
            row(acked = 1, backfill = BACKFILL_PENDING, revision = 1),
            period(key(1)),
        ) shouldBe HistoryFill.LOADING
    }

    @Test
    fun `a watch the server does not hold shows the history as is`() {
        fill(def = 2, row(acked = 1, upload = UPLOAD_PENDING, serverWatchId = null)) shouldBe null
    }

    @Test
    fun `a watch without a server row shows the history as is`() {
        HistoryFill.of(watch(2), active(), null, openAt) shouldBe null
    }

    @Test
    fun `outside server mode the history shows as is`() {
        val inactive = WatchServerMode.State(
            access = null,
            isActive = false,
            states = mapOf(WATCH_ID to row(acked = 1, upload = UPLOAD_PENDING)),
        )

        HistoryFill.of(watch(2), inactive, null, openAt) shouldBe null
    }

    @Test
    fun `a label change keeps the history as is`() {
        HistoryFill.of(watch(1, note = "renamed"), active(row(acked = 1)), null, openAt) shouldBe null
    }

    companion object {
        private const val WATCH_ID = "watch-a"
        private const val SERVER_WATCH_ID = "srv-a"
        private const val DONE = "done"
        private const val SKIPPED = "skipped"
    }
}

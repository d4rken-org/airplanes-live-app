package eu.darken.apl.watch.core.history

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import eu.darken.apl.common.datastore.createValue
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.watch.core.WatchSettings
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.BACKFILL_PENDING
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity.Companion.UPLOAD_SYNCED
import eu.darken.apl.watch.core.db.types.AircraftWatchEntity
import eu.darken.apl.watch.core.db.types.BaseWatchEntity
import eu.darken.apl.watch.core.server.BackfillFollowUpPeriod
import eu.darken.apl.watch.core.server.WatchBackfillFollowUp
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File
import java.time.Instant
import java.util.UUID

/** Each step stands for one sync run: the rows it wrote, then the follow-up it planned. */
class HistoryFillLifecycleTest : BaseTest() {

    private val json = SerializationModule().json()

    private lateinit var storeFile: File
    private val storeScopes = mutableListOf<CoroutineScope>()

    private val watchA = watch("watch-a")
    private val watchB = watch("watch-b")
    private val keyA = PendingBackfill(watchA.id, "srv-watch-a", REVISION)
    private val keyB = PendingBackfill(watchB.id, "srv-watch-b", REVISION)

    private fun at(time: String): Instant = Instant.parse("2026-12-08T${time}Z")

    @BeforeEach
    fun setup() {
        storeFile = File(IO_TEST_BASEDIR, "history-fill-lifecycle-${UUID.randomUUID()}.preferences_pb")
        storeFile.parentFile?.mkdirs()
        storeFile.delete()
    }

    @AfterEach
    fun teardown() {
        runBlocking {
            storeScopes.forEach { it.coroutineContext.job.cancelAndJoin() }
            storeScopes.clear()
        }
        storeFile.delete()
    }

    private fun followUp(): WatchBackfillFollowUp {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { storeScopes.add(it) }
        val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope, produceFile = { storeFile })
        val value = store.createValue<BackfillFollowUpPeriod?>(
            WatchSettings.KEY_BACKFILL_FOLLOW_UP,
            null,
            json,
            onErrorFallbackToDefault = true,
        )
        val settings = mockk<WatchSettings>()
        every { settings.backfillFollowUp } returns value
        return WatchBackfillFollowUp(settings)
    }

    private fun watch(id: String) = AircraftWatch(
        BaseWatchEntity(id = id, watchType = AircraftWatchEntity.TYPE_KEY, definitionRevision = REVISION),
        AircraftWatchEntity(id = id, hexCode = "3C65A3"),
    )

    private fun row(watch: Watch, backfill: String) = WatchServerStateEntity(
        watchId = watch.id,
        installationId = "installation",
        serverWatchId = "srv-${watch.id}",
        serverRevision = REVISION,
        uploadState = UPLOAD_SYNCED,
        ackedDefinitionRevision = REVISION,
        backfill = backfill,
        updatedAt = Instant.EPOCH,
    )

    private fun mode(vararg rows: WatchServerStateEntity) =
        WatchServerMode.State(access = null, isActive = true, states = rows.associateBy { it.watchId })

    private suspend fun WatchBackfillFollowUp.fill(watch: Watch, mode: WatchServerMode.State, now: Instant) =
        HistoryFill.of(watch, mode, period.first(), now)

    @Test
    fun `a finished backfill stays recalculating until a run read its rows`() = runBlocking<Unit> {
        val followUp = followUp()

        followUp.wakeAt(setOf(keyA), null, at("12:00:00"))
        followUp.fill(watchA, mode(row(watchA, BACKFILL_PENDING)), at("12:00:10")) shouldBe HistoryFill.RECALCULATING

        val done = mode(row(watchA, DONE))
        followUp.wakeAt(emptySet(), null, at("12:00:40"), rollupsOwed = true)
        followUp.fill(watchA, done, at("12:00:50")) shouldBe HistoryFill.RECALCULATING

        followUp.wakeAt(emptySet(), null, at("12:01:40"), rollupsOwed = false)
        followUp.fill(watchA, done, at("12:01:50")) shouldBe null
    }

    @Test
    fun `a finished backfill stays recalculating while another watch is still pending`() = runBlocking<Unit> {
        val followUp = followUp()

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:00:00"))
        val pending = mode(row(watchA, BACKFILL_PENDING), row(watchB, BACKFILL_PENDING))
        followUp.fill(watchA, pending, at("12:00:10")) shouldBe HistoryFill.RECALCULATING

        val aDone = mode(row(watchA, DONE), row(watchB, BACKFILL_PENDING))
        followUp.wakeAt(setOf(keyB), null, at("12:00:40"), rollupsOwed = true)
        followUp.fill(watchA, aDone, at("12:00:50")) shouldBe HistoryFill.RECALCULATING
        followUp.fill(watchB, aDone, at("12:00:50")) shouldBe HistoryFill.RECALCULATING

        followUp.wakeAt(setOf(keyB), null, at("12:01:40"), rollupsOwed = false)
        followUp.fill(watchA, aDone, at("12:01:50")) shouldBe null
        followUp.fill(watchB, aDone, at("12:01:50")) shouldBe HistoryFill.RECALCULATING
    }

    @Test
    fun `an expired backfill shows the history until a new key restarts the period`() = runBlocking<Unit> {
        val followUp = followUp()

        followUp.wakeAt(setOf(keyA), null, at("12:00:00"))
        val pending = mode(row(watchA, BACKFILL_PENDING), row(watchB, BACKFILL_PENDING))
        followUp.fill(watchA, pending, at("12:15:00")) shouldBe null

        followUp.wakeAt(setOf(keyA, keyB), null, at("12:15:00"))
        followUp.fill(watchA, pending, at("12:15:00")) shouldBe HistoryFill.RECALCULATING
    }

    companion object {
        private const val REVISION = 2L
        private const val DONE = "done"
    }
}

package eu.darken.apl.watch.core.server

import eu.darken.apl.main.core.AircraftRepo
import eu.darken.apl.main.core.aircraft.Aircraft
import eu.darken.apl.main.core.aircraft.AircraftHex
import eu.darken.apl.watch.core.WatchRepo
import eu.darken.apl.watch.core.db.server.WatchNotificationOutboxEntity
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.Watch
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncOpaqueEvidenceTest : SyncTestHarness() {

    /** An opaque watch the upgrade kept with its server state: synced, mapped and acknowledged at its revision. */
    private suspend fun acknowledgedOpaque(): Pair<Watch, String> {
        val opaque = created {
            db.importing {
                insert(
                    filterWatchRow(
                        filter = OPAQUE_FILTER,
                        filterFormat = WatchEntity.FORMAT_UNCONVERTED,
                        notificationEnabled = true,
                    )
                )
            }
        }
        val remote = fake.seed(opaque.id, "3C65B1", presence = "absent")
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = opaque.id,
                installationId = INSTALLATION_A,
                serverWatchId = remote.watchId,
                serverRevision = 1,
                uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                sentGeneration = 0,
                ackedDefinitionRevision = opaque.definitionRevision,
                updatedAt = NOW,
            )
        )
        return opaque to remote.watchId
    }

    @Test
    fun `a match of an opaque watch is neither applied nor alerted, a normal watch in the same page alerts once`() =
        runBlocking<Unit> {
            val posted = mutableListOf<String>()
            coEvery { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) } answers {
                posted += firstArg<Watch>().id
            }
            val (opaque) = acknowledgedOpaque()
            val aircraft = created { db.createAircraft("3C65A3", "") }
            db.updateNotification(aircraft.id, true)
            sync.run("setup").shouldBeInstanceOf<WatchListSync.Result.Done>()
            val before = db.server.getState(opaque.id)!!

            fake.event("matched", remoteOf(opaque.id), aircraftIds = listOf("3C65B1"))
            val aircraftMatch = fake.event("matched", remoteOf(aircraft.id))

            sync.run("poll").shouldBeInstanceOf<WatchListSync.Result.Done>()

            val after = db.server.getState(opaque.id)!!
            val aircraftState = db.server.getState(aircraft.id)!!
            assertSoftly {
                withClue("opaque watch state after its matched event: $after") {
                    after.presence shouldBe before.presence
                    after.eventSeq shouldBe before.eventSeq
                    after.lastMatchSeq shouldBe null
                    after.lastMatchAt shouldBe null
                    after.lastMatchAircraftIds shouldBe null
                }
                withClue("alerts posted for the opaque watch") { posted.count { it == opaque.id } shouldBe 0 }
                withClue("alerts posted for the aircraft watch") { posted.count { it == aircraft.id } shouldBe 1 }
                aircraftState.lastMatchSeq shouldBe aircraftMatch.seq
            }
        }

    @Test
    fun `the status of an opaque watch shows no last hit and tracks nothing`() = runBlocking<Unit> {
        val (opaque, serverWatchId) = acknowledgedOpaque()
        // As a match applied before the watch was known to be opaque would have left it
        db.server.upsertState(
            db.server.getState(opaque.id)!!.copy(
                serverWatchId = serverWatchId,
                status = "active",
                presence = "present",
                lastMatchSeq = 7,
                lastMatchAt = NOW,
                lastMatchAircraftIds = "3C65B1",
                lastMatchTotal = 1,
            )
        )
        val cached = mockk<Aircraft>(relaxed = true)
        val aircraftRepo = mockk<AircraftRepo>().apply {
            every { cache } returns flowOf(mapOf<AircraftHex, Aircraft>("3C65B1" to cached))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val repo = WatchRepo(
                appScope = scope,
                db = db,
                aircraftRepo = aircraftRepo,
                serverMode = WatchServerMode(accessRepo, db),
                syncScheduler = mockk(relaxed = true),
                alertChannels = mockk(relaxed = true),
            )

            val status = repo.status.first().single { it.id == opaque.id }

            status.shouldBeInstanceOf<FilterWatch.Status>()
            withClue("status of the opaque watch: lastHit=${status.lastHit}, tracked=${status.tracked}") {
                status.lastHit shouldBe null
                status.tracked shouldBe emptySet()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a pending alert of an opaque watch is dropped without posting`() = runBlocking<Unit> {
        val (opaque) = acknowledgedOpaque()
        db.server.upsertOutbox(
            listOf(
                WatchNotificationOutboxEntity(
                    id = WatchNotificationOutboxEntity.individualId(5),
                    installationId = INSTALLATION_A,
                    kind = WatchNotificationOutboxEntity.KIND_INDIVIDUAL,
                    watchId = opaque.id,
                    eventSeq = 5,
                    aircraftIds = "3C65B1",
                    totalMatching = 1,
                    observedAt = NOW,
                    createdAt = NOW,
                )
            )
        )

        sync.run("flush").shouldBeInstanceOf<WatchListSync.Result.Done>()

        coVerify(exactly = 0) { alerts.postAlert(any(), any(), any(), any(), any(), any(), any()) }
        db.server.getOutbox() shouldBe emptyList()
    }

    @Test
    fun `a pending backfill of an opaque watch is not followed up`() = runBlocking<Unit> {
        val (opaque) = acknowledgedOpaque()
        replaceRemote(opaque.id) { it.copy(backfill = WatchServerStateEntity.BACKFILL_PENDING) }

        val result = sync.run("backfill").shouldBeInstanceOf<WatchListSync.Result.Done>()

        db.server.getState(opaque.id)!!.backfill shouldBe WatchServerStateEntity.BACKFILL_PENDING
        result.pendingBackfills shouldBe emptySet()
    }
}

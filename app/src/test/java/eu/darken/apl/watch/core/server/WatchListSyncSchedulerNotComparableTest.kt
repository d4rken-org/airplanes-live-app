package eu.darken.apl.watch.core.server

import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.access.replayPolicy
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.server.WatchServerDao
import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncSchedulerNotComparableTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: WatchDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val serverClock = ServerClock(object : MonotonicClock {
        override fun elapsed(): Long = 0L
    }).apply { noteServerTime(NOW.toEpochMilli()) }

    private val enqueued = CopyOnWriteArrayList<String>()
    private val workManager = mockk<WorkManager>().apply {
        every { enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
            enqueued += firstArg<String>()
            mockk(relaxed = true)
        }
        every { cancelUniqueWork(any()) } returns mockk(relaxed = true)
    }

    /** Every answer of the real query, so the test knows when the scheduler decided. */
    private val answers = Channel<Boolean>(Channel.UNLIMITED)

    @Before
    fun setup() {
        context.deleteDatabase("watch")
        db = WatchDatabase(context)
    }

    @After
    fun teardown() {
        scope.cancel()
        context.deleteDatabase("watch")
    }

    private fun policy(at: Long): AccessState =
        replayPolicy(AccessState.OPERATION_WATCHLIST, AccessState.OPERATION_WATCH_FILTERS, installationId = INSTALLATION)
            .copy(fetchedAt = NOW.plusSeconds(at))

    @Test
    fun `a newer policy requests no sync for a stale refusal of a watch that is now not comparable`() = runBlocking<Unit> {
        val watch = db.createAircraft("3C65A3", "")
        // Refused under the policy fetched at 1, then a reread found a server copy this build can't read
        db.server.upsertState(
            WatchServerStateEntity(
                watchId = watch.id,
                installationId = INSTALLATION,
                serverWatchId = "server-1",
                serverRevision = 2,
                uploadState = WatchServerStateEntity.UPLOAD_NOT_COMPARABLE,
                ackedDefinitionRevision = null,
                uploadBlockedAt = NOW.plusSeconds(1),
                updatedAt = NOW,
            )
        )
        val real = db.server
        val countingDao = object : WatchServerDao by real {
            override suspend fun hasBlockedBefore(
                installationId: String,
                fetchedAt: Instant,
                filters: Boolean,
                aircraftEvents: Boolean,
            ): Boolean = real.hasBlockedBefore(installationId, fetchedAt, filters, aircraftEvents)
                .also { answers.send(it) }
        }
        val watchDb = mockk<WatchDatabase>().apply { every { server } returns countingDao }
        val access = MutableStateFlow<AccessState?>(policy(at = 0))
        WatchListSyncScheduler(
            appScope = scope,
            workManager = workManager,
            serverClock = serverClock,
            accessRepo = mockk<AccessRepo>(relaxed = true).apply { every { state } returns access },
            backfillFollowUp = mockk(relaxed = true),
            watchDb = watchDb,
        ).setup()
        fun syncRequests() = enqueued.count { it == SYNC }
        withTimeout(5_000) { while (syncRequests() < 1) delay(10) }
        syncRequests() shouldBe 1

        access.value = policy(at = 2)
        val blocked = withTimeout(5_000) { answers.receive() }
        // The sync request, if any, follows the answer on the query's thread
        delay(200)

        withClue("hasBlockedBefore answered $blocked; enqueued: $enqueued") {
            syncRequests() shouldBe 1
        }
    }

    companion object {
        private const val INSTALLATION = "installation-a"
        private const val SYNC = "watch.list.sync"
        private val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
    }
}

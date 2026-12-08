package eu.darken.apl.watch.core.server

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.datastore.createValue
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.watch.core.WatchSettings
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

class WatchListSyncSchedulerTest : BaseTest() {

    private var elapsedMillis = 0L

    private val serverClock = ServerClock(object : MonotonicClock {
        override fun elapsed(): Long = elapsedMillis
    }).apply { noteServerTime(NOW.toEpochMilli()) }

    private fun advance(duration: Duration) {
        elapsedMillis += duration.toMillis()
    }

    /** Unique work name and initial delay of every enqueue. */
    private val enqueued = mutableListOf<Pair<String, Duration>>()

    private val workManager = mockk<WorkManager>().apply {
        every { enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
            enqueued += firstArg<String>() to Duration.ofMillis(thirdArg<OneTimeWorkRequest>().workSpec.initialDelay)
            mockk(relaxed = true)
        }
        every { cancelUniqueWork(any()) } returns mockk(relaxed = true)
    }

    private val storeFile = File(BaseTest.IO_TEST_BASEDIR, "watch-list-sync-scheduler-${UUID.randomUUID()}.preferences_pb")
        .apply {
            parentFile?.mkdirs()
            delete()
        }
    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val backfillFollowUp = run {
        val store = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { storeFile })
        val value = store.createValue<BackfillFollowUpPeriod?>(
            WatchSettings.KEY_BACKFILL_FOLLOW_UP,
            null,
            SerializationModule().json(),
            onErrorFallbackToDefault = true,
        )
        val settings = mockk<WatchSettings>()
        every { settings.backfillFollowUp } returns value
        WatchBackfillFollowUp(settings)
    }

    private val scheduler = WatchListSyncScheduler(
        appScope = CoroutineScope(Dispatchers.Unconfined),
        workManager = workManager,
        serverClock = serverClock,
        accessRepo = mockk<AccessRepo>(relaxed = true),
        backfillFollowUp = backfillFollowUp,
    )

    private val keyA = PendingBackfill(watchId = "watch-a", serverWatchId = "srv-a", revision = 1)

    @AfterEach
    fun teardown() {
        runBlocking { storeScope.coroutineContext.job.cancelAndJoin() }
        storeFile.delete()
    }

    private fun pending(
        resumeAt: Instant? = null,
        notBefore: Instant? = null,
        moreWork: Boolean = false,
    ) = WatchListSync.Result.Done(
        moreWork = moreWork,
        resumeAt = resumeAt,
        pendingBackfills = setOf(keyA),
        backfillNotBefore = notBefore,
    )

    @Test
    fun diagF6MoreWorkIsContinuedRightAwayEvenWithADeadline() = runBlocking<Unit> {
        scheduler.afterRun(WatchListSync.Result.Done(moreWork = true, resumeAt = NOW.plus(Duration.ofHours(1))))

        withClue("enqueued: $enqueued") {
            enqueued.size shouldBe 2
            enqueued.map { it.first }.toSet().size shouldBe 2
            enqueued.count { it.second == Duration.ofHours(1) } shouldBe 1
            enqueued.count { it.second <= Duration.ofMinutes(1) } shouldBe 1
        }
    }

    @Test
    fun diagF9DeadlineQueueDoesNotRunTheSyncItself() = runBlocking<Unit> {
        val requests = mutableListOf<Pair<String, OneTimeWorkRequest>>()
        every { workManager.enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), any<OneTimeWorkRequest>()) } answers {
            requests += firstArg<String>() to thirdArg<OneTimeWorkRequest>()
            mockk(relaxed = true)
        }

        scheduler.afterRun(WatchListSync.Result.Done(moreWork = true, resumeAt = NOW.plus(Duration.ofHours(1))))

        val described = requests.map { (name, request) -> name to request.workSpec.workerClassName }
        withClue("enqueued: $described") {
            val deadline = requests.single { it.first == "watch.list.sync.deadline" }.second
            deadline.workSpec.workerClassName shouldNotBe WatchListSyncWorker::class.java.name
            requests.filter { it.first == "watch.list.sync" }.forEach { (_, request) ->
                request.workSpec.workerClassName shouldBe WatchListSyncWorker::class.java.name
            }
        }
    }

    @Test
    fun `a pending backfill wakes up on the deadline queue at the first slot`() = runBlocking<Unit> {
        scheduler.afterRun(pending())

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(30))
    }

    @Test
    fun `another run before the slot keeps the slot`() = runBlocking<Unit> {
        scheduler.afterRun(pending())
        advance(Duration.ofSeconds(10))
        scheduler.afterRun(pending())

        enqueued shouldBe listOf(
            DEADLINE to Duration.ofSeconds(30),
            DEADLINE to Duration.ofSeconds(20),
        )
    }

    @Test
    fun `the wake-ups follow the slots and then stop`() = runBlocking<Unit> {
        scheduler.afterRun(pending())
        listOf(30L, 90L, 210L, 510L, 810L).fold(0L) { previous, slot ->
            advance(Duration.ofSeconds(slot - previous))
            scheduler.afterRun(pending())
            slot
        }

        enqueued shouldBe listOf(30L, 60L, 120L, 300L, 300L).map { DEADLINE to Duration.ofSeconds(it) }
    }

    @Test
    fun `no pending backfill queues nothing`() = runBlocking<Unit> {
        scheduler.afterRun(WatchListSync.Result.Done(moreWork = false))

        enqueued shouldBe emptyList()
    }

    @Test
    fun `an earlier held back deadline wins over the backfill slot`() = runBlocking<Unit> {
        scheduler.afterRun(pending(resumeAt = NOW.plusSeconds(10)))

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(10))
    }

    @Test
    fun `a later held back deadline yields to the backfill slot`() = runBlocking<Unit> {
        scheduler.afterRun(pending(resumeAt = NOW.plusSeconds(60)))

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(30))
    }

    @Test
    fun `a read hold pushes the backfill wake-up to it`() = runBlocking<Unit> {
        scheduler.afterRun(pending(notBefore = NOW.plusSeconds(120)))

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(120))
    }

    @Test
    fun `more work leaves the backfill wake-up to the following run`() = runBlocking<Unit> {
        scheduler.afterRun(pending(moreWork = true))

        enqueued shouldBe listOf(SYNC to Duration.ofSeconds(10))

        advance(Duration.ofSeconds(50))
        scheduler.afterRun(pending())

        enqueued.last() shouldBe (DEADLINE to Duration.ofSeconds(30))
    }

    @Test
    fun `a run without pending backfills withdraws the queued backfill deadline`() = runBlocking<Unit> {
        scheduler.afterRun(pending())
        advance(Duration.ofSeconds(10))
        scheduler.afterRun(WatchListSync.Result.Done(moreWork = false))

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(30))
        verify { workManager.cancelUniqueWork(DEADLINE) }
    }

    @Test
    fun `a read hold past the follow-up period withdraws the queued backfill deadline`() = runBlocking<Unit> {
        scheduler.afterRun(pending())
        advance(Duration.ofSeconds(10))
        scheduler.afterRun(pending(notBefore = NOW.plus(Duration.ofMinutes(20))))

        enqueued shouldBe listOf(DEADLINE to Duration.ofSeconds(30))
        verify { workManager.cancelUniqueWork(DEADLINE) }
    }

    @Test
    fun `a run that owes rollups queues the next slot instead of withdrawing the deadline`() = runBlocking<Unit> {
        scheduler.afterRun(pending())
        advance(Duration.ofSeconds(30))
        scheduler.afterRun(WatchListSync.Result.Done(moreWork = false, rollupsOwed = true))

        enqueued shouldBe listOf(
            DEADLINE to Duration.ofSeconds(30),
            DEADLINE to Duration.ofSeconds(60),
        )
        verify(exactly = 0) { workManager.cancelUniqueWork(any()) }
    }

    companion object {
        private const val SYNC = "watch.list.sync"
        private const val DEADLINE = "watch.list.sync.deadline"
        private val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
    }
}

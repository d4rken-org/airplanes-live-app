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
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.access.replayPolicy
import eu.darken.apl.watch.core.WatchSettings
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.server.WatchServerDao
import eu.darken.apl.watch.core.server.WatchListSync.PendingBackfill
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    /** When a run last saw the filter or the alert settings upload refused, null while nothing is refused. */
    private var filtersBlockedAt: Instant? = null
    private var settingsBlockedAt: Instant? = null

    private val watchDb = mockk<WatchDatabase>().apply {
        val dao = mockk<WatchServerDao>()
        coEvery { dao.hasBlockedBefore(any(), any(), any(), any()) } answers {
            val fetchedAt = secondArg<Instant>()
            thirdArg<Boolean>() && filtersBlockedAt?.isBefore(fetchedAt) == true ||
                    arg<Boolean>(3) && settingsBlockedAt?.isBefore(fetchedAt) == true
        }
        every { server } returns dao
    }

    private val scheduler = WatchListSyncScheduler(
        appScope = CoroutineScope(Dispatchers.Unconfined),
        workManager = workManager,
        serverClock = serverClock,
        accessRepo = mockk<AccessRepo>(relaxed = true),
        backfillFollowUp = backfillFollowUp,
        watchDb = watchDb,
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

    @Test
    fun `a policy that starts offering filter watches requests one sync, its later refreshes none`() = runTest {
        val access = MutableStateFlow<AccessState?>(policy(INSTALLATION_A, filters = false, at = 0))
        WatchListSyncScheduler(
            appScope = backgroundScope,
            workManager = workManager,
            serverClock = serverClock,
            accessRepo = mockk<AccessRepo>(relaxed = true).apply { every { state } returns access },
            backfillFollowUp = backfillFollowUp,
            watchDb = watchDb,
        ).setup()
        fun syncRequests() = enqueued.count { it.first == SYNC }
        fun refresh(installationId: String, filters: Boolean, at: Long) {
            access.value = policy(installationId, filters, at)
            runCurrent()
        }
        runCurrent()
        syncRequests() shouldBe 1

        refresh(INSTALLATION_A, filters = false, at = 1)
        syncRequests() shouldBe 1

        refresh(INSTALLATION_A, filters = true, at = 2)
        syncRequests() shouldBe 2

        refresh(INSTALLATION_A, filters = true, at = 3)
        refresh(INSTALLATION_A, filters = true, at = 4)
        syncRequests() shouldBe 2

        // A new installation already gets its run for the watch list
        refresh(INSTALLATION_B, filters = true, at = 5)
        syncRequests() shouldBe 3
    }

    @Test
    fun `a policy that starts offering aircraft events requests one sync, its later refreshes none`() = runTest {
        val access = MutableStateFlow<AccessState?>(policy(INSTALLATION_A, filters = false, at = 0))
        WatchListSyncScheduler(
            appScope = backgroundScope,
            workManager = workManager,
            serverClock = serverClock,
            accessRepo = mockk<AccessRepo>(relaxed = true).apply { every { state } returns access },
            backfillFollowUp = backfillFollowUp,
            watchDb = watchDb,
        ).setup()
        fun syncRequests() = enqueued.count { it.first == SYNC }
        fun refresh(installationId: String, events: Boolean, at: Long) {
            access.value = policy(installationId, filters = false, at = at, aircraftEvents = events)
            runCurrent()
        }
        runCurrent()
        syncRequests() shouldBe 1

        refresh(INSTALLATION_A, events = false, at = 1)
        syncRequests() shouldBe 1

        refresh(INSTALLATION_A, events = true, at = 2)
        syncRequests() shouldBe 2

        refresh(INSTALLATION_A, events = true, at = 3)
        syncRequests() shouldBe 2

        // Withdrawn and offered again
        refresh(INSTALLATION_A, events = false, at = 4)
        syncRequests() shouldBe 2
        refresh(INSTALLATION_A, events = true, at = 5)
        syncRequests() shouldBe 3
    }

    private fun TestScope.policyRefreshes(initial: AccessState): (AccessState) -> Unit {
        val access = MutableStateFlow<AccessState?>(initial)
        WatchListSyncScheduler(
            appScope = backgroundScope,
            workManager = workManager,
            serverClock = serverClock,
            accessRepo = mockk<AccessRepo>(relaxed = true).apply { every { state } returns access },
            backfillFollowUp = backfillFollowUp,
            watchDb = watchDb,
        ).setup()
        runCurrent()
        return { next ->
            access.value = next
            runCurrent()
        }
    }

    @Test
    fun `a newer policy that still offers filters requests one sync while a filter upload is refused`() = runTest {
        val refresh = policyRefreshes(policy(INSTALLATION_A, filters = true, at = 0))
        fun syncRequests() = enqueued.count { it.first == SYNC }
        syncRequests() shouldBe 1

        refresh(policy(INSTALLATION_A, filters = true, at = 1))
        syncRequests() shouldBe 1

        // Refused under the policy fetched at 1, which still listed filters
        filtersBlockedAt = NOW.plusSeconds(1)
        refresh(policy(INSTALLATION_A, filters = true, at = 2))
        syncRequests() shouldBe 2

        // The run it requested uploaded the watch
        filtersBlockedAt = null
        refresh(policy(INSTALLATION_A, filters = true, at = 3))
        syncRequests() shouldBe 2
    }

    @Test
    fun `a newer policy that still offers aircraft events requests one sync while alert settings are refused`() =
        runTest {
            val refresh = policyRefreshes(policy(INSTALLATION_A, filters = false, at = 0, aircraftEvents = true))
            fun syncRequests() = enqueued.count { it.first == SYNC }
            syncRequests() shouldBe 1

            settingsBlockedAt = NOW
            // A refresh fetched at the same time releases nothing
            refresh(policy(INSTALLATION_A, filters = false, at = 0, aircraftEvents = true).copy(restricted = true))
            syncRequests() shouldBe 1

            refresh(policy(INSTALLATION_A, filters = false, at = 1, aircraftEvents = true))
            syncRequests() shouldBe 2

            settingsBlockedAt = null
            refresh(policy(INSTALLATION_A, filters = false, at = 2, aircraftEvents = true))
            syncRequests() shouldBe 2
        }

    @Test
    fun `a refused upload alone requests no sync for a policy that doesn't offer it`() = runTest {
        filtersBlockedAt = NOW
        settingsBlockedAt = NOW
        val refresh = policyRefreshes(policy(INSTALLATION_A, filters = false, at = 0))
        fun syncRequests() = enqueued.count { it.first == SYNC }
        syncRequests() shouldBe 1

        refresh(policy(INSTALLATION_A, filters = false, at = 1))
        syncRequests() shouldBe 1
    }

    private fun policy(installationId: String, filters: Boolean, at: Long, aircraftEvents: Boolean = false): AccessState {
        val operations = listOfNotNull(
            AccessState.OPERATION_WATCHLIST,
            AccessState.OPERATION_WATCH_FILTERS.takeIf { filters },
            AccessState.OPERATION_WATCH_AIRCRAFT_EVENTS.takeIf { aircraftEvents },
        )
        return replayPolicy(*operations.toTypedArray(), installationId = installationId)
            .copy(fetchedAt = NOW.plusSeconds(at))
    }

    companion object {
        private const val INSTALLATION_A = "installation-a"
        private const val INSTALLATION_B = "installation-b"
        private const val SYNC = "watch.list.sync"
        private const val DEADLINE = "watch.list.sync.deadline"
        private val NOW: Instant = Instant.parse("2026-10-18T12:00:00Z")
    }
}

package eu.darken.apl.watch.core.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class WatchListSyncWorkerTest {

    private val sync = mockk<WatchListSync>()
    private val scheduler = mockk<WatchListSyncScheduler>().also {
        coEvery { it.afterRun(any()) } returns Unit
    }
    private val clock = object : MonotonicClock {
        override fun elapsed(): Long = 5_000L
    }

    private fun worker(): WatchListSyncWorker {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return TestListenableWorkerBuilder<WatchListSyncWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = WatchListSyncWorker(
                    context = appContext,
                    params = workerParameters,
                    dispatcherProvider = TestDispatcherProvider(),
                    sync = sync,
                    scheduler = scheduler,
                    clock = clock,
                )
            })
            .build()
    }

    @Test
    fun `a refusal for an outdated app succeeds so appended work is not failed with it`() {
        runBlocking {
            coEvery { sync.run(any(), any(), any(), any()) } throws ServerApiException(
                code = ServerCodes.APP_UPDATE_REQUIRED,
                status = 403,
            )

            worker().doWork() shouldBe ListenableWorker.Result.success()

            coVerify(exactly = 0) { scheduler.afterRun(any()) }
        }
    }

    @Test
    fun `a server outage asks for a retry`() {
        runBlocking {
            listOf(
                ServerApiException(code = ServerCodes.SERVER_MAINTENANCE, status = 503),
                ServerApiException(code = "http_503", status = 503),
            ).forEach { error ->
                coEvery { sync.run(any(), any(), any(), any()) } throws error

                worker().doWork() shouldBe ListenableWorker.Result.retry()
            }

            coVerify(exactly = 0) { scheduler.afterRun(any()) }
        }
    }

    @Test
    fun `the run is told when the worker's timeout ends it`() {
        runBlocking {
            coEvery { sync.run(any(), any(), any(), any()) } returns WatchListSync.Result.Inactive

            worker().doWork() shouldBe ListenableWorker.Result.success()

            coVerify(exactly = 1) { sync.run(any(), any(), 65_000L, any()) }
        }
    }
}

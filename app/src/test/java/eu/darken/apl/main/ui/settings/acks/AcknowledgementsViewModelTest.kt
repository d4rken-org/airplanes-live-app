package eu.darken.apl.main.ui.settings.acks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.darken.apl.common.WebpageTool
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.LicenceDto
import eu.darken.apl.server.datasource.DataSourcesRepo
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider
import kotlin.coroutines.ContinuationInterceptor

class AcknowledgementsViewModelTest : BaseTest() {

    /** Emits nothing until a test does, like the repo before its DataStore read. */
    private val cachedSources = MutableSharedFlow<List<DataSourceDto>?>(replay = 1)
    private val dataSourcesRepo = mockk<DataSourcesRepo> {
        every { sources } returns cachedSources
        coEvery { refresh() } returns DataSourcesRepo.RefreshResult.UPDATED
    }
    private val accessState = MutableStateFlow<AccessState?>(null)
    private val accessRepo = mockk<AccessRepo> { every { state } returns accessState }
    private val webpageTool = mockk<WebpageTool>(relaxed = true)

    private val viewModels = mutableListOf<AcknowledgementsViewModel>()

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun access(offersDataSources: Boolean) = mockk<AccessState> {
        every { this@mockk.offersDataSources } returns offersDataSources
    }

    private fun source(id: String, name: String = id) = DataSourceDto(
        id = id,
        name = name,
        url = "https://$id.example/",
        licence = LicenceDto(name = "CC BY 4.0", url = "https://licence.example/"),
        supplies = "Supplies of $name",
    )

    /** The state's stop timeout runs on the test's scheduler, it ends with the test. */
    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            viewModels.forEach { it.viewModelScope.cancel() }
        }
    }

    private fun TestScope.createViewModel(default: CoroutineDispatcher? = null): AcknowledgementsViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val base = TestDispatcherProvider(dispatcher)
        val provider = if (default == null) base else object : DispatcherProvider by base {
            override val Default: CoroutineDispatcher = default
        }
        return AcknowledgementsViewModel(
            handle = SavedStateHandle(),
            dispatcherProvider = provider,
            webpageTool = webpageTool,
            dataSourcesRepo = dataSourcesRepo,
            accessRepo = accessRepo,
        ).also { viewModels += it }
    }

    private fun TestScope.subscribe(vm: AcknowledgementsViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.dataSources.collect {} }
    }

    @Test
    fun `state is loading until the repo emits`() = vmTest {
        val vm = createViewModel()
        subscribe(vm)
        runCurrent()

        vm.dataSources.value shouldBe DataSourcesState.Loading
    }

    @Test
    fun `nothing cached is unavailable`() = vmTest {
        val vm = createViewModel()
        subscribe(vm)

        cachedSources.emit(null)
        runCurrent()

        vm.dataSources.value shouldBe DataSourcesState.Unavailable
    }

    @Test
    fun `a cached list is listed in its order`() = vmTest {
        val list = listOf(source("zulu"), source("alpha"), source("mike"))
        val vm = createViewModel()
        subscribe(vm)

        cachedSources.emit(list)
        runCurrent()

        vm.dataSources.value shouldBe DataSourcesState.Listed(list)
    }

    @Test
    fun `a cached empty list is listed empty`() = vmTest {
        val vm = createViewModel()
        subscribe(vm)

        cachedSources.emit(emptyList())
        runCurrent()

        vm.dataSources.value shouldBe DataSourcesState.Listed(emptyList())
    }

    @Test
    fun `refresh waits until access offers the data sources, then runs once`() = vmTest {
        val vm = createViewModel()

        val job = launch { vm.refreshWhileVisible() }
        runCurrent()
        coVerify(exactly = 0) { dataSourcesRepo.refresh() }

        accessState.value = access(offersDataSources = false)
        runCurrent()
        coVerify(exactly = 0) { dataSourcesRepo.refresh() }

        accessState.value = access(offersDataSources = true)
        runCurrent()
        coVerify(exactly = 1) { dataSourcesRepo.refresh() }
        job.isCompleted shouldBe true

        accessState.value = access(offersDataSources = true)
        runCurrent()
        coVerify(exactly = 1) { dataSourcesRepo.refresh() }
    }

    @Test
    fun `refresh runs on the default dispatcher, not the caller's`() = vmTest {
        val vmDefault = StandardTestDispatcher(testScheduler, name = "vm-default")
        var observed: ContinuationInterceptor? = null
        coEvery { dataSourcesRepo.refresh() } coAnswers {
            observed = currentCoroutineContext()[ContinuationInterceptor]
            DataSourcesRepo.RefreshResult.UPDATED
        }
        val vm = createViewModel(default = vmDefault)
        accessState.value = access(offersDataSources = true)

        vm.refreshWhileVisible()
        runCurrent()

        observed shouldBe vmDefault
    }

    @Test
    fun `cancelling the wait makes no refresh`() = vmTest {
        val vm = createViewModel()

        val job = launch { vm.refreshWhileVisible() }
        runCurrent()
        job.cancel()
        runCurrent()

        accessState.value = access(offersDataSources = true)
        runCurrent()

        coVerify(exactly = 0) { dataSourcesRepo.refresh() }
        job.isCancelled shouldBe true
    }

    @Test
    fun `only web links are opened`() = vmTest {
        val vm = createViewModel()

        vm.openUrl("https://source.example/")
        vm.openUrl("javascript:alert(1)")

        verify(exactly = 1) { webpageTool.open("https://source.example/") }
        verify(exactly = 0) { webpageTool.open("javascript:alert(1)") }
    }
}

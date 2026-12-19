package eu.darken.apl.map.ui.settings

import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.map.core.AircraftShapesRepo
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizeSteps
import eu.darken.apl.map.ui.RadarOpacitySteps
import eu.darken.apl.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.coroutine.TestDispatcherProvider

class MapSettingsViewModelTest : BaseTest() {

    private val dispatcher = UnconfinedTestDispatcher()

    private data class Info(
        override val isPro: Boolean,
        override val isSettled: Boolean,
        override val type: UpgradeRepo.Type = UpgradeRepo.Type.GPLAY,
        override val source: UpgradeRepo.Source? = null,
        override val error: Throwable? = null,
    ) : UpgradeRepo.Info

    private val styleValue = mockk<DataStoreValue<String>> {
        every { flow } returns MutableStateFlow(NativeMapStyle.LIBERTY.key)
    }
    private val restoreLastViewValue = mockk<DataStoreValue<Boolean>> {
        every { flow } returns MutableStateFlow(true)
    }
    private val textScaleValue = mockk<DataStoreValue<Float>> {
        every { flow } returns MutableStateFlow(1.5f)
        coEvery { update(any()) } returns DataStoreValue.Updated(1.5f, 1.5f)
    }
    private val iconScaleValue = mockk<DataStoreValue<Float>> {
        every { flow } returns MutableStateFlow(1f)
        coEvery { update(any()) } returns DataStoreValue.Updated(1f, 1f)
    }
    private val radarOpacityFlow = MutableStateFlow(MapSettings.DEFAULT_RADAR_OPACITY)
    private val radarOpacityValue = mockk<DataStoreValue<Float>> {
        every { flow } returns radarOpacityFlow
        coEvery { update(any()) } returns DataStoreValue.Updated(0.7f, 0.7f)
    }
    private val mapSettings = mockk<MapSettings> {
        every { nativeMapStyle } returns styleValue
        every { isRestoreLastViewEnabled } returns restoreLastViewValue
        every { mapTextScale } returns textScaleValue
        every { mapIconScale } returns iconScaleValue
        every { radarOpacity } returns radarOpacityValue
    }

    private val upgradeInfo = MutableStateFlow<UpgradeRepo.Info>(Info(isPro = true, isSettled = true))
    private val upgradeRepo = mockk<UpgradeRepo> {
        every { upgradeInfo } returns this@MapSettingsViewModelTest.upgradeInfo
    }

    @BeforeEach
    fun setup() {
        // viewModelScope is built on the main dispatcher
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel() = MapSettingsViewModel(
        dispatcherProvider = TestDispatcherProvider(dispatcher),
        mapSettings = mapSettings,
        upgradeRepo = upgradeRepo,
        shapesRepo = mockk<AircraftShapesRepo>(),
    )

    @Test
    fun `without Pro the style shows Automatic, the stored style is kept and returns with Pro`() = runTest(dispatcher) {
        val vm = createViewModel()
        val states = mutableListOf<MapSettingsViewModel.State>()
        backgroundScope.launch { vm.state.collect { states += it } }

        states.last().nativeMapStyle shouldBe NativeMapStyle.LIBERTY
        states.last().isUpgraded shouldBe true

        upgradeInfo.value = Info(isPro = false, isSettled = false)
        states.last().nativeMapStyle shouldBe NativeMapStyle.LIBERTY
        states.last().isUpgraded shouldBe false

        upgradeInfo.value = Info(isPro = false, isSettled = true)
        states.last().nativeMapStyle shouldBe NativeMapStyle.AUTO
        states.last().isUpgraded shouldBe false

        upgradeInfo.value = Info(isPro = true, isSettled = true)
        states.last().nativeMapStyle shouldBe NativeMapStyle.LIBERTY

        coVerify(exactly = 0) { styleValue.update(any()) }
    }

    @Test
    fun `stored factors map to the nearest step`() = runTest(dispatcher) {
        val vm = createViewModel()
        val states = mutableListOf<MapSettingsViewModel.State>()
        backgroundScope.launch { vm.state.collect { states += it } }

        states.last().textScaleStep shouldBe 8
        states.last().iconScaleStep shouldBe MapSizeSteps.defaultIndex
    }

    @Test
    fun `the stored radar opacity maps to its step`() = runTest(dispatcher) {
        val vm = createViewModel()
        val states = mutableListOf<MapSettingsViewModel.State>()
        backgroundScope.launch { vm.state.collect { states += it } }

        states.last().radarOpacityStep shouldBe RadarOpacitySteps.defaultIndex

        radarOpacityFlow.value = 0.3f
        states.last().radarOpacityStep shouldBe RadarOpacitySteps.factors.indexOf(0.3f)
    }

    @Test
    fun `setting the radar opacity stores it`() = runTest(dispatcher) {
        val vm = createViewModel()

        vm.setRadarOpacity(0.4f)

        val update = slot<(Float) -> Float?>()
        coVerify(exactly = 1) { radarOpacityValue.update(capture(update)) }
        update.captured(0.7f) shouldBe 0.4f
        coVerify(exactly = 0) { textScaleValue.update(any()) }
        coVerify(exactly = 0) { iconScaleValue.update(any()) }
    }

    @Test
    fun `setting the text scale stores it`() = runTest(dispatcher) {
        val vm = createViewModel()

        vm.setTextScale(1.25f)

        val update = slot<(Float) -> Float?>()
        coVerify(exactly = 1) { textScaleValue.update(capture(update)) }
        update.captured(1.5f) shouldBe 1.25f
        coVerify(exactly = 0) { iconScaleValue.update(any()) }
    }

    @Test
    fun `setting the icon scale stores it`() = runTest(dispatcher) {
        val vm = createViewModel()

        vm.setIconScale(0.8f)

        val update = slot<(Float) -> Float?>()
        coVerify(exactly = 1) { iconScaleValue.update(capture(update)) }
        update.captured(1f) shouldBe 0.8f
        coVerify(exactly = 0) { textScaleValue.update(any()) }
    }
}

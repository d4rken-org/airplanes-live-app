package eu.darken.apl.main.core

import eu.darken.apl.common.theming.ThemeColor
import eu.darken.apl.common.theming.ThemeMode
import eu.darken.apl.common.theming.ThemePalette
import eu.darken.apl.common.theming.ThemeStyle
import eu.darken.apl.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class EffectiveThemeTest : BaseTest() {

    private val stored = ThemeState(
        mode = ThemeMode.DARK,
        style = ThemeStyle.MATERIAL_YOU,
        color = ThemeColor.CUSTOM,
        customSeed = 0x123456,
        customPalette = ThemePalette.VIBRANT,
    )

    private fun upgrade(isPro: Boolean, isSettled: Boolean) = mockk<UpgradeRepo.Info> {
        every { this@mockk.isPro } returns isPro
        every { this@mockk.isSettled } returns isSettled
    }

    @Test
    fun `without Pro the default theme is drawn`() {
        stored.effective(upgrade(isPro = false, isSettled = true)) shouldBe ThemeState()
    }

    @Test
    fun `with Pro the stored theme is drawn`() {
        stored.effective(upgrade(isPro = true, isSettled = true)) shouldBe stored
    }

    @Test
    fun `while Pro isn't known the stored theme is drawn`() {
        stored.effective(upgrade(isPro = false, isSettled = false)) shouldBe stored
        stored.effective(null) shouldBe stored
    }

    @Test
    fun `without Pro the stored choice is kept, not reset`() = runBlocking<Unit> {
        val settings = mockk<GeneralSettings> {
            every { themeMode } returns mockk { every { flow } returns MutableStateFlow(stored.mode) }
            every { themeStyle } returns mockk { every { flow } returns MutableStateFlow(stored.style) }
            every { themeColor } returns mockk { every { flow } returns MutableStateFlow(stored.color) }
            every { themeCustomSeed } returns mockk { every { flow } returns MutableStateFlow(stored.customSeed) }
            every { themeCustomPalette } returns mockk { every { flow } returns MutableStateFlow(stored.customPalette) }
        }
        val upgrades = MutableSharedFlow<UpgradeRepo.Info>(replay = 1)
        val repo = mockk<UpgradeRepo> { every { upgradeInfo } returns upgrades }

        // Before the entitlement answer the stored theme is drawn
        settings.effectiveThemeState(repo).first() shouldBe stored

        upgrades.emit(upgrade(isPro = false, isSettled = true))
        settings.effectiveThemeState(repo).first { it == ThemeState() } shouldBe ThemeState()
        settings.themeState.first() shouldBe stored

        val proRepo = mockk<UpgradeRepo> { every { upgradeInfo } returns flowOf(upgrade(isPro = true, isSettled = true)) }
        settings.effectiveThemeState(proRepo).first { it != ThemeState() } shouldBe stored
    }
}

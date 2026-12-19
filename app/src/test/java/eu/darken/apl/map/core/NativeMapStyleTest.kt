package eu.darken.apl.map.core

import eu.darken.apl.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class NativeMapStyleTest : BaseTest() {

    private fun upgrade(isPro: Boolean, isSettled: Boolean) = mockk<UpgradeRepo.Info> {
        every { this@mockk.isPro } returns isPro
        every { this@mockk.isSettled } returns isSettled
    }

    @Test
    fun `without Pro every style draws as Automatic`() {
        val free = upgrade(isPro = false, isSettled = true)
        NativeMapStyle.entries.forEach { it.effective(free) shouldBe NativeMapStyle.AUTO }
    }

    @Test
    fun `with Pro, and while Pro isn't known, every style draws as stored`() {
        listOf(upgrade(isPro = true, isSettled = true), upgrade(isPro = false, isSettled = false)).forEach { upgrade ->
            NativeMapStyle.entries.forEach { it.effective(upgrade) shouldBe it }
        }
    }
}

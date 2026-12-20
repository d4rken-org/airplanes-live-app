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
    fun `with Pro every style draws as stored`() {
        val pro = upgrade(isPro = true, isSettled = true)
        NativeMapStyle.entries.forEach { it.effective(pro) shouldBe it }
    }

    @Test
    fun `an answer that doesn't confirm Pro draws every style as Automatic`() {
        val unknown = upgrade(isPro = false, isSettled = false)
        NativeMapStyle.entries.forEach { it.effective(unknown) shouldBe NativeMapStyle.AUTO }
    }
}

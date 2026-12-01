package eu.darken.apl.common.compose

import androidx.compose.runtime.saveable.SaverScope
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class BottomNavBarHidersTest : BaseTest() {

    private fun BottomNavBarHiders.saved(): ArrayList<String> =
        with(BottomNavBarHiders.Saver) { SaverScope { true }.save(this@saved) }!!

    private fun BottomNavBarHiders.savedKeys(): Set<String> = saved().toSet()

    private fun BottomNavBarHiders.roundTrip(): BottomNavBarHiders = BottomNavBarHiders.Saver.restore(saved())!!

    @Test
    fun `retainOnly drops keys that are not live and keeps the others`() {
        val hiders = BottomNavBarHiders().apply {
            setHidden("MAP:a", true)
            setHidden("MAP:b", true)
        }

        hiders.retainOnly(setOf("MAP:a", "SEARCH:c"))

        hiders.isHidden("MAP:a") shouldBe true
        hiders.isHidden("MAP:b") shouldBe false
        hiders.isHidden("SEARCH:c") shouldBe false
    }

    @Test
    fun `a key hidden again after it was dropped is hidden`() {
        val hiders = BottomNavBarHiders().apply { setHidden("MAP:a", true) }
        hiders.retainOnly(emptySet())
        hiders.isHidden("MAP:a") shouldBe false

        hiders.setHidden("MAP:a", true)

        hiders.isHidden("MAP:a") shouldBe true
    }

    @Test
    fun `turning hidden off shows the bar again`() {
        val hiders = BottomNavBarHiders().apply { setHidden("MAP:a", true) }

        hiders.setHidden("MAP:a", false)

        hiders.isHidden("MAP:a") shouldBe false
    }

    @Test
    fun `the hidden keys survive saving`() {
        val hiders = BottomNavBarHiders().apply {
            setHidden("MAP:a", true)
            setHidden("WATCH:b", true)
            setHidden("SEARCH:c", true)
            setHidden("SEARCH:c", false)
        }

        val restored = hiders.roundTrip()

        restored.savedKeys() shouldBe setOf("MAP:a", "WATCH:b")
        restored.isHidden("MAP:a") shouldBe true
        restored.isHidden("WATCH:b") shouldBe true
        restored.isHidden("SEARCH:c") shouldBe false
    }

    @Test
    fun `nothing hidden survives saving as nothing hidden`() {
        val restored = BottomNavBarHiders().roundTrip()

        restored.savedKeys() shouldBe emptySet()
        restored.isHidden("MAP:a") shouldBe false
    }
}

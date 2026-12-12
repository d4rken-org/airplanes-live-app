package eu.darken.apl.map.ui

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class ReplayNoteExplanationsTest : BaseTest() {

    private val launched = mutableListOf<Pair<String, Job>>()
    private val explanations = ReplayNoteExplanations { text -> Job().also { launched += text to it } }

    private fun job(index: Int) = launched[index].second

    @Test
    fun `each tap replaces the previous explanation`() {
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")
        explanations.show(ReplayNote.SIMPLIFIED, "simplified")
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")

        launched.map { it.first } shouldBe listOf("airborne", "simplified", "airborne")
        job(0).isCancelled shouldBe true
        job(1).isCancelled shouldBe true
        job(2).isCancelled shouldBe false
    }

    @Test
    fun `a chip that leaves takes its explanation along`() {
        explanations.show(ReplayNote.SIMPLIFIED, "simplified")

        explanations.keepOnly(setOf(ReplayNote.AIRBORNE_ONLY))

        job(0).isCancelled shouldBe true
    }

    @Test
    fun `a chip that stays keeps its explanation`() {
        explanations.show(ReplayNote.SIMPLIFIED, "simplified")

        explanations.keepOnly(setOf(ReplayNote.AIRBORNE_ONLY, ReplayNote.SIMPLIFIED))
        explanations.keepOnly(setOf(ReplayNote.SIMPLIFIED))

        job(0).isCancelled shouldBe false
    }

    @Test
    fun `the other chip leaving keeps the explanation`() {
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")
        explanations.show(ReplayNote.SIMPLIFIED, "simplified")

        explanations.keepOnly(setOf(ReplayNote.SIMPLIFIED))

        job(1).isCancelled shouldBe false
    }

    @Test
    fun `a hidden row ends the explanation`() {
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")

        explanations.keepOnly(emptySet())

        job(0).isCancelled shouldBe true
    }

    @Test
    fun `leaving the replay ends the explanation`() {
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")

        explanations.clear()

        job(0).isCancelled shouldBe true
    }

    @Test
    fun `a chip shown again after its explanation ended starts a new one`() {
        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")
        explanations.keepOnly(emptySet())
        explanations.keepOnly(setOf(ReplayNote.AIRBORNE_ONLY))

        explanations.show(ReplayNote.AIRBORNE_ONLY, "airborne")

        job(0).isCancelled shouldBe true
        job(1).isCancelled shouldBe false
    }
}

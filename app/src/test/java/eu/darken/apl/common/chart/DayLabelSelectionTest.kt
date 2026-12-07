package eu.darken.apl.common.chart

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class DayLabelSelectionTest : BaseTest() {

    // 10 px per x, every label 40 px wide, 6 px gap: a label needs 23 px to either edge and 46 px to its neighbour.
    private fun select(candidates: List<Double>, endX: Double, policy: DayLabelPolicy) = selectDayLabels(
        candidates = candidates,
        offset = { x -> (x * 10).toFloat() },
        width = { 40f },
        endOffset = (endX * 10).toFloat(),
        gap = 6f,
        policy = policy,
    )

    @Test
    fun `keep last keeps the last candidate even when it is tight against the end`() {
        select(listOf(10.0, 30.0), endX = 30.0, policy = DayLabelPolicy.KEEP_LAST) shouldBe listOf(10.0, 30.0)
    }

    @Test
    fun `keep last drops an earlier candidate that does not fit the start`() {
        select(listOf(1.0, 10.0, 30.0), endX = 30.0, policy = DayLabelPolicy.KEEP_LAST) shouldBe listOf(10.0, 30.0)
    }

    @Test
    fun `keep last keeps a single candidate that does not fit the start`() {
        select(listOf(1.0), endX = 30.0, policy = DayLabelPolicy.KEEP_LAST) shouldBe listOf(1.0)
    }

    @Test
    fun `keep last drops an earlier candidate that overlaps its neighbour`() {
        select(listOf(10.0, 26.0, 30.0), endX = 30.0, policy = DayLabelPolicy.KEEP_LAST) shouldBe listOf(10.0, 30.0)
    }

    @Test
    fun `fit both edges drops a candidate too close to the end`() {
        select(listOf(10.0, 29.0), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES) shouldBe listOf(10.0)
    }

    @Test
    fun `fit both edges drops the only remaining candidate when it is too close to the start`() {
        select(listOf(1.0, 29.0), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES).shouldBeEmpty()
    }

    @Test
    fun `fit both edges keeps neighbours that do not overlap`() {
        select(listOf(5.0, 10.0, 15.0, 20.0), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES) shouldBe
            listOf(5.0, 10.0, 15.0, 20.0)
    }

    @Test
    fun `fit both edges drops a neighbour that overlaps, keeping the rightmost`() {
        select(listOf(10.0, 18.0, 20.0), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES) shouldBe
            listOf(10.0, 20.0)
    }

    @Test
    fun `no candidates give no labels`() {
        select(emptyList(), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES).shouldBeEmpty()
        select(emptyList(), endX = 30.0, policy = DayLabelPolicy.KEEP_LAST).shouldBeEmpty()
    }

    @Test
    fun `fit both edges gives no labels when every candidate is rejected`() {
        select(listOf(1.0, 2.0, 29.0), endX = 30.0, policy = DayLabelPolicy.FIT_BOTH_EDGES).shouldBeEmpty()
    }
}

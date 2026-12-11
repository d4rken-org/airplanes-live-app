package eu.darken.apl.map.ui

import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class ReplaySheetTest : BaseTest() {

    @Test
    fun `the live map's sheet drags while something is selected`() {
        sheetSwipeEnabled(selected = true, inHistory = false, highlighted = false, stats = false) shouldBe true
        sheetSwipeEnabled(selected = false, inHistory = false, highlighted = false, stats = false) shouldBe false
    }

    @Test
    fun `a replay's sheet drags only while it shows Stats about its highlight, selected or not`() {
        sheetSwipeEnabled(selected = false, inHistory = true, highlighted = true, stats = true) shouldBe true
        sheetSwipeEnabled(selected = true, inHistory = true, highlighted = true, stats = true) shouldBe true
        sheetSwipeEnabled(selected = true, inHistory = true, highlighted = true, stats = false) shouldBe false
        sheetSwipeEnabled(selected = true, inHistory = true, highlighted = false, stats = true) shouldBe false
    }

    @Test
    fun `a replay's sheet refuses to hide while its highlight stays`() {
        replaySheetRefusesHidden(inHistory = true, highlighted = true, coveredBySheet = false) shouldBe true
    }

    @Test
    fun `the sheet hides once the highlight clears, the replay closes or another sheet covers the map`() {
        replaySheetRefusesHidden(inHistory = true, highlighted = false, coveredBySheet = false) shouldBe false
        replaySheetRefusesHidden(inHistory = false, highlighted = false, coveredBySheet = false) shouldBe false
        replaySheetRefusesHidden(inHistory = true, highlighted = true, coveredBySheet = true) shouldBe false
    }

    @Test
    fun `back collapses only an expanded Stats sheet in a replay`() {
        statsBackCollapses(inHistory = true, stats = true, expanded = true, coveredBySheet = false) shouldBe true
        statsBackCollapses(inHistory = true, stats = true, expanded = false, coveredBySheet = false) shouldBe false
        statsBackCollapses(inHistory = true, stats = false, expanded = true, coveredBySheet = false) shouldBe false
        statsBackCollapses(inHistory = false, stats = false, expanded = true, coveredBySheet = false) shouldBe false
        statsBackCollapses(inHistory = true, stats = true, expanded = true, coveredBySheet = true) shouldBe false
    }

    @Test
    fun `the Stats sheet stops below the timeline, which stops below the date bar`() {
        // 2000 - 200 - 8 - 300 - 8
        statsSheetMaxHeight(layoutHeight = 2000, dateBarBottom = 200, timelineHeight = 300, gap = 8, peek = 400) shouldBe 1484
    }

    @Test
    fun `the Stats sheet never caps below its peek`() {
        statsSheetMaxHeight(layoutHeight = 800, dateBarBottom = 200, timelineHeight = 300, gap = 8, peek = 400) shouldBe 400
    }

    @Test
    fun `until the date bar and the timeline are measured the Stats sheet caps at its peek`() {
        statsSheetMaxHeight(layoutHeight = 2000, dateBarBottom = 0, timelineHeight = 300, gap = 8, peek = 400) shouldBe 400
        statsSheetMaxHeight(layoutHeight = 2000, dateBarBottom = 200, timelineHeight = 0, gap = 8, peek = 400) shouldBe 400
    }

    @Test
    fun `a sheet that fills the height goes from 0 at its peek to 1 at the top`() {
        sheetProgressOf(offset = 800f, layoutHeight = 1000, peek = 200, expandedTop = 0, expanded = false) shouldBe 0f
        sheetProgressOf(offset = 400f, layoutHeight = 1000, peek = 200, expandedTop = 0, expanded = false) shouldBe 0.5f
        sheetProgressOf(offset = 0f, layoutHeight = 1000, peek = 200, expandedTop = 0, expanded = true) shouldBe 1f
    }

    @Test
    fun `a shorter sheet reaches 1 where its expanded top is`() {
        sheetProgressOf(offset = 800f, layoutHeight = 1000, peek = 200, expandedTop = 400, expanded = false) shouldBe 0f
        sheetProgressOf(offset = 600f, layoutHeight = 1000, peek = 200, expandedTop = 400, expanded = false) shouldBe 0.5f
        sheetProgressOf(offset = 400f, layoutHeight = 1000, peek = 200, expandedTop = 400, expanded = true) shouldBe 1f
    }

    @Test
    fun `progress stays within 0 and 1 beyond the anchors`() {
        sheetProgressOf(offset = 1000f, layoutHeight = 1000, peek = 200, expandedTop = 400, expanded = false) shouldBe 0f
        sheetProgressOf(offset = 300f, layoutHeight = 1000, peek = 200, expandedTop = 400, expanded = true) shouldBe 1f
    }

    @Test
    fun `without an offset or room to move the progress follows the settled value`() {
        sheetProgressOf(offset = null, layoutHeight = 1000, peek = 200, expandedTop = 0, expanded = true) shouldBe 1f
        sheetProgressOf(offset = null, layoutHeight = 1000, peek = 200, expandedTop = 0, expanded = false) shouldBe 0f
        sheetProgressOf(offset = 800f, layoutHeight = 1000, peek = 200, expandedTop = 800, expanded = false) shouldBe 0f
    }

    /**
     * Short screen, at density 1: layout 360, date bar bottom 64, timeline 120, gap 8 leave 160 for the expanded
     * Stats sheet. The screen's peek is min(glance, max(180, 0.6 * layout)) = min(182, 216) = 182 for a collapsed
     * Stats content of 182.
     */
    @Test
    fun `F11 on a short screen the Stats sheet's expanded cap is above its peek`() {
        val layoutHeight = 360
        val peek = 182
        val cap = statsSheetMaxHeight(layoutHeight = layoutHeight, dateBarBottom = 64, timelineHeight = 120, gap = 8, peek = peek)
        val minTravel = 48
        // While Stats is shown the screen's sheet peeks at this
        val statsPeek = statsPeekPx(peek, cap, minTravel)
        // As the screen derives the expanded top from the capped Stats height
        val expandedTop = maxOf(layoutHeight - maxOf(cap, statsPeek), 0)
        val halfway = (layoutHeight - statsPeek + expandedTop) / 2f
        val progress = sheetProgressOf(halfway, layoutHeight, statsPeek, expandedTop, expanded = false)

        withClue("cap $cap, peek $statsPeek, expanded top $expandedTop, progress halfway $progress") {
            statsPeekPx(peek, cap, minTravel) shouldBeLessThan cap
        }
    }

    // density 1, px = dp
    private fun assertTimelineClearsDateBar(
        layoutHeight: Int,
        dateBarBottom: Int,
        timelineHeight: Int,
        naturalPeek: Int,
    ) {
        val gap = 8
        val cap = statsSheetMaxHeight(layoutHeight, dateBarBottom, timelineHeight, gap = gap, peek = naturalPeek)
        val room = layoutHeight - dateBarBottom - timelineHeight - 2 * gap
        val peek = replaySheetPeekPx(
            naturalPeek,
            cap = cap,
            statsShown = true,
            statsHasFlight = true,
            layoutReady = true,
            minTravel = 48,
            minPeek = 48,
            room = room,
        )
        val timelineTop = layoutHeight - peek - gap - timelineHeight
        withClue(
            "layoutHeight=$layoutHeight dateBarBottom=$dateBarBottom timelineHeight=$timelineHeight gap=$gap " +
                "naturalPeek=$naturalPeek cap=$cap room=$room peek=$peek timelineTop=$timelineTop"
        ) {
            peek shouldBeLessThanOrEqual room
            timelineTop shouldBeGreaterThanOrEqual dateBarBottom + gap
        }
    }

    @Test
    fun `F31 resting Stats peek stays under the room below the date bar when the natural peek is 48 dp above it`() {
        assertTimelineClearsDateBar(layoutHeight = 400, dateBarBottom = 80, timelineHeight = 136, naturalPeek = 216)
    }

    @Test
    fun `F31 resting Stats peek stays under the room below the date bar when the room is below the natural peek minus the travel`() {
        assertTimelineClearsDateBar(layoutHeight = 400, dateBarBottom = 80, timelineHeight = 154, naturalPeek = 216)
    }
}

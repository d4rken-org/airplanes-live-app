package eu.darken.apl.map.ui

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class MapSymbolSizesTest : BaseTest() {

    private val linear13: (Float) -> Float = { it * 1.3f }

    @Test
    fun `icon factor 1 keeps the zoom scaling`() {
        zoomScale(1.0, 1f, 1f) shouldBe (0.35f plusOrMinus TOLERANCE)
        zoomScale(2.0, 1f, 1f) shouldBe (0.35f plusOrMinus TOLERANCE)
        zoomScale(4.0, 1f, 1f) shouldBe (0.475f plusOrMinus TOLERANCE)
        zoomScale(6.0, 1f, 1f) shouldBe (0.6f plusOrMinus TOLERANCE)
        zoomScale(7.5, 1f, 1f) shouldBe (0.7f plusOrMinus TOLERANCE)
        zoomScale(9.0, 1f, 1f) shouldBe (0.8f plusOrMinus TOLERANCE)
        zoomScale(12.0, 1f, 1f) shouldBe (0.8f plusOrMinus TOLERANCE)
        zoomScale(9.0, SELECTED_ICON_FACTOR, 1f) shouldBe (1.0f plusOrMinus TOLERANCE)
    }

    @Test
    fun `icon factor multiplies the zoom scaling`() {
        listOf(2.0, 4.0, 6.0, 7.5, 9.0).forEach { zoom ->
            zoomScale(zoom, 1f, 1.5f) shouldBe (zoomScale(zoom, 1f, 1f) * 1.5f plusOrMinus TOLERANCE)
            zoomScale(zoom, SELECTED_ICON_FACTOR, 1.5f) shouldBe
                (zoomScale(zoom, SELECTED_ICON_FACTOR, 1f) * 1.5f plusOrMinus TOLERANCE)
        }
    }

    @Test
    fun `badges are clamped far out, then scaled by the icon factor`() {
        fun badge(zoom: Double, factor: Float, icon: Float) = zoomScale(zoom, factor, icon) { badgeSize(it, icon) }

        // 0.35 at zoom 2 is below the minimum of 0.6
        badge(2.0, 1f, 1f) shouldBe (0.6f plusOrMinus TOLERANCE)
        badge(2.0, 1f, 1.75f) shouldBe (1.05f plusOrMinus TOLERANCE)
        badge(9.0, 1f, 1f) shouldBe (0.8f plusOrMinus TOLERANCE)
        badge(9.0, 1f, 1.75f) shouldBe (1.4f plusOrMinus TOLERANCE)
        badge(9.0, SELECTED_ICON_FACTOR, 1f) shouldBe (1.0f plusOrMinus TOLERANCE)
        badge(9.0, SELECTED_ICON_FACTOR, 1.75f) shouldBe (1.75f plusOrMinus TOLERANCE)
    }

    @Test
    fun `traffic badges move out with the icon factor`() {
        zoomScale(9.0, 1f, 1f, ::trafficBadgeShift) shouldBe (8f plusOrMinus TOLERANCE)
        zoomScale(9.0, 1f, 1.75f, ::trafficBadgeShift) shouldBe (14f plusOrMinus TOLERANCE)
        zoomScale(2.0, 1f, 1f, ::trafficBadgeShift) shouldBe (3.5f plusOrMinus TOLERANCE)
        zoomScale(2.0, 1f, 1.75f, ::trafficBadgeShift) shouldBe (6.125f plusOrMinus TOLERANCE)
    }

    @Test
    fun `selected badges sit at the scaled halo's edge`() {
        val radius = 15f
        listOf(2.0, 6.0, 9.0).forEach { zoom ->
            listOf(1f, 1.75f).forEach { icon ->
                val size = zoomScale(zoom, SELECTED_ICON_FACTOR, icon)
                val offset = zoomScale(zoom, SELECTED_ICON_FACTOR, icon) { selectedBadgeIconOffset(it, icon, radius) }
                val badge = zoomScale(zoom, SELECTED_ICON_FACTOR, icon) { badgeSize(it, icon) }

                // MapLibre multiplies the icon-offset by the badge's icon size
                offset * badge shouldBe (SELECTED_BADGE_OFFSET_PER_RADIUS * size * radius plusOrMinus TOLERANCE)
            }
        }
        // At zoom 9 the halo is 0.8 * 1.25 * 1.75 * 15 = 26.25 dp, the badge two thirds of that out
        val icon = 1.75f
        val badge = zoomScale(9.0, SELECTED_ICON_FACTOR, icon) { badgeSize(it, icon) }
        zoomScale(9.0, SELECTED_ICON_FACTOR, icon) { selectedBadgeIconOffset(it, icon, radius) } * badge shouldBe
            (17.5f plusOrMinus TOLERANCE)
    }

    @Test
    fun `aircraft label offset follows the icon factor only`() {
        val scales = MapScales(text = 1.5f, icon = 1.25f, fontScale = 1.3f, spToDp = linear13)

        aircraftLabelOffsetEm(scales) * scales.textSize(LABEL_SIZE) shouldBe (11f * 1.25f plusOrMinus TOLERANCE)
        aircraftLabelOffsetEm(MapScales()) shouldBe (1f plusOrMinus TOLERANCE)
    }

    @Test
    fun `selected label keeps its gap below the halo at any text size`() {
        val scales = MapScales(text = 1.5f, icon = 1.25f, fontScale = 1.3f, spToDp = linear13)
        val labelSize = scales.textSize(SELECTED_LABEL_SIZE)

        haloLabelOffsetEm(0.75f, 15f, labelSize) * labelSize shouldBe (0.75f * 15f + 4f plusOrMinus TOLERANCE)
        haloLabelOffsetEm(1f, 15f, SELECTED_LABEL_SIZE) shouldBe ((15f + 4f) / 12f plusOrMinus TOLERANCE)
    }

    @Test
    fun `followed label is drawn at the map's selected label size`() {
        val scales = MapScales(text = 1.5f, icon = 1.25f, fontScale = 1.3f, spToDp = linear13)

        followedLabelSize(scales, density = 2.625f) shouldBe (scales.textSize(SELECTED_LABEL_SIZE) * 2.625f plusOrMinus TOLERANCE)
        followedLabelSize(scales, density = 2.625f) shouldBe (12f * 1.3f * 1.5f * 2.625f plusOrMinus TOLERANCE)
        followedLabelSize(MapScales(), density = 2f) shouldBe (24f plusOrMinus TOLERANCE)
    }

    companion object {
        private const val TOLERANCE = 1e-4f
    }
}

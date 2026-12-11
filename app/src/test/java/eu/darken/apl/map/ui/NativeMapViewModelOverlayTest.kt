package eu.darken.apl.map.ui

import eu.darken.apl.map.core.overlay.OverlayState
import eu.darken.apl.map.ui.NativeMapViewModel.Companion.overlayOptions
import eu.darken.apl.map.ui.NativeMapViewModel.Companion.sigmetInfo
import eu.darken.apl.map.ui.NativeMapViewModel.Companion.windInfo
import eu.darken.apl.map.ui.NativeMapViewModel.OverlayOption
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetInfo
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetLegendItem
import eu.darken.apl.map.ui.NativeMapViewModel.WindBand
import eu.darken.apl.map.ui.NativeMapViewModel.WindLevelOption
import eu.darken.apl.server.api.OverlayCatalogResponse
import eu.darken.apl.server.api.OverlayDto
import eu.darken.apl.server.api.OverlayFrameDto
import eu.darken.apl.server.api.OverlayLegendItemDto
import eu.darken.apl.server.api.OverlayVectorStyleDto
import eu.darken.apl.server.api.OverlayWindBandDto
import eu.darken.apl.server.api.OverlayWindDto
import eu.darken.apl.server.api.OverlayWindJetDto
import eu.darken.apl.server.api.OverlayWindLevelDto
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class NativeMapViewModelOverlayTest : BaseTest() {

    private fun overlay(
        id: String,
        status: String = OverlayDto.STATUS_AVAILABLE,
        access: String = OverlayDto.ACCESS_ALLOWED,
        kind: String = OverlayDto.KIND_VECTOR,
    ) = OverlayDto(
        id = id,
        kind = kind,
        category = OverlayDto.CATEGORY_AIRSPACE,
        coverage = listOf("United States"),
        title = "Title of $id",
        forecast = false,
        attribution = emptyList(),
        status = status,
        access = access,
        minZoom = 0,
        maxZoom = 12,
        tileSize = 512,
        refreshSeconds = 300,
    )

    private val catalog = OverlayCatalogResponse(
        generatedAt = 1_794_225_640_000L,
        overlays = listOf(
            overlay(OverlayDto.ID_RESTRICTIONS),
            overlay(OverlayDto.ID_RADAR, status = OverlayDto.STATUS_UNAVAILABLE),
            overlay(OverlayDto.ID_MILITARY, access = OverlayDto.ACCESS_UPGRADE_REQUIRED),
        ),
    )

    @Test
    fun `nothing is listed while overlays are not offered`() {
        overlayOptions(OverlayState(catalog = catalog, offered = false), emptySet()) shouldBe emptyList()
    }

    @Test
    fun `nothing is listed before the catalog was read`() {
        overlayOptions(OverlayState(catalog = null, offered = true), emptySet()) shouldBe emptyList()
    }

    @Test
    fun `the catalog's overlays are listed in its order with the stored choice`() {
        overlayOptions(OverlayState(catalog = catalog, offered = true), setOf(OverlayDto.ID_RADAR)) shouldBe listOf(
            OverlayOption(
                id = OverlayDto.ID_RESTRICTIONS,
                title = "Title of ${OverlayDto.ID_RESTRICTIONS}",
                checked = false,
                locked = false,
                available = true,
            ),
            OverlayOption(
                id = OverlayDto.ID_RADAR,
                title = "Title of ${OverlayDto.ID_RADAR}",
                checked = true,
                locked = false,
                available = false,
            ),
            OverlayOption(
                id = OverlayDto.ID_MILITARY,
                title = "Title of ${OverlayDto.ID_MILITARY}",
                checked = false,
                locked = true,
                available = true,
            ),
        )
    }

    @Test
    fun `overlays of a kind this build can't draw are not listed`() {
        val withUnknown = catalog.copy(
            overlays = listOf(
                overlay("future", kind = "future"),
                overlay(OverlayDto.ID_RADAR, status = OverlayDto.STATUS_UNAVAILABLE, kind = OverlayDto.KIND_RASTER),
                overlay("satellite", kind = OverlayDto.KIND_RASTER),
                overlay(OverlayDto.ID_RESTRICTIONS),
                overlay("future-locked", kind = "future", access = OverlayDto.ACCESS_UPGRADE_REQUIRED),
                overlay(OverlayDto.ID_MILITARY, kind = "future"),
                overlay(OverlayDto.ID_AIRSPACE, access = OverlayDto.ACCESS_UPGRADE_REQUIRED),
            ),
        )

        overlayOptions(
            OverlayState(catalog = withUnknown, offered = true),
            setOf("future", OverlayDto.ID_MILITARY),
        ).map { it.id } shouldBe listOf(OverlayDto.ID_RADAR, "satellite", OverlayDto.ID_RESTRICTIONS, OverlayDto.ID_AIRSPACE)
    }

    @Test
    fun `while blocked the overlays stay listed with the stored choice but none is available or offers the upgrade`() {
        val options = overlayOptions(
            OverlayState(catalog = catalog, offered = true, block = OverlayState.Block.REVOKED),
            setOf(OverlayDto.ID_RESTRICTIONS),
        )

        options.map { it.id } shouldBe listOf(OverlayDto.ID_RESTRICTIONS, OverlayDto.ID_RADAR, OverlayDto.ID_MILITARY)
        options.map { it.checked } shouldBe listOf(true, false, false)
        options.map { it.available } shouldBe listOf(false, false, false)
        options.map { it.locked } shouldBe listOf(false, false, false)
    }

    private val windCatalog = catalog.copy(
        overlays = catalog.overlays + overlay(OverlayDto.ID_WIND, kind = OverlayDto.KIND_WIND).copy(
            wind = OverlayWindDto(
                levels = listOf("sfc", "fl100", "fl180", "fl340").map {
                    OverlayWindLevelDto(
                        id = it,
                        title = it,
                        directionProperty = "${it}_dir",
                        speedProperty = "${it}_kt",
                    )
                },
                defaultLevel = "fl180",
                jet = OverlayWindJetDto(level = "fl340", minZoom = 0, maxZoom = 5, tileSize = 256, bands = emptyList()),
            ),
        ),
    )

    private val windBands = listOf(
        OverlayWindBandDto(minKt = 60, color = "#ffd54f", opacity = 0.35),
        OverlayWindBandDto(minKt = 100, color = "#ff8f00", opacity = 0.45),
        OverlayWindBandDto(minKt = 140, color = "#d84315", opacity = 0.55),
    )

    private fun windInfoCatalog(
        access: String = OverlayDto.ACCESS_ALLOWED,
        frame: OverlayFrameDto? = OverlayFrameDto(id = "f1", time = 1_794_225_600_000L, parts = emptyList()),
    ): OverlayCatalogResponse {
        val wind = windCatalog.overlays.single { it.id == OverlayDto.ID_WIND }
        val withLegend = wind.copy(
            access = access,
            frame = frame,
            wind = wind.wind!!.copy(
                levels = wind.wind.levels.map { it.copy(title = it.id.uppercase()) },
                jet = wind.wind.jet.copy(bands = windBands),
            ),
        )
        return windCatalog.copy(overlays = windCatalog.overlays.map { if (it.id == OverlayDto.ID_WIND) withLegend else it })
    }

    @Test
    fun `there is no wind info before the catalog was read or without a wind overlay in it`() {
        windInfo(OverlayState(catalog = null, offered = true)) shouldBe null
        windInfo(OverlayState(catalog = catalog, offered = true)) shouldBe null
    }

    @Test
    fun `the wind info lists the catalog's levels and jet bands in its order`() {
        val info = windInfo(OverlayState(catalog = windInfoCatalog(), offered = true))!!

        info.levels shouldBe listOf(
            WindLevelOption(id = "sfc", title = "SFC"),
            WindLevelOption(id = "fl100", title = "FL100"),
            WindLevelOption(id = "fl180", title = "FL180"),
            WindLevelOption(id = "fl340", title = "FL340"),
        )
        info.bands shouldBe listOf(
            WindBand(minKt = 60, color = "#ffd54f", opacity = 0.35),
            WindBand(minKt = 100, color = "#ff8f00", opacity = 0.45),
            WindBand(minKt = 140, color = "#d84315", opacity = 0.55),
        )
    }

    @Test
    fun `the wind info carries the catalog's default level`() {
        windInfo(OverlayState(catalog = windInfoCatalog(), offered = true))!!.defaultLevel shouldBe "fl180"
    }

    @Test
    fun `the wind info's valid time is the frame's, none for a locked overlay without a frame`() {
        windInfo(OverlayState(catalog = windInfoCatalog(), offered = true))!!.validTime shouldBe 1_794_225_600_000L

        val locked = windInfoCatalog(access = OverlayDto.ACCESS_UPGRADE_REQUIRED, frame = null)
        windInfo(OverlayState(catalog = locked, offered = true))!!.validTime shouldBe null
    }

    private val sigmetStyle = OverlayVectorStyleDto(
        lineColor = "#E53935",
        lineWidth = 1.5,
        fillColor = "#E53935",
        fillOpacity = 0.15,
        labelProperty = "label",
        colorProperty = "color",
    )

    private fun sigmetCatalog(
        legend: List<OverlayLegendItemDto>?,
        style: OverlayVectorStyleDto? = sigmetStyle,
        access: String = OverlayDto.ACCESS_ALLOWED,
    ) = catalog.copy(
        overlays = catalog.overlays + overlay(OverlayDto.ID_SIGMETS, access = access).copy(style = style, legend = legend),
    )

    @Test
    fun `there is no SIGMET info before the catalog was read or without a SIGMETs overlay in it`() {
        sigmetInfo(OverlayState(catalog = null, offered = true)) shouldBe null
        sigmetInfo(OverlayState(catalog = catalog, offered = true)) shouldBe null
    }

    @Test
    fun `the SIGMET info has the style's fill opacity and the legend in catalog order`() {
        val legend = listOf(
            OverlayLegendItemDto(id = "ts", title = "Thunderstorm", color = "#E53935"),
            OverlayLegendItemDto(id = "tc", title = "Tropical cyclone", color = "#AD1457"),
            OverlayLegendItemDto(id = "dust", title = null, color = "#FDD835"),
        )

        sigmetInfo(OverlayState(catalog = sigmetCatalog(legend), offered = true)) shouldBe SigmetInfo(
            fillOpacity = 0.15,
            items = listOf(
                SigmetLegendItem(id = "ts", title = "Thunderstorm", color = "#E53935"),
                SigmetLegendItem(id = "tc", title = "Tropical cyclone", color = "#AD1457"),
                SigmetLegendItem(id = "dust", title = null, color = "#FDD835"),
            ),
        )
    }

    @Test
    fun `a SIGMETs overlay without a legend has no items`() {
        sigmetInfo(OverlayState(catalog = sigmetCatalog(legend = null), offered = true)) shouldBe SigmetInfo(
            fillOpacity = 0.15,
            items = emptyList(),
        )
    }

    @Test
    fun `legend items without an id or a colour are skipped`() {
        val legend = listOf(
            OverlayLegendItemDto(id = null, title = "No id", color = "#000000"),
            OverlayLegendItemDto(id = "ts", title = "Thunderstorm", color = "#E53935"),
            OverlayLegendItemDto(id = " ", title = "Blank id", color = "#000000"),
            OverlayLegendItemDto(id = "ice", title = "Icing", color = null),
            OverlayLegendItemDto(id = "va", title = "Volcanic ash", color = ""),
            OverlayLegendItemDto(id = "mtw", title = null, color = "#6D4C41"),
        )

        sigmetInfo(OverlayState(catalog = sigmetCatalog(legend), offered = true))!!.items shouldBe listOf(
            SigmetLegendItem(id = "ts", title = "Thunderstorm", color = "#E53935"),
            SigmetLegendItem(id = "mtw", title = null, color = "#6D4C41"),
        )
    }

    @Test
    fun `a locked SIGMETs overlay without a style keeps its legend without a fill opacity`() {
        val locked = sigmetCatalog(
            legend = listOf(OverlayLegendItemDto(id = "ts", title = "Thunderstorm", color = "#E53935")),
            style = null,
            access = OverlayDto.ACCESS_UPGRADE_REQUIRED,
        )

        sigmetInfo(OverlayState(catalog = locked, offered = true)) shouldBe SigmetInfo(
            fillOpacity = null,
            items = listOf(SigmetLegendItem(id = "ts", title = "Thunderstorm", color = "#E53935")),
        )
    }
}

package eu.darken.apl.map.core.overlay

import eu.darken.apl.server.api.OverlayAttributionDto
import eu.darken.apl.server.api.OverlayCatalogResponse
import eu.darken.apl.server.api.OverlayDto
import eu.darken.apl.server.api.OverlayFrameDto
import eu.darken.apl.server.api.OverlayVectorStyleDto
import eu.darken.apl.server.api.OverlayWindBandDto
import eu.darken.apl.server.api.OverlayWindDto
import eu.darken.apl.server.api.OverlayWindJetDto
import eu.darken.apl.server.api.OverlayWindLevelDto
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import testhelper.BaseTest

class OverlayLayersTest : BaseTest() {

    private fun drawable(
        overlays: List<OverlayDto>,
        enabled: Set<String> = ALL,
        isBlocked: Boolean = false,
        baseUrl: String = BASE_URL,
    ) = OverlayLayers.drawable(overlays, enabled, isBlocked, baseUrl)

    @Test
    fun `the tile template keeps its placeholders, with or without a trailing slash on the base URL`() {
        val expected = "https://api.example.test/api/v1/overlays/radar/$RADAR_FRAME/{z}/{x}/{y}.png"

        drawable(listOf(radar()), baseUrl = "https://api.example.test/").single().tiles shouldBe expected
        drawable(listOf(radar()), baseUrl = "https://api.example.test").single().tiles shouldBe expected
    }

    @Test
    fun `only overlays switched on are drawn, in catalog order`() {
        val catalog = listOf(radar(), restrictions(), military())

        drawable(catalog, enabled = setOf(OverlayDto.ID_MILITARY, OverlayDto.ID_RADAR)).map { it.id } shouldBe
            listOf(OverlayDto.ID_RADAR, OverlayDto.ID_MILITARY)
        drawable(catalog, enabled = emptySet()).shouldBeEmpty()
    }

    @Test
    fun `unavailable, locked, tile-less and unknown overlays are not drawn`() {
        val catalog = listOf(
            radar().copy(status = OverlayDto.STATUS_UNAVAILABLE),
            restrictions().copy(access = OverlayDto.ACCESS_UPGRADE_REQUIRED),
            military().copy(tiles = null),
            radar().copy(id = "lightning", kind = "heatmap"),
        )

        drawable(catalog, enabled = ALL + "lightning").shouldBeEmpty()
    }

    @Test
    fun `raster and vector overlays can be drawn, other kinds can't`() {
        OverlayLayers.canDraw(radar()) shouldBe true
        OverlayLayers.canDraw(restrictions()) shouldBe true
        OverlayLayers.canDraw(radar().copy(id = "lightning", kind = "heatmap")) shouldBe false
    }

    @Test
    fun `the kind decides, not the id`() {
        OverlayLayers.canDraw(radar().copy(id = "satellite")) shouldBe true
        OverlayLayers.canDraw(military().copy(kind = "future")) shouldBe false
    }

    @Test
    fun `a locked or unavailable vector overlay without tiles or style can still be drawn`() {
        val bare = restrictions().copy(tiles = null, frame = null, bounds = null, sourceLayer = null, style = null)

        OverlayLayers.canDraw(bare.copy(access = OverlayDto.ACCESS_UPGRADE_REQUIRED)) shouldBe true
        OverlayLayers.canDraw(bare.copy(status = OverlayDto.STATUS_UNAVAILABLE)) shouldBe true
    }

    @Test
    fun `nothing is drawn while overlays are blocked`() {
        drawable(listOf(radar(), restrictions(), military()), isBlocked = true).shouldBeEmpty()
    }

    @Test
    fun `a raster overlay keeps its tile size, zoom range and bounds`() {
        val spec = drawable(listOf(radar())).single()

        spec.drawing shouldBe OverlaySpec.Raster(tileSize = 256, opacity = OverlayLayers.RADAR_OPACITY)
        spec.minZoom shouldBe 0
        spec.maxZoom shouldBe 10
        spec.bounds shouldBe OverlaySpec.Bounds(west = -152.0, south = 20.0, east = 69.0, north = 74.0)
        spec.sourceId shouldBe "apl-overlay-radar"
        spec.layerIds shouldBe listOf("apl-overlay-radar-raster")
    }

    @Test
    fun `the radar is drawn partly see-through, other raster overlays opaque`() {
        val catalog = listOf(radar(), radar().copy(id = "satellite"))

        val (radar, satellite) = drawable(catalog, enabled = ALL + "satellite")

        (radar.drawing as OverlaySpec.Raster).opacity shouldBe OverlayLayers.RADAR_OPACITY
        (satellite.drawing as OverlaySpec.Raster).opacity shouldBe 1.0
    }

    @Test
    fun `a vector overlay with a label property gets fill, line and labels in its fixed colours`() {
        val spec = drawable(listOf(restrictions())).single()

        spec.drawing shouldBe OverlaySpec.Vector(
            sourceLayer = "restrictions",
            lineColor = "#ff0000",
            lineWidth = 2.0,
            fillColor = "#ff0000",
            fillOpacity = 0.08,
            labelProperty = "label",
            colorProperty = null,
        )
        spec.layerIds shouldBe listOf(
            "apl-overlay-restrictions-fill",
            "apl-overlay-restrictions-line",
            "apl-overlay-restrictions-label",
        )
    }

    @Test
    fun `a vector overlay without a label property gets no labels, a colour property colours by feature`() {
        val spec = drawable(listOf(military())).single()

        (spec.drawing as OverlaySpec.Vector).colorProperty shouldBe "color"
        (spec.drawing as OverlaySpec.Vector).labelProperty shouldBe null
        spec.layerIds shouldBe listOf("apl-overlay-military-fill", "apl-overlay-military-line")
    }

    @Test
    fun `a wind overlay becomes barbs at every level plus the jet stream shading`() {
        val spec = drawable(listOf(wind())).single()

        spec.tiles shouldBe "https://api.example.test/api/v1/overlays/wind/$WIND_FRAME/{z}/{x}/{y}.mvt"
        spec.minZoom shouldBe 0
        spec.maxZoom shouldBe 7
        spec.drawing shouldBe OverlaySpec.Wind(
            sourceLayer = "wind",
            levels = listOf(
                OverlaySpec.Wind.Level(id = "sfc", directionProperty = "sfc_dir", speedProperty = "sfc_kt"),
                OverlaySpec.Wind.Level(id = "fl100", directionProperty = "fl100_dir", speedProperty = "fl100_kt"),
                OverlaySpec.Wind.Level(id = "fl180", directionProperty = "fl180_dir", speedProperty = "fl180_kt"),
                OverlaySpec.Wind.Level(id = "fl340", directionProperty = "fl340_dir", speedProperty = "fl340_kt"),
            ),
            defaultLevel = "fl340",
            jet = OverlaySpec.Wind.Jet(
                level = "fl340",
                tiles = "https://api.example.test/api/v1/overlays/wind/$WIND_FRAME/{z}/{x}/{y}.png",
                minZoom = 0,
                maxZoom = 6,
                tileSize = 256,
            ),
        )
        spec.sourceIds shouldBe listOf("apl-overlay-wind", "apl-overlay-wind-jet")
        spec.layerIds shouldBe listOf("apl-overlay-wind-jet-raster", "apl-overlay-wind-barbs")
        spec.anchorLayerId shouldBe "apl-overlay-wind-barbs"
    }

    @Test
    fun `a wind overlay without jet tiles is only barbs`() {
        val spec = drawable(listOf(wind(withJetTiles = false))).single()

        (spec.drawing as OverlaySpec.Wind).jet shouldBe null
        spec.sourceIds shouldBe listOf("apl-overlay-wind")
        spec.layerIds shouldBe listOf("apl-overlay-wind-barbs")
        spec.anchorLayerId shouldBe "apl-overlay-wind-barbs"
    }

    @Test
    fun `locked, unavailable and incomplete wind overlays are not drawn`() {
        listOf(
            wind(access = OverlayDto.ACCESS_UPGRADE_REQUIRED),
            wind(status = OverlayDto.STATUS_UNAVAILABLE),
            wind().copy(wind = null),
            wind().let { it.copy(wind = it.wind!!.copy(levels = emptyList())) },
            wind().copy(sourceLayer = null),
            wind().copy(tiles = null),
        ).forEach { overlay ->
            drawable(listOf(overlay)).shouldBeEmpty()
        }
    }

    @Test
    fun `a wind overlay can be drawn, also while locked`() {
        OverlayLayers.canDraw(wind()) shouldBe true
        OverlayLayers.canDraw(wind(access = OverlayDto.ACCESS_UPGRADE_REQUIRED)) shouldBe true
    }

    @Test
    fun `the anchor of a raster or vector overlay is its lowest layer`() {
        val (radar, restrictions) = drawable(listOf(radar(), restrictions()))

        radar.anchorLayerId shouldBe "apl-overlay-radar-raster"
        restrictions.anchorLayerId shouldBe "apl-overlay-restrictions-fill"
        radar.sourceIds shouldBe listOf("apl-overlay-radar")
        restrictions.sourceIds shouldBe listOf("apl-overlay-restrictions")
    }

    @Test
    fun `the jet goes below the base map's first place names, also when overlays are above them`() {
        val layers = listOf(
            "background",
            "water",
            "place_country",
            "place_city",
            "apl-overlay-radar-raster",
            "apl-overlay-wind-barbs",
            "apl-watch-zone-fill-layer",
        )

        OverlayLayers.jetBelowLayerId(layers, setOf("place_country", "place_city")) shouldBe "place_country"
    }

    @Test
    fun `without place names the jet goes below the lowest overlay layer other than a jet`() {
        val layers = listOf(
            "background",
            "apl-overlay-wind-jet-raster",
            "apl-overlay-radar-raster",
            "apl-overlay-wind-barbs",
            "apl-watch-zone-fill-layer",
        )

        OverlayLayers.jetBelowLayerId(layers, setOf("apl-overlay-wind-barbs")) shouldBe "apl-overlay-radar-raster"
    }

    @Test
    fun `without place names or overlay layers the jet goes right below the app's own layers`() {
        OverlayLayers.jetBelowLayerId(listOf("background", "water", "apl-watch-zone-fill-layer"), emptySet()) shouldBe
            null
    }

    @Test
    fun `the app's own symbol layers are not taken for the base map's place names`() {
        val layers = listOf(
            "background",
            "apl-overlay-restrictions-fill",
            "apl-overlay-restrictions-label",
            "apl-watch-zone-fill-layer",
            "apl-world-airports-layer",
        )
        val symbols = setOf("apl-overlay-restrictions-label", "apl-world-airports-layer")

        OverlayLayers.jetBelowLayerId(layers, symbols) shouldBe "apl-overlay-restrictions-fill"
        OverlayLayers.jetBelowLayerId(listOf("background", "apl-world-airports-layer"), symbols) shouldBe null
    }

    @Test
    fun `attribution is a link per source, escaped`() {
        val overlay = radar().copy(
            attribution = listOf(
                OverlayAttributionDto("EUMETNET OPERA (CC BY 4.0)", "https://example.test/opera"),
                OverlayAttributionDto("Rock & <Roll> \"Radar\"", "https://example.test/?a=1&b=\"2\""),
            ),
        )

        drawable(listOf(overlay)).single().attribution shouldBe
            "<a href=\"https://example.test/opera\">EUMETNET OPERA (CC BY 4.0)</a> " +
            "<a href=\"https://example.test/?a=1&amp;b=&quot;2&quot;\">Rock &amp; &lt;Roll&gt; &quot;Radar&quot;</a>"
        drawable(listOf(radar().copy(attribution = emptyList()))).single().attribution shouldBe ""
    }

    @Test
    fun `a new frame changes the spec, reading the same catalog again does not`() {
        val first = OverlayCatalogResponse(generatedAt = 1_794_225_640_000L, overlays = listOf(radar(), restrictions()))
        val again = OverlayCatalogResponse(
            generatedAt = 1_794_225_940_000L,
            overlays = listOf(radar().copy(coverage = listOf("Europe", "Poland")), restrictions()),
        )
        val next = OverlayCatalogResponse(
            generatedAt = 1_794_225_940_000L,
            overlays = listOf(radar(frame = "7a1d02c3e9b8"), restrictions()),
        )

        drawable(again.overlays) shouldBe drawable(first.overlays)
        drawable(next.overlays)[0] shouldNotBe drawable(first.overlays)[0]
        drawable(next.overlays)[1] shouldBe drawable(first.overlays)[1]
    }

    companion object {
        const val BASE_URL = "https://api.example.test/"
        const val RADAR_FRAME = "3f9c2a1b7d40"
        const val WIND_FRAME = "5e8b1c0d2a77"
        val ALL = setOf(OverlayDto.ID_RADAR, OverlayDto.ID_RESTRICTIONS, OverlayDto.ID_MILITARY, OverlayDto.ID_WIND)

        fun radar(frame: String = RADAR_FRAME) = OverlayDto(
            id = OverlayDto.ID_RADAR,
            kind = OverlayDto.KIND_RASTER,
            category = OverlayDto.CATEGORY_WEATHER,
            coverage = listOf("Europe"),
            title = "Rain radar",
            forecast = false,
            attribution = listOf(OverlayAttributionDto("EUMETNET OPERA (CC BY 4.0)", "https://example.test/opera")),
            status = OverlayDto.STATUS_AVAILABLE,
            access = OverlayDto.ACCESS_ALLOWED,
            tiles = "/api/v1/overlays/radar/$frame/{z}/{x}/{y}.png",
            minZoom = 0,
            maxZoom = 10,
            tileSize = 256,
            bounds = listOf(-152.0, 20.0, 69.0, 74.0),
            frame = OverlayFrameDto(id = frame, time = 1_794_225_300_000L, parts = emptyList()),
            refreshSeconds = 300,
        )

        fun restrictions(frame: String = "a41c09e2b6f3") = OverlayDto(
            id = OverlayDto.ID_RESTRICTIONS,
            kind = OverlayDto.KIND_VECTOR,
            category = OverlayDto.CATEGORY_AIRSPACE,
            coverage = listOf("United States"),
            title = "Flight restrictions",
            forecast = false,
            attribution = listOf(OverlayAttributionDto("FAA via tar1090-aux", "https://example.test/aux")),
            status = OverlayDto.STATUS_AVAILABLE,
            access = OverlayDto.ACCESS_ALLOWED,
            tiles = "/api/v1/overlays/restrictions/$frame/{z}/{x}/{y}.mvt",
            minZoom = 0,
            maxZoom = 12,
            tileSize = 512,
            bounds = listOf(-158.1, 19.6, -67.2, 61.3),
            frame = OverlayFrameDto(id = frame, time = 1_794_204_000_000L, parts = emptyList()),
            refreshSeconds = 300,
            sourceLayer = "restrictions",
            style = OverlayVectorStyleDto(
                lineColor = "#ff0000",
                lineWidth = 2.0,
                fillColor = "#ff0000",
                fillOpacity = 0.08,
                labelProperty = "label",
            ),
        )

        fun military(frame: String = "c0ffee123456") = OverlayDto(
            id = OverlayDto.ID_MILITARY,
            kind = OverlayDto.KIND_VECTOR,
            category = OverlayDto.CATEGORY_AIRSPACE,
            coverage = listOf("United States", "Germany"),
            title = "Military airspace",
            forecast = false,
            attribution = emptyList(),
            status = OverlayDto.STATUS_AVAILABLE,
            access = OverlayDto.ACCESS_ALLOWED,
            tiles = "/api/v1/overlays/military/$frame/{z}/{x}/{y}.mvt",
            minZoom = 0,
            maxZoom = 12,
            tileSize = 512,
            bounds = listOf(-170.0, 15.0, 30.0, 70.0),
            frame = OverlayFrameDto(id = frame, time = 1_794_204_000_000L, parts = emptyList()),
            refreshSeconds = 3600,
            sourceLayer = "military",
            style = OverlayVectorStyleDto(
                lineColor = "#4895ef",
                lineWidth = 1.5,
                fillColor = "#4895ef",
                fillOpacity = 0.1,
                colorProperty = "color",
            ),
        )

        private fun windLevel(id: String, title: String) = OverlayWindLevelDto(
            id = id,
            title = title,
            directionProperty = "${id}_dir",
            speedProperty = "${id}_kt",
        )

        /** Locked and unavailable entries come without tiles, frame and bounds, as the server sends them. */
        fun wind(
            frame: String = WIND_FRAME,
            access: String = OverlayDto.ACCESS_ALLOWED,
            status: String = OverlayDto.STATUS_AVAILABLE,
            withJetTiles: Boolean = true,
        ): OverlayDto {
            val served = access == OverlayDto.ACCESS_ALLOWED && status == OverlayDto.STATUS_AVAILABLE
            return OverlayDto(
                id = OverlayDto.ID_WIND,
                kind = OverlayDto.KIND_WIND,
                category = OverlayDto.CATEGORY_WEATHER,
                coverage = listOf("World"),
                title = "Wind",
                forecast = true,
                attribution = listOf(OverlayAttributionDto("NOAA GFS", "https://example.test/gfs")),
                status = status,
                access = access,
                tiles = "/api/v1/overlays/wind/$frame/{z}/{x}/{y}.mvt".takeIf { served },
                minZoom = 0,
                maxZoom = 7,
                tileSize = 512,
                bounds = listOf(-180.0, -85.0, 180.0, 85.0).takeIf { status == OverlayDto.STATUS_AVAILABLE },
                frame = OverlayFrameDto(id = frame, time = 1_794_225_600_000L, parts = emptyList()).takeIf { served },
                refreshSeconds = 3600,
                sourceLayer = "wind",
                wind = OverlayWindDto(
                    levels = listOf(
                        windLevel("sfc", "Surface").copy(aboveGroundM = 10),
                        windLevel("fl100", "FL100").copy(pressureHpa = 700),
                        windLevel("fl180", "FL180").copy(pressureHpa = 500),
                        windLevel("fl340", "FL340").copy(pressureHpa = 250),
                    ),
                    defaultLevel = "fl340",
                    jet = OverlayWindJetDto(
                        level = "fl340",
                        tiles = "/api/v1/overlays/wind/$frame/{z}/{x}/{y}.png".takeIf { served && withJetTiles },
                        minZoom = 0,
                        maxZoom = 6,
                        tileSize = 256,
                        bands = listOf(
                            OverlayWindBandDto(minKt = 70, color = "#FFD54F", opacity = 0.18),
                            OverlayWindBandDto(minKt = 100, color = "#FFA726", opacity = 0.26),
                            OverlayWindBandDto(minKt = 130, color = "#F4511E", opacity = 0.34),
                            OverlayWindBandDto(minKt = 160, color = "#C62828", opacity = 0.42),
                        ),
                    ),
                ),
            )
        }
    }
}

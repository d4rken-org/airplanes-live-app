package eu.darken.apl.map.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.compose.PreviewWrapper
import eu.darken.apl.common.time.bestDateTimeFormatter
import eu.darken.apl.common.units.AircraftUnits
import eu.darken.apl.common.units.DistanceUnit
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.overlay.OverlaySpec
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetInfo
import eu.darken.apl.map.ui.NativeMapViewModel.SigmetLegendItem
import eu.darken.apl.map.ui.NativeMapViewModel.WindBand
import eu.darken.apl.map.ui.NativeMapViewModel.WindInfo
import eu.darken.apl.map.ui.NativeMapViewModel.WindLevelOption
import eu.darken.apl.server.api.OverlayDto
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.After
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelper.BaseComposeTest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

private const val MILITARY_OFF = "Highlight military is off"
private const val WATCH_OFF = "Highlight watched is off"
private const val PREDICTED_PATH_OFF = "Predict flight path is off"

class MapLegendTest : BaseComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val originalZone: TimeZone = TimeZone.getDefault()

    @After
    fun restoreZone() {
        TimeZone.setDefault(originalZone)
    }

    @Test
    fun `the scale lists every altitude colour but ground, highest first`() {
        val stops = altitudeLegendStops()

        stops.map { it.first } shouldBe listOf(40_000, 30_000, 20_000, 10_000, 5_000, 0)
        stops.toSet() shouldBe ALTITUDE_COLORS.filter { it.first != GROUND_ALTITUDE }.toSet()
    }

    @Test
    fun `the ground swatch has the map's ground colour`() {
        altitudeLegendGroundColor() shouldBe altitudeColor(GROUND_ALTITUDE)
        altitudeLegendGroundColor() shouldBe ALTITUDE_COLORS.single { it.first == GROUND_ALTITUDE }.second
        altitudeLegendStops().map { it.second } shouldNotContain altitudeLegendGroundColor()
    }

    @Test
    fun `dashes scale with the line width`() {
        dashIntervalsDp(GAP_DASH, GAP_LINE_WIDTH) shouldBe listOf(6f, 4f)
        dashIntervalsDp(WATCH_ZONE_DASH, WATCH_ZONE_OUTLINE_WIDTH) shouldBe listOf(4.5f, 3f)
    }

    private fun setLegend(
        militaryHighlight: Boolean = true,
        watchHighlight: Boolean = true,
        units: AircraftUnits = AircraftUnits.AVIATION,
        wind: WindInfo? = null,
        predictedPath: Boolean = true,
        sigmets: SigmetInfo? = null,
        shapes: AircraftShapes? = null,
    ) = composeRule.setContent {
        PreviewWrapper {
            CompositionLocalProvider(
                LocalUnitFormatter provides UnitFormatter(units, DistanceUnit.KILOMETERS, Locale.ENGLISH),
            ) {
                MapLegendContent(
                    militaryHighlight = militaryHighlight,
                    watchHighlight = watchHighlight,
                    wind = wind,
                    predictedPath = predictedPath,
                    sigmets = sigmets,
                    shapes = shapes,
                )
            }
        }
    }

    private fun note(text: String, entryTag: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(entryTag)))

    @Test
    fun `with military highlighting off only the military entry says so`() {
        setLegend(militaryHighlight = false)

        note(MILITARY_OFF, MAP_LEGEND_MILITARY_TAG).assertExists()
        composeRule.onNodeWithText(WATCH_OFF).assertDoesNotExist()
    }

    @Test
    fun `with watch highlighting off both watched entries say so`() {
        setLegend(watchHighlight = false)

        note(WATCH_OFF, MAP_LEGEND_WATCHED_TAG).assertExists()
        note(WATCH_OFF, MAP_LEGEND_WATCHED_AREA_TAG).assertExists()
        composeRule.onNodeWithText(MILITARY_OFF).assertDoesNotExist()
    }

    @Test
    fun `the predicted path entry has its title`() {
        setLegend()

        composeRule.onNode(hasText("Predicted path") and hasAnyAncestor(hasTestTag(MAP_LEGEND_PREDICTED_PATH_TAG)))
            .assertExists()
    }

    @Test
    fun `with predicted paths off only the predicted path entry says so`() {
        setLegend(predictedPath = false)

        note(PREDICTED_PATH_OFF, MAP_LEGEND_PREDICTED_PATH_TAG).assertExists()
        composeRule.onNodeWithText(MILITARY_OFF).assertDoesNotExist()
        composeRule.onNodeWithText(WATCH_OFF).assertDoesNotExist()
    }

    @Test
    fun `with predicted paths on the predicted path entry has no note`() {
        setLegend(predictedPath = true)

        composeRule.onNodeWithText(PREDICTED_PATH_OFF).assertDoesNotExist()
        composeRule.onNode(hasText("is off", substring = true) and hasAnyAncestor(hasTestTag(MAP_LEGEND_PREDICTED_PATH_TAG)))
            .assertDoesNotExist()
    }

    @Test
    fun `with both on no entry is noted as off`() {
        setLegend()

        composeRule.onNodeWithText("is off", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the top of the scale is in the user's units`() {
        setLegend(units = AircraftUnits.METRIC)

        composeRule.onNodeWithText("12,190 m and above").assertExists()
    }

    @Test
    fun `the top of the scale in feet`() {
        setLegend(units = AircraftUnits.AVIATION)

        composeRule.onNodeWithText("40,000 ft and above").assertExists()
    }

    private fun shapesWith(vararg names: String) = AircraftShapes(
        shapes = names.associateWith {
            AircraftShapes.Shape(
                w = 12f,
                h = 20f,
                viewBox = listOf(0f, 0f, 12f, 20f),
                paths = listOf("M 6 1 L 11 13 L 6 19 L 1 13 Z"),
            )
        },
        designators = emptyMap(),
        descriptions = emptyMap(),
        categories = emptyMap(),
        types = emptyMap(),
    )

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `with the unknown kind shape the legend explains the unknown aircraft icon`() {
        setLegend(shapes = shapesWith(AircraftShapes.UNKNOWN_KIND.shape))

        composeRule.onNode(hasText("Unknown aircraft") and hasAnyAncestor(hasTestTag(MAP_LEGEND_UNKNOWN_AIRCRAFT_TAG)))
            .assertExists()
    }

    @Test
    fun `without shapes there is no unknown aircraft entry`() {
        setLegend(shapes = null)

        composeRule.onNodeWithTag(MAP_LEGEND_UNKNOWN_AIRCRAFT_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Unknown aircraft").assertDoesNotExist()
    }

    @Test
    fun `without the unknown kind shape there is no unknown aircraft entry`() {
        setLegend(shapes = shapesWith("helicopter"))

        composeRule.onNodeWithTag(MAP_LEGEND_UNKNOWN_AIRCRAFT_TAG).assertDoesNotExist()
    }

    private fun spec(id: String, drawing: OverlaySpec.Drawing) = OverlaySpec(
        id = id,
        tiles = "https://example.com/$id/{z}/{x}/{y}",
        minZoom = 0,
        maxZoom = 10,
        bounds = null,
        attribution = "",
        drawing = drawing,
    )

    private val windSpec = spec(
        "wind",
        OverlaySpec.Wind(
            sourceLayer = "wind",
            levels = listOf(OverlaySpec.Wind.Level("sfc", "sfc_dir", "sfc_kt")),
            defaultLevel = "sfc",
            jet = null,
        ),
    )
    private val radarSpec = spec("radar", OverlaySpec.Raster(tileSize = 256))

    private val windInfo = WindInfo(
        levels = listOf(WindLevelOption(id = "sfc", title = "Surface")),
        defaultLevel = "sfc",
        validTime = WIND_VALID_TIME,
        bands = listOf(
            WindBand(minKt = 70, color = "#90caf9", opacity = 0.35),
            WindBand(minKt = 100, color = "#ffb74d", opacity = 0.45),
            WindBand(minKt = 130, color = "#e57373", opacity = 0.5),
            WindBand(minKt = 160, color = "#ba68c8", opacity = 0.55),
        ),
    )

    @Test
    fun `a history replay has no wind legend`() {
        legendWind(windInfo, listOf(windSpec), inHistory = true) shouldBe null
    }

    @Test
    fun `without wind barbs drawn there is no wind legend`() {
        legendWind(windInfo, listOf(radarSpec), inHistory = false) shouldBe null
        legendWind(windInfo, emptyList(), inHistory = false) shouldBe null
        legendWind(null, listOf(windSpec), inHistory = false) shouldBe null
    }

    @Test
    fun `without a forecast time there is no wind legend`() {
        legendWind(windInfo.copy(validTime = null), listOf(windSpec), inHistory = false) shouldBe null
    }

    @Test
    fun `wind barbs drawn live with a forecast time get the wind legend`() {
        legendWind(windInfo, listOf(radarSpec, windSpec), inHistory = false) shouldBe windInfo
    }

    @Test
    fun `without wind info there is no wind entry`() {
        setLegend(wind = null)

        composeRule.onNodeWithTag(MAP_LEGEND_WIND_TAG).assertDoesNotExist()
    }

    private fun inWind(text: String) =
        composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(MAP_LEGEND_WIND_TAG)))

    @Test
    fun `the wind entry has the barb key, a label per jet band and the disclaimer`() {
        setLegend(wind = windInfo)

        listOf("Calm", "5 kt", "10 kt", "50 kt").forEach { inWind(it).assertExists() }
        listOf("70 to 100 kt", "100 to 130 kt", "130 to 160 kt", "160 kt and more").forEach {
            inWind(it).assertExists()
        }
        inWind("Forecast, not for navigation").assertExists()
    }

    @Test
    fun `the wind entry says the level follows the zoom`() {
        setLegend(wind = windInfo)

        inWind(
            "The level follows the zoom: FL340 zoomed out, FL180 and FL100 over a country or region, " +
                "Surface at city level."
        ).assertExists()
    }

    @Test
    fun `the jet band labels follow the catalog's bands`() {
        setLegend(
            wind = windInfo.copy(
                bands = listOf(
                    WindBand(minKt = 60, color = "#ffd54f", opacity = 0.35),
                    WindBand(minKt = 95, color = "#ff8f00", opacity = 0.45),
                    WindBand(minKt = 140, color = "#d84315", opacity = 0.55),
                ),
            ),
        )

        inWind("60 to 95 kt").assertExists()
        inWind("95 to 140 kt").assertExists()
        inWind("140 kt and more").assertExists()
        composeRule.onNodeWithText("160 kt and more").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `the forecast time is in the device's time zone`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        val locale = context.resources.configuration.locales[0]
        val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "EEEMMMdHm" else "EEEMMMdhm"
        val time = bestDateTimeFormatter(locale, skeleton)
            .format(Instant.ofEpochMilli(WIND_VALID_TIME).atZone(ZoneId.of("Asia/Tokyo")))
        time shouldContain "Dec 10"

        setLegend(wind = windInfo)

        inWind("Forecast for $time").assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `the forecast time follows the device's 24-hour clock`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        try {
            android.text.format.DateFormat.is24HourFormat(context) shouldBe true
            // 2026-12-10T14:00:00Z
            setLegend(wind = windInfo.copy(validTime = 1_796_911_200_000L))

            val shown = composeRule
                .onNode(hasText("Forecast for", substring = true) and hasAnyAncestor(hasTestTag(MAP_LEGEND_WIND_TAG)))
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString { it.text }
            shown shouldContain "14:00"
            shown shouldNotContain "PM"
        } finally {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
        }
    }

    private val sigmetsSpec = spec(
        OverlayDto.ID_SIGMETS,
        OverlaySpec.Vector(
            sourceLayer = "sigmets",
            lineColor = "#e53935",
            lineWidth = 1.5,
            fillColor = "#e53935",
            fillOpacity = 0.2,
            labelProperty = "label",
            colorProperty = "color",
        ),
    )

    // Titles that differ from the app's names, to tell which one is shown
    private val sigmetInfo = SigmetInfo(
        fillOpacity = 0.2,
        items = listOf(
            SigmetLegendItem(id = "ts", title = "Server TS", color = "#e53935"),
            SigmetLegendItem(id = "turb", title = "Server TURB", color = "#fb8c00"),
            SigmetLegendItem(id = "ice", title = "Server ICE", color = "#1e88e5"),
            SigmetLegendItem(id = "va", title = "Server VA", color = "#6d4c41"),
            SigmetLegendItem(id = "mtw", title = "Server MTW", color = "#8e24aa"),
            SigmetLegendItem(id = "tc", title = "Server TC", color = "#00897b"),
            SigmetLegendItem(id = "dust", title = "Server DUST", color = "#fdd835"),
        ),
    )

    private val hazardNames = listOf(
        R.string.map_legend_sigmets_hazard_ts,
        R.string.map_legend_sigmets_hazard_turb,
        R.string.map_legend_sigmets_hazard_ice,
        R.string.map_legend_sigmets_hazard_va,
        R.string.map_legend_sigmets_hazard_mtw,
        R.string.map_legend_sigmets_hazard_tc,
        R.string.map_legend_sigmets_hazard_dust,
    )

    @Test
    fun `a history replay has no SIGMETs legend`() {
        legendSigmets(sigmetInfo, listOf(sigmetsSpec), inHistory = true) shouldBe null
    }

    @Test
    fun `without the SIGMETs overlay drawn there is no SIGMETs legend`() {
        legendSigmets(sigmetInfo, listOf(radarSpec), inHistory = false) shouldBe null
        legendSigmets(sigmetInfo, emptyList(), inHistory = false) shouldBe null
    }

    @Test
    fun `without SIGMET info there is no SIGMETs legend`() {
        legendSigmets(null, listOf(sigmetsSpec), inHistory = false) shouldBe null
    }

    @Test
    fun `the SIGMETs overlay drawn live gets the SIGMETs legend`() {
        legendSigmets(sigmetInfo, listOf(radarSpec, sigmetsSpec), inHistory = false) shouldBe sigmetInfo
    }

    @Test
    fun `without SIGMET info there is no SIGMETs entry`() {
        setLegend(sigmets = null)

        composeRule.onNodeWithTag(MAP_LEGEND_SIGMETS_TAG).assertDoesNotExist()
    }

    /** Every text of the SIGMETs entry, in order. */
    private fun sigmetTexts(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(hasTestTag(MAP_LEGEND_SIGMETS_TAG)),
            useUnmergedTree = true,
        )
        .fetchSemanticsNodes()
        .map { node -> node.config[SemanticsProperties.Text].joinToString { it.text } }

    @Test
    fun `known hazards show the app's names in catalog order`() {
        setLegend(sigmets = sigmetInfo)

        sigmetTexts() shouldBe listOf(
            context.getString(R.string.map_legend_sigmets_title),
            context.getString(R.string.map_legend_sigmets_text),
        ) + hazardNames.map { context.getString(it) } + listOf(
            context.getString(R.string.map_legend_sigmets_validity),
            context.getString(R.string.map_legend_sigmets_disclaimer),
        )
        composeRule.onNodeWithText("Server", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a hazard the app doesn't know shows the catalog's title`() {
        setLegend(
            sigmets = sigmetInfo.copy(
                items = listOf(
                    SigmetLegendItem(id = "xx", title = "Other hazard", color = "#a1887f"),
                    SigmetLegendItem(id = "ts", title = "Server TS", color = "#e53935"),
                ),
            ),
        )

        sigmetTexts() shouldBe listOf(
            context.getString(R.string.map_legend_sigmets_title),
            context.getString(R.string.map_legend_sigmets_text),
            "Other hazard",
            context.getString(R.string.map_legend_sigmets_hazard_ts),
            context.getString(R.string.map_legend_sigmets_validity),
            context.getString(R.string.map_legend_sigmets_disclaimer),
        )
    }

    @Test
    fun `a hazard the app doesn't know without a title has no row`() {
        setLegend(
            sigmets = sigmetInfo.copy(
                items = listOf(
                    SigmetLegendItem(id = "xx", title = null, color = "#a1887f"),
                    SigmetLegendItem(id = "sq", title = " ", color = "#a1887f"),
                    SigmetLegendItem(id = "ice", title = null, color = "#1e88e5"),
                ),
            ),
        )

        sigmetTexts() shouldBe listOf(
            context.getString(R.string.map_legend_sigmets_title),
            context.getString(R.string.map_legend_sigmets_text),
            context.getString(R.string.map_legend_sigmets_hazard_ice),
            context.getString(R.string.map_legend_sigmets_validity),
            context.getString(R.string.map_legend_sigmets_disclaimer),
        )
    }

    @Test
    fun `the SIGMETs entry has the validity and the disclaimer`() {
        setLegend(sigmets = sigmetInfo.copy(items = emptyList()))

        listOf(R.string.map_legend_sigmets_validity, R.string.map_legend_sigmets_disclaimer).forEach {
            composeRule.onNode(
                hasText(context.getString(it)) and hasAnyAncestor(hasTestTag(MAP_LEGEND_SIGMETS_TAG)),
            ).assertExists()
        }
    }

    @Test
    fun `a SIGMET swatch is outlined in the full colour and filled at the fill opacity`() {
        sigmetSwatchColors("#e53935", fillOpacity = 0.25) shouldBe SigmetSwatchColors(
            outline = Color(0xFFE53935),
            fill = Color(0xFFE53935).copy(alpha = 0.25f),
        )
    }

    @Test
    fun `a SIGMET swatch without a fill opacity is only outlined`() {
        sigmetSwatchColors("#e53935", fillOpacity = null) shouldBe SigmetSwatchColors(
            outline = Color(0xFFE53935),
            fill = null,
        )
    }

    @Test
    fun `a malformed SIGMET colour leaves the swatch empty`() {
        sigmetSwatchColors("#12345", fillOpacity = 0.25) shouldBe null
        sigmetSwatchColors("not a colour", fillOpacity = 0.25) shouldBe null
        sigmetSwatchColors("", fillOpacity = 0.25) shouldBe null
    }

    // A title that differs from its id, as the catalog may send it
    private val labelWind = WindInfo(
        levels = listOf(
            WindLevelOption(id = "sfc", title = "SFC"),
            WindLevelOption(id = "fl100", title = "FL100 (700 hPa)"),
            WindLevelOption(id = "fl180", title = "FL180"),
            WindLevelOption(id = "fl340", title = "FL340"),
        ),
        defaultLevel = "fl340",
        validTime = null,
        bands = emptyList(),
    )

    /** As the map screen builds it. */
    private fun levelLabel(
        wind: WindInfo?,
        mapLibreZoom: Double,
        drawn: List<OverlaySpec> = listOf(windSpec),
        inHistory: Boolean = false,
    ): String? = windLevelName(
        wind = drawnWind(wind, drawn, inHistory),
        mapLibreZoom = mapLibreZoom,
        surfaceName = context.getString(R.string.map_overlay_wind_level_surface),
    )?.let { context.getString(R.string.map_wind_level_label_x, it) }

    @Test
    fun `the level label names the catalog's title of the zoom's level`() {
        levelLabel(labelWind, mapLibreZoom = 5.0) shouldBe "Wind FL340"
        levelLabel(labelWind, mapLibreZoom = 6.0) shouldBe "Wind FL180"
        levelLabel(labelWind, mapLibreZoom = 8.0) shouldBe "Wind FL100 (700 hPa)"
    }

    @Test
    fun `the level label names the surface level with the app's string`() {
        levelLabel(labelWind, mapLibreZoom = 10.0) shouldBe "Wind Surface"
    }

    @Test
    fun `the level label names the default level for a band the catalog doesn't list`() {
        val withoutSurface = labelWind.copy(levels = labelWind.levels.filter { it.id != "sfc" })

        levelLabel(withoutSurface, mapLibreZoom = 11.0) shouldBe "Wind FL340"
    }

    @Test
    fun `there is no level label unless wind barbs are drawn on the live map`() {
        levelLabel(labelWind, mapLibreZoom = 5.0, inHistory = true) shouldBe null
        levelLabel(labelWind, mapLibreZoom = 5.0, drawn = listOf(radarSpec)) shouldBe null
        levelLabel(labelWind, mapLibreZoom = 5.0, drawn = emptyList()) shouldBe null
        levelLabel(null, mapLibreZoom = 5.0) shouldBe null
    }

    companion object {
        // 2026-12-10T05:00:00Z, 14:00 in Tokyo
        private const val WIND_VALID_TIME = 1_796_878_800_000L
    }
}

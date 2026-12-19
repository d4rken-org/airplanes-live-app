package eu.darken.apl.map.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.map.core.AircraftKind
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.AircraftShapesRepo
import eu.darken.apl.map.core.MapLabelFields
import eu.darken.apl.map.core.MapLabelText
import eu.darken.apl.map.core.MapPlane
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.Feature
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which image and scale each aircraft feature carries, given the images the style has. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class TrafficIconFeaturesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val shapes: AircraftShapes = context.assets.open(AircraftShapesRepo.ASSET).use {
        Json { ignoreUnknownKeys = true }.decodeFromString(it.readBytes().decodeToString())
    }

    private val labels = MapLabelText(
        fields = MapLabelFields(),
        altitudeText = { "$it ft" },
        groundText = "GND",
        speedText = { "$it kt" },
    )

    private fun plane(
        type: String? = null,
        category: String? = null,
        kind: AircraftKind = AircraftKind.UNKNOWN,
    ) = MapPlane(
        hex = "3C6444",
        latitude = 50.0,
        longitude = 8.0,
        trackDegrees = 90f,
        altitudeFt = 3_000,
        groundSpeedKnots = 120,
        onGround = false,
        callsign = null,
        squawk = null,
        aircraftType = type,
        category = category,
        military = false,
        opacity = 1f,
        kind = kind,
        bearingDegrees = 90f,
    )

    private fun drawn(vararg shapeNames: String) = DrawnShapes(shapes, shapeNames.map { shapeImageName(it) }.toSet())

    private fun featureOf(plane: MapPlane, drawn: DrawnShapes?): Feature =
        trafficFeatures(listOf(plane), drawn, labels, flagPx = 20, flagImages = FlagImages(2.625f))
            .features.features()!!.single()

    private val Feature.icon: String get() = getStringProperty(PROP_ICON)
    private val Feature.iconScale: Float get() = getNumberProperty(PROP_ICON_SCALE).toFloat()

    @Test
    fun `an aircraft of unknown kind without a type gets the unknown icon, pointing its way`() {
        val feature = featureOf(plane(), drawn(UNKNOWN_KIND))

        feature.icon shouldBe shapeImageName(UNKNOWN_KIND)
        feature.iconScale shouldBe AircraftShapes.UNKNOWN_KIND.scale
        feature.getNumberProperty(PROP_TRACK).toFloat() shouldBe 90f
    }

    @Test
    fun `without the unknown icon's image it is the generic aircraft`() {
        val feature = featureOf(plane(), drawn("cessna"))

        feature.icon shouldBe GENERIC
        feature.iconScale shouldBe 1f
    }

    @Test
    fun `a known type without its image is the generic aircraft`() {
        featureOf(plane(type = "C172"), drawn(UNKNOWN_KIND)).icon shouldBe GENERIC
    }

    @Test
    fun `a known type with its image gets its silhouette`() {
        val ref = shapes.refFor("C172", null)!!

        val feature = featureOf(plane(type = "C172"), drawn(ref.shape, UNKNOWN_KIND))

        feature.icon shouldBe shapeImageName(ref.shape)
        feature.iconScale shouldBe ref.scale
    }

    @Test
    fun `without shape images every aircraft is the generic one`() {
        featureOf(plane(), drawn = null).icon shouldBe GENERIC
    }

    @Test
    fun `a known plane type without a silhouette stays the generic aircraft`() {
        featureOf(plane(type = "DC6"), drawn(UNKNOWN_KIND)).icon shouldBe GENERIC
    }

    @Test
    fun `the server's kind decides when the type does not`() {
        val feature = featureOf(plane(kind = AircraftKind.HELICOPTER), drawn("helicopter", UNKNOWN_KIND))

        feature.icon shouldBe shapeImageName("helicopter")
    }

    companion object {
        private val UNKNOWN_KIND = AircraftShapes.UNKNOWN_KIND.shape
        private const val GENERIC = "apl-aircraft"
    }
}

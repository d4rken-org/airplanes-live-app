package eu.darken.apl.map.core

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import java.io.File

class AircraftShapesTest : BaseTest() {

    // The bundled asset, so the tests also catch a regenerated table that lost an entry
    private val shapes: AircraftShapes = json.decodeFromString(File("src/main/assets/${AircraftShapesRepo.ASSET}").readText())

    private fun shapeOf(type: String?, category: String? = null) = shapes.refFor(type, category)?.shape

    @Test
    fun `an exact type has its own silhouette`() {
        shapeOf("H60") shouldBe "blackhawk"
        shapeOf("B738") shouldBe "b738"
        shapeOf("A21N") shouldBe "a321"
    }

    @Test
    fun `other types are drawn by their ICAO description`() {
        // L1P: landplane, one piston engine
        shapeOf("C172") shouldBe "cessna"
        // H2T: helicopter, two turbines, only the kind has an entry
        shapeOf("EC35") shouldBe "helicopter"
        // L2J with a light wake category
        shapeOf("C25M") shouldBe "jet_nonswept"
        shapeOf("A270") shouldBe "single_turbo"
    }

    @Test
    fun `the broadcast category decides when the type does not`() {
        shapeOf(null, "B1") shouldBe "glider"
        shapeOf(null, "A7") shouldBe "helicopter"
        shapeOf(null, "B2") shouldBe "balloon"
        shapeOf("ZZZZ", "B6") shouldBe "uav"
    }

    @Test
    fun `the category refines what the description says`() {
        shapes.refFor("C172", "B4") shouldBe AircraftShapes.Ref("cessna", 0.92f)
        shapeOf("A158", "A2") shouldBe "jet_swept"
        shapeOf("A158") shouldBe "airliner"
    }

    @Test
    fun `the type and category alone give no shape when neither is known`() {
        shapes.refFor(null, null).shouldBeNull()
        shapes.refFor("ZZZZ", "A9").shouldBeNull()
        shapes.refFor("DC6", null).shouldBeNull()
    }

    @Test
    fun `an aircraft of unknown kind without a known type or category gets the unknown icon`() {
        val unknown = AircraftShapes.UNKNOWN_KIND
        shapes.refOrUnknown(null, null, AircraftKind.UNKNOWN) shouldBe unknown
        shapes.refOrUnknown("", "", AircraftKind.UNKNOWN) shouldBe unknown
        shapes.refOrUnknown(null, "A0", AircraftKind.UNKNOWN) shouldBe unknown
        shapes.refOrUnknown(null, "Q9", AircraftKind.UNKNOWN) shouldBe unknown
        shapes.refOrUnknown("ZZZZ", "A9", AircraftKind.UNKNOWN) shouldBe unknown
    }

    @Test
    fun `a known type or category keeps its shape whatever the kind`() {
        shapes.refOrUnknown("ZZZZ", "B6", AircraftKind.UNKNOWN)?.shape shouldBe "uav"
        shapes.refOrUnknown("PARA", null, AircraftKind.UNKNOWN)?.shape shouldBe "para"
        shapes.refOrUnknown("C172", null, AircraftKind.HELICOPTER) shouldBe shapes.refFor("C172", null)
        shapes.refOrUnknown("C172", null, AircraftKind.HELICOPTER)?.shape shouldBe "cessna"
    }

    @Test
    fun `a known plane type without a silhouette stays the generic aircraft`() {
        shapes.refOrUnknown("DC6", null, AircraftKind.UNKNOWN).shouldBeNull()
    }

    @Test
    fun `without a type or category the server's kind decides`() {
        fun kindShape(kind: AircraftKind) = shapes.refOrUnknown(null, null, kind)

        kindShape(AircraftKind.HELICOPTER) shouldBe AircraftShapes.Ref("helicopter", 1f)
        kindShape(AircraftKind.BALLOON) shouldBe AircraftShapes.Ref("balloon", 1f)
        kindShape(AircraftKind.GLIDER) shouldBe AircraftShapes.Ref("glider", 1f)
        kindShape(AircraftKind.DRONE) shouldBe AircraftShapes.Ref("uav", 1f)
        kindShape(AircraftKind.GROUND) shouldBe AircraftShapes.Ref("ground_square", 1f)
        kindShape(AircraftKind.PLANE).shouldBeNull()
        kindShape(AircraftKind.UNKNOWN) shouldBe AircraftShapes.UNKNOWN_KIND
    }

    @Test
    fun `without the unknown shape an aircraft of unknown kind stays the generic aircraft`() {
        val withoutUnknown = shapes.copy(shapes = shapes.shapes - AircraftShapes.UNKNOWN_KIND.shape)

        withoutUnknown.refOrUnknown(null, null, AircraftKind.UNKNOWN).shouldBeNull()
        withoutUnknown.refOrUnknown(null, null, AircraftKind.HELICOPTER)?.shape shouldBe "helicopter"
    }

    @Test
    fun `every reference points to a drawable shape`() {
        val refs = shapes.designators.values + shapes.descriptions.values + shapes.categories.values
        refs.filter { it.shape !in shapes.shapes } shouldBe emptyList()
        shapes.shapes.filterValues { it.paths.isEmpty() || it.viewBox.size != 4 }.keys shouldBe emptySet()
    }

    @Test
    fun `the largest scale covers every reference`() {
        val refs = shapes.designators.values + shapes.descriptions.values + shapes.categories.values
        refs.filter { it.scale > shapes.maxScale() } shouldBe emptyList()
    }

    @Test
    fun `the largest scale comes from any table`() {
        fun tables(
            designators: Map<String, AircraftShapes.Ref> = emptyMap(),
            descriptions: Map<String, AircraftShapes.Ref> = emptyMap(),
            categories: Map<String, AircraftShapes.Ref> = emptyMap(),
        ) = AircraftShapes(emptyMap(), designators, descriptions, categories, emptyMap())

        tables(designators = mapOf("B748" to AircraftShapes.Ref("b748", 1.3f))).maxScale() shouldBe 1.3f
        tables(descriptions = mapOf("L4J" to AircraftShapes.Ref("heavy_4e", 1.12f))).maxScale() shouldBe 1.12f
        tables(categories = mapOf("A5" to AircraftShapes.Ref("heavy_2e", 1.05f))).maxScale() shouldBe 1.05f
    }

    @Test
    fun `the largest scale is never below the generic aircraft's`() {
        AircraftShapes(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap()).maxScale() shouldBe 1f
        AircraftShapes(
            shapes = emptyMap(),
            designators = mapOf("ULAC" to AircraftShapes.Ref("cessna", 0.68f)),
            descriptions = emptyMap(),
            categories = mapOf("B4" to AircraftShapes.Ref("cessna", 0.92f)),
            types = emptyMap(),
        ).maxScale() shouldBe 1f
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
    }
}

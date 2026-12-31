package eu.darken.apl.watch.core.filter

import io.kotest.assertions.withClue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.DynamicTest
import testhelper.json.readTestResource

/** The server's shared vectors, copied unchanged into `src/test/resources/watchfilter/`. */
object WatchFilterVectors {

    fun cases(file: String): List<JsonObject> =
        Json.parseToJsonElement(readTestResource("watchfilter/$file")).jsonArray.map { it.jsonObject }

    val JsonObject.name: String
        get() = getValue("name").jsonPrimitive.content

    fun JsonObject.expect(): JsonObject = getValue("expect").jsonObject

    /** `error=invalid_value/area.radiusKm`, `error=not_object/null`. */
    fun JsonObject.expectedError(): String? = this["error"]?.jsonObject?.let { error ->
        "error=${error.getValue("reason").jsonPrimitive.content}/${error["field"]?.jsonPrimitive?.content}"
    }

    fun WatchFilterError.summary(): String = "error=${reason.wire}/$field"

    fun dynamicCases(
        file: String,
        where: (JsonObject) -> Boolean = { true },
        block: (JsonObject) -> Unit,
    ): List<DynamicTest> = cases(file).filter(where).map { case ->
        DynamicTest.dynamicTest(case.name) { withClue(case.name) { block(case) } }
    }
}

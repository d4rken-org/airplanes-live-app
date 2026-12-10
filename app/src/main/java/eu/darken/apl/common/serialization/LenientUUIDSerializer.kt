package eu.darken.apl.common.serialization

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/**
 * For a UUID in a third-party answer where one broken entry must not fail the whole answer:
 * blank, unparseable or null reads as null. [UUIDSerializer] stays strict for everything else.
 */
@OptIn(ExperimentalSerializationApi::class)
object LenientUUIDSerializer : KSerializer<UUID?> {
    // Nullable because this serializer reads and writes JSON null itself
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("LenientUUID", PrimitiveKind.STRING).nullable

    override fun serialize(encoder: Encoder, value: UUID?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): UUID? {
        if (!decoder.decodeNotNullMark()) return decoder.decodeNull()
        val raw = decoder.decodeString().trim()
        if (raw.isEmpty()) return null
        return try {
            UUID.fromString(raw)
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

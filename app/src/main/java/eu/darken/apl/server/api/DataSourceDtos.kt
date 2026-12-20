package eu.darken.apl.server.api

import kotlinx.serialization.Serializable

/** [sources] is in the order the server wants them shown. */
@Serializable
data class DataSourcesResponse(
    val sources: List<DataSourceDto>,
)

@Serializable
data class DataSourceDto(
    val id: String,
    val name: String,
    val url: String,
    val licence: LicenceDto? = null,
    val notice: String? = null,
    val supplies: String,
)

@Serializable
data class LicenceDto(
    val name: String,
    val url: String? = null,
)

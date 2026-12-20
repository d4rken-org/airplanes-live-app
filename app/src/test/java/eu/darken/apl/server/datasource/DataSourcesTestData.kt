package eu.darken.apl.server.datasource

import eu.darken.apl.server.ServerModule
import eu.darken.apl.server.access.AccessState
import eu.darken.apl.server.api.AccessResponse
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.api.LicenceDto
import java.time.Instant

internal const val INSTALLATION_ID = "installation-a"

internal val A = DataSourceDto(
    id = "a",
    name = "A",
    url = "https://a.example",
    licence = LicenceDto(name = "CC BY 4.0", url = "https://l.example"),
    notice = "N",
    supplies = "S",
)
internal val B = DataSourceDto(id = "b", name = "B", url = "https://b.example", supplies = "T")
internal val C = DataSourceDto(id = "c", name = "C", url = "https://c.example", supplies = "U")

internal fun dataSourcesAccess(
    operations: List<String> = listOf("search", "map", AccessState.OPERATION_DATA_SOURCES),
    restricted: Boolean = false,
): AccessState = AccessState.from(
    response = ServerModule.serverJson().decodeFromString(AccessResponse.serializer(), ACCESS),
    installationId = INSTALLATION_ID,
    fetchedAt = Instant.ofEpochMilli(1_710_000_000_000L),
).copy(aircraftOperations = operations, restricted = restricted)

private val ACCESS = """
    {
      "tier": "free",
      "restricted": false,
      "allowanceScope": "installation",
      "limits": {
        "viewingIntervalSeconds": 2,
        "viewingBurst": 3,
        "viewingPerDay": 100000,
        "searchesPerDay": 1000,
        "watchesPerDay": 10000,
        "maxRadiusNm": 250,
        "watchTypes": ["hex", "callsign"]
      },
      "usage": {
        "resetsAt": 1710028800000,
        "viewing": {"limit": 100000, "used": 0, "reserved": 0, "remaining": 100000},
        "search": {"limit": 1000, "used": 0, "reserved": 0, "remaining": 1000},
        "watch": {"limit": 10000, "used": 0, "reserved": 0, "remaining": 10000}
      },
      "installationRequests": {
        "viewing": {"perSecond": 0.5, "burst": 3},
        "search": {"perSecond": 1.0, "burst": 3},
        "watch": {"perSecond": 1.0, "burst": 3},
        "concurrency": 3
      },
      "aircraftOperations": ["search", "map"]
    }
""".trimIndent()

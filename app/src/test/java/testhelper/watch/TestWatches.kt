package testhelper.watch

import eu.darken.apl.main.core.aircraft.Registration
import eu.darken.apl.watch.core.WatchId
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.makeWatchId
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import java.time.Instant

fun aircraftWatch(
    id: WatchId = makeWatchId(),
    hex: String,
    note: String = "",
    notificationEnabled: Boolean = false,
    createdAt: Instant = Instant.now(),
    lastRegistration: Registration? = null,
    definitionRevision: Long = 0,
    localGeneration: Long = 0,
): AircraftWatch = Watch.from(
    WatchEntity.legacy(
        LegacyWatchTypes.aircraft(hex),
        id = id,
        createdAt = createdAt,
        note = note,
        notificationEnabled = notificationEnabled,
        lastRegistration = lastRegistration,
        definitionRevision = definitionRevision,
        localGeneration = localGeneration,
    )
) as AircraftWatch

fun flightWatch(
    id: WatchId = makeWatchId(),
    callsign: String,
    note: String = "",
    notificationEnabled: Boolean = false,
    createdAt: Instant = Instant.now(),
    definitionRevision: Long = 0,
    localGeneration: Long = 0,
): FlightWatch = Watch.from(
    WatchEntity.legacy(
        LegacyWatchTypes.flight(callsign),
        id = id,
        createdAt = createdAt,
        note = note,
        notificationEnabled = notificationEnabled,
        definitionRevision = definitionRevision,
        localGeneration = localGeneration,
    )
) as FlightWatch

fun squawkWatch(
    id: WatchId = makeWatchId(),
    code: String,
    note: String = "",
    notificationEnabled: Boolean = false,
    createdAt: Instant = Instant.now(),
    definitionRevision: Long = 0,
    localGeneration: Long = 0,
): SquawkWatch = Watch.from(
    WatchEntity.legacy(
        LegacyWatchTypes.squawk(code),
        id = id,
        createdAt = createdAt,
        note = note,
        notificationEnabled = notificationEnabled,
        definitionRevision = definitionRevision,
        localGeneration = localGeneration,
    )
) as SquawkWatch

fun locationWatch(
    id: WatchId = makeWatchId(),
    latitude: Double,
    longitude: Double,
    radiusInMeters: Float,
    minAltitudeFt: Int? = null,
    maxAltitudeFt: Int? = null,
    label: String = "",
    note: String = "",
    notificationEnabled: Boolean = false,
    createdAt: Instant = Instant.now(),
    definitionRevision: Long = 0,
    localGeneration: Long = 0,
): LocationWatch = Watch.from(
    WatchEntity.legacy(
        LegacyWatchTypes.location(latitude, longitude, radiusInMeters, minAltitudeFt, maxAltitudeFt),
        id = id,
        createdAt = createdAt,
        name = label,
        note = note,
        notificationEnabled = notificationEnabled,
        definitionRevision = definitionRevision,
        localGeneration = localGeneration,
    )
) as LocationWatch

/** `{"squawk":["7700"],"military":true}` decodes but has no legacy definition. */
const val FILTER_WITHOUT_LEGACY = """{"squawk":["7700"],"military":true}"""

/** As the v12 migration keeps a location watch without a radius. */
const val OPAQUE_FILTER = """{"type":"location","latitude":50.0,"longitude":8.0,"radius":null}"""

fun filterWatchRow(
    id: WatchId = makeWatchId(),
    filter: String = FILTER_WITHOUT_LEGACY,
    filterFormat: Int = 1,
    note: String = "",
    notificationEnabled: Boolean = false,
    createdAt: Instant = Instant.now(),
    definitionRevision: Long = 0,
    localGeneration: Long = 0,
    name: String? = null,
) = WatchEntity(
    id = id,
    createdAt = createdAt,
    name = name,
    note = note,
    notificationEnabled = notificationEnabled,
    filter = filter,
    filterFormat = filterFormat,
    definitionRevision = definitionRevision,
    localGeneration = localGeneration,
)

fun filterWatch(
    id: WatchId = makeWatchId(),
    filter: String = FILTER_WITHOUT_LEGACY,
    filterFormat: Int = 1,
    note: String = "",
    name: String? = null,
    definitionRevision: Long = 0,
): FilterWatch = Watch.from(
    filterWatchRow(id, filter, filterFormat, note, name = name, definitionRevision = definitionRevision)
) as FilterWatch

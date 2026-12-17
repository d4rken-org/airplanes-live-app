package eu.darken.apl.legs.core

import eu.darken.apl.server.api.AirportSummaryDto
import eu.darken.apl.server.api.HistoryLegAirportDto
import eu.darken.apl.server.api.HistoryLegDto
import eu.darken.apl.server.api.HistoryLegEndDto

/**
 * One flight of an aircraft, times in server epoch ms. An [ongoing] leg has no [arrival]. A [provisional] leg can
 * still change with the next answer, and nothing identifies a leg across answers.
 */
data class FlightLeg(
    val firstAt: Long,
    val lastAt: Long,
    val pointCount: Int,
    val ongoing: Boolean,
    val departure: LegEnd,
    val arrival: LegEnd?,
    /** Earlier history of this flight is not kept, it may have started before [firstAt]. */
    val censoredStart: Boolean,
    val provisional: Boolean,
    val callsign: String?,
)

/** How sure the take-off or landing is comes from [evidence] alone; an [airport] can be set for any of them. */
data class LegEnd(
    val evidence: LegEvidence,
    val at: Long,
    val airport: LegAirport?,
)

enum class LegEvidence {
    /** Seen on the ground. */
    OBSERVED,

    /** Seen airborne at the end of the observed track. */
    INFERRED,
    UNOBSERVED,
}

/** A heliport is for display only: its [id] is no key for other airport lookups. */
data class LegAirport(
    val id: String,
    val name: String,
    val iata: String?,
    val icao: String?,
    val ident: String,
    val municipality: String?,
    val country: String?,
    val isHeliport: Boolean,
)

/** Ascending by [FlightLeg.firstAt]; a leg whose lifecycle can't be told is dropped. */
internal fun List<HistoryLegDto>.toFlightLegs(): List<FlightLeg> = mapNotNull { it.toFlightLeg() }.sortedBy { it.firstAt }

internal fun HistoryLegDto.toFlightLeg(): FlightLeg? {
    val arrivalEnd = arrival?.toLegEnd()
    val ongoing = when (lifecycle) {
        HistoryLegDto.LIFECYCLE_ONGOING -> true
        HistoryLegDto.LIFECYCLE_ENDED -> false
        // Only an arrival tells that an unknown lifecycle has ended
        else -> if (arrivalEnd != null) false else return null
    }
    return FlightLeg(
        firstAt = firstAt,
        lastAt = lastAt,
        pointCount = pointCount,
        ongoing = ongoing,
        departure = departure.toLegEnd(),
        arrival = if (ongoing) null else arrivalEnd,
        censoredStart = censoredStart,
        provisional = provisional,
        callsign = callsign?.trim()?.takeIf { it.isNotEmpty() },
    )
}

internal fun HistoryLegEndDto.toLegEnd() = LegEnd(
    evidence = when (evidence) {
        HistoryLegEndDto.EVIDENCE_GROUND_STOP -> LegEvidence.OBSERVED
        HistoryLegEndDto.EVIDENCE_AIRBORNE_END -> LegEvidence.INFERRED
        else -> LegEvidence.UNOBSERVED
    },
    at = at,
    airport = airport.toLegAirport(),
)

internal fun HistoryLegAirportDto.toLegAirport(): LegAirport? {
    if (match != HistoryLegAirportDto.MATCH_MATCHED) return null
    val dto = airport ?: return null
    return LegAirport(
        id = dto.id,
        name = dto.name,
        iata = dto.iata,
        icao = dto.icao,
        ident = dto.ident,
        municipality = dto.municipality,
        country = dto.country,
        isHeliport = dto.type == AirportSummaryDto.TYPE_HELIPORT || source == HistoryLegAirportDto.SOURCE_HELIPORT,
    )
}

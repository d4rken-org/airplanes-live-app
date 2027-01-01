package eu.darken.apl.watch.core.server

import java.time.Duration
import java.time.Instant

/**
 * Decides which new matches of one events poll run are alerted on their own and which only count
 * towards the run's summary, and likewise for aircraft events, see [classifyAircraft].
 *
 * Example with an expected gap of 85 min, polled at 12:00 after a last poll at 09:00, 4 of 5 individual
 * alerts already used by earlier pages of the run:
 * - observed 10:00: summary, older than 10:35
 * - observed 11:50: individual
 * - observed 11:55: summary, the run's budget is used up
 */
object WatchAlertCatchUp {

    /** The periodic worker's flex window. */
    val WORKER_FLEX: Duration = Duration.ofMinutes(10)
    val GRACE: Duration = Duration.ofMinutes(15)
    const val MAX_INDIVIDUAL_PER_RUN = 5

    fun expectedGap(interval: Duration): Duration = interval.plus(WORKER_FLEX).plus(GRACE)

    data class Candidate(val seq: Long, val observedAt: Instant)

    data class Classification(
        val individual: List<Candidate>,
        val summarized: List<Candidate>,
    )

    /**
     * [lastPollAt] is the last poll run that read up to the newest event, null when none did since the
     * list was read. [individualSoFar] counts the individual alerts earlier pages of this run produced.
     */
    fun classify(
        candidates: List<Candidate>,
        lastPollAt: Instant?,
        now: Instant,
        expectedGap: Duration,
        individualSoFar: Int,
    ): Classification {
        val isLate = lateness(lastPollAt, now, expectedGap)
        var budget = (MAX_INDIVIDUAL_PER_RUN - individualSoFar).coerceAtLeast(0)
        val individual = mutableListOf<Candidate>()
        val summarized = mutableListOf<Candidate>()
        candidates.sortedBy { it.seq }.forEach { candidate ->
            if (!isLate(candidate.observedAt) && budget > 0) {
                individual += candidate
                budget--
            } else {
                summarized += candidate
            }
        }
        return Classification(individual = individual, summarized = summarized)
    }

    const val MAX_AIRCRAFT_PER_RUN = 5
    const val MAX_AIRCRAFT_PER_WATCH_PER_RUN = 3

    /** One aircraft event of [watchId]; one with [capReached] only ever goes into its watch's summary. */
    data class AircraftCandidate(
        val seq: Long,
        val watchId: String,
        val observedAt: Instant,
        val capReached: Boolean = false,
    )

    /** [individualTotal] and [perWatch] are the run's counts including this classification. */
    data class AircraftClassification(
        val individual: List<AircraftCandidate>,
        val summarized: List<AircraftCandidate>,
        val individualTotal: Int,
        val perWatch: Map<String, Int>,
    )

    /**
     * Like [classify] for aircraft events, with a budget of their own so a busy watch's aircraft never take a
     * presence alert's slot. Each watch also gets at most [MAX_AIRCRAFT_PER_WATCH_PER_RUN] of the run's slots.
     *
     * Example, nothing used yet: w1 with seqs 1-4 and w2 with 5-7 give individual 1, 2, 3, 5, 6 and
     * summarized 4 (w1's limit) and 7 (the run's budget).
     */
    fun classifyAircraft(
        candidates: List<AircraftCandidate>,
        lastPollAt: Instant?,
        now: Instant,
        expectedGap: Duration,
        individualSoFar: Int,
        perWatchSoFar: Map<String, Int>,
    ): AircraftClassification {
        val isLate = lateness(lastPollAt, now, expectedGap)
        var total = individualSoFar
        val perWatch = perWatchSoFar.toMutableMap()
        val individual = mutableListOf<AircraftCandidate>()
        val summarized = mutableListOf<AircraftCandidate>()
        candidates.sortedBy { it.seq }.forEach { candidate ->
            val used = perWatch[candidate.watchId] ?: 0
            val fits = total < MAX_AIRCRAFT_PER_RUN && used < MAX_AIRCRAFT_PER_WATCH_PER_RUN
            if (!candidate.capReached && !isLate(candidate.observedAt) && fits) {
                individual += candidate
                total++
                perWatch[candidate.watchId] = used + 1
            } else {
                summarized += candidate
            }
        }
        return AircraftClassification(
            individual = individual,
            summarized = summarized,
            individualTotal = total,
            perWatch = perWatch,
        )
    }

    private fun lateness(lastPollAt: Instant?, now: Instant, expectedGap: Duration): (Instant) -> Boolean {
        val caughtUp = lastPollAt == null || !lastPollAt.plus(expectedGap).isBefore(now)
        val cutoff = now.minus(expectedGap)
        return { observedAt -> !caughtUp && observedAt.isBefore(cutoff) }
    }
}

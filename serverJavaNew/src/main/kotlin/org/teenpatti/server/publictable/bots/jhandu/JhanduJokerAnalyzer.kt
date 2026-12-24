package org.teenpatti.server.publictable.bots.jhandu

import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Card
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState

/**
 * Snapshot of legitimately revealed shared Joker information in Jhandu.
 * Strictly ignores any unrevealed cards in [RoundState.variantState.sharedJokerCards].
 */
internal data class JhanduJokerState(
    val revealedCount: Int,
    val totalSharedSlots: Int,
    val remainingHiddenCount: Int,
    val revealedCards: List<Card>,
    val revealedRanks: Set<String>,
    val matchedInOwnHand: Int,
    val revealStage: Double,
    val fieldInflation: Double,
    val uncertainty: Double,
)

/**
 * Analyzes revealed shared Jokers in Jhandu without peeking at unrevealed deck/joker cards.
 */
internal object JhanduJokerAnalyzer {
    private const val EXPECTED_SHARED_JOKERS = 3

    fun analyze(
        config: GameConfig,
        round: RoundState,
        seat: SeatState,
        visibleUnavailableIds: Collection<String> = emptyList(),
    ): JhanduJokerState {
        val variantState = round.variantState
        val totalSlots =
            maxOf(
                EXPECTED_SHARED_JOKERS,
                variantState?.sharedJokerCards?.size ?: EXPECTED_SHARED_JOKERS,
            )
        val rawRevealedCount = (variantState?.revealedSharedJokerCount ?: 0).coerceIn(0, totalSlots)
        val revealedCards = variantState?.sharedJokerCards?.take(rawRevealedCount) ?: emptyList()

        val revealedRanks = LinkedHashSet<String>()
        revealedRanks.addAll(config.variant.wildcardRanks)
        // Only pull ranks from legitimately revealed shared joker cards & already-published wildcardRanks.
        for (card in revealedCards) {
            val rank = card.rank
            if (!rank.isNullOrBlank()) {
                revealedRanks.add(rank)
            }
        }
        variantState?.wildcardRanks?.forEach { rank ->
            if (rank.isNotBlank()) {
                revealedRanks.add(rank)
            }
        }

        val effectiveCount = maxOf(rawRevealedCount, revealedRanks.size).coerceIn(0, totalSlots)
        val matchedInHand =
            if (seat.seen) {
                seat.cards.count { it.rank != null && revealedRanks.contains(it.rank) }
            } else {
                0
            }
        val revealStage = (effectiveCount.toDouble() / EXPECTED_SHARED_JOKERS.toDouble()).coerceIn(0.0, 1.0)
        // Each revealed shared joker inflates the expected strength of opponents' hands nonlinearly:
        // 0 jokers -> 0.00, 1 joker -> ~0.11, 2 jokers -> ~0.23, 3 jokers -> ~0.34.
        val fieldInflation =
            when (effectiveCount) {
                0 -> 0.0
                1 -> 0.11
                2 -> 0.23
                else -> 0.34
            }
        val uncertainty = (1.0 - revealStage).coerceIn(0.0, 1.0)

        return JhanduJokerState(
            revealedCount = effectiveCount,
            totalSharedSlots = totalSlots,
            remainingHiddenCount = (totalSlots - effectiveCount).coerceAtLeast(0),
            revealedCards = revealedCards,
            revealedRanks = revealedRanks,
            matchedInOwnHand = matchedInHand,
            revealStage = revealStage,
            fieldInflation = fieldInflation,
            uncertainty = uncertainty,
        )
    }

    fun buildSafeUnavailableIds(
        seat: SeatState,
        jokerState: JhanduJokerState,
        reportedUnavailable: Collection<String>,
    ): Set<String> {
        val ids = LinkedHashSet<String>()
        ids.addAll(reportedUnavailable)
        for (card in jokerState.revealedCards) {
            ids.add(card.id)
        }
        for (card in seat.publicCards) {
            ids.add(card.id)
        }
        if (seat.seen) {
            for (card in seat.cards) {
                ids.remove(card.id)
            }
        }
        return ids
    }
}

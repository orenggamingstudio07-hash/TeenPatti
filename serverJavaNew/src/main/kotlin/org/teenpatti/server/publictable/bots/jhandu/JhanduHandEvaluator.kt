package org.teenpatti.server.publictable.bots.jhandu

import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.bots.BotDecisionSupport
import kotlin.math.max
import kotlin.math.min

internal data class JhanduHandEvaluation(
    val evaluated: EvaluatedHand,
    val label: String,
    val category: Int,
    val rawStrength: Double,
    val naturalStrength: Double,
    val jokerUpgradeDelta: Double,
    val adjustedStrength: Double,
    val jokerState: JhanduJokerState,
)

internal data class JhanduGameState(
    val activePlayers: Int,
    val headsUp: Boolean,
    val potAmount: Int,
    val minCallAmount: Int,
    val raiseAmount: Int,
    val potRatio: Double,
    val stackPressure: Double,
    val potOddsCost: Double,
    val investedRatio: Double,
    val raiseCount: Int,
    val blindTurnsByBot: Int,
    val bettingStage: Double,
    val seenOpponentRatio: Double,
    val recentOpponentAction: String?,
    val lastSideShowOutcome: String?,
    val cycleNumber: Int,
    val showUnlocked: Boolean,
)

/**
 * Dynamic Jhandu hand evaluator that accounts for legitimately revealed shared Joker ranks
 * and the resulting field strength inflation when multiple jokers are revealed.
 */
internal object JhanduHandEvaluator {
    fun evaluate(
        config: GameConfig,
        round: RoundState,
        seat: SeatState,
        jokerState: JhanduJokerState,
        reportedUnavailable: Collection<String> = emptyList(),
    ): JhanduHandEvaluation {
        val unavailable = JhanduJokerAnalyzer.buildSafeUnavailableIds(seat, jokerState, reportedUnavailable)
        val evaluated = Engine.evaluateHand(seat.cards, config, unavailable, jokerState.revealedRanks)
        val natural =
            if (jokerState.revealedRanks.isNotEmpty()) {
                Engine.evaluateHand(seat.cards, config, unavailable, emptySet())
            } else {
                evaluated
            }
        val rawStrength = computeStandardStrength(evaluated)
        val naturalStrength = computeStandardStrength(natural)
        val delta = (rawStrength - naturalStrength).coerceAtLeast(0.0)

        // Adjust strength against wildcard inflation in Jhandu:
        // When 2-3 shared jokers are out, natural High Cards and weak Pairs lose relative equity
        // much more sharply than Trails / Pure Sequences.
        val vulnerability = (1.0 - rawStrength * 0.85).coerceIn(0.15, 1.0)
        val jokerMatchConfidence = (jokerState.matchedInOwnHand * 0.045).coerceAtMost(0.12)
        val adjusted =
            (rawStrength - (jokerState.fieldInflation * 0.58 * vulnerability) + jokerMatchConfidence)
                .coerceIn(0.0, 1.0)

        return JhanduHandEvaluation(
            evaluated = evaluated,
            label = evaluated.label.ifBlank { "category-${evaluated.category}" },
            category = evaluated.category,
            rawStrength = rawStrength,
            naturalStrength = naturalStrength,
            jokerUpgradeDelta = delta,
            adjustedStrength = adjusted,
            jokerState = jokerState,
        )
    }

    fun fromEvaluated(evaluated: EvaluatedHand, jokerState: JhanduJokerState? = null): JhanduHandEvaluation {
        val raw = computeStandardStrength(evaluated)
        val inflation = jokerState?.fieldInflation ?: 0.0
        val adjusted = (raw - inflation * 0.45 * (1.0 - raw * 0.85)).coerceIn(0.0, 1.0)
        return JhanduHandEvaluation(
            evaluated = evaluated,
            label = evaluated.label.ifBlank { "category-${evaluated.category}" },
            category = evaluated.category,
            rawStrength = raw,
            naturalStrength = raw,
            jokerUpgradeDelta = 0.0,
            adjustedStrength = adjusted,
            jokerState =
                jokerState
                    ?: JhanduJokerState(
                        revealedCount = 0,
                        totalSharedSlots = 3,
                        remainingHiddenCount = 3,
                        revealedCards = emptyList(),
                        revealedRanks = emptySet(),
                        matchedInOwnHand = 0,
                        revealStage = 0.0,
                        fieldInflation = 0.0,
                        uncertainty = 1.0,
                    ),
        )
    }

    fun computeStandardStrength(evaluation: EvaluatedHand): Double {
        val highRank = (evaluation.ranks.firstOrNull() ?: 8).coerceIn(2, 14)
        val secondRank = (evaluation.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val rankFrac = ((highRank - 2) / 12.0).coerceIn(0.0, 1.0)
        val kickerFrac = ((secondRank - 2) / 12.0).coerceIn(0.0, 1.0)
        return when (evaluation.category) {
            6 -> 0.89 + (rankFrac * 0.11) // Trail
            5 -> 0.78 + (rankFrac * 0.11) // Pure Sequence
            4 -> 0.65 + (rankFrac * 0.12) // Sequence
            3 -> 0.54 + (rankFrac * 0.10) + (kickerFrac * 0.02) // Color
            2 -> 0.35 + (rankFrac * 0.17) + (kickerFrac * 0.03) // Pair
            else -> {
                val base = 0.04 + (rankFrac * 0.19) + (kickerFrac * 0.06)
                if (highRank == 14) (base + 0.02 + (kickerFrac * 0.04)).coerceAtMost(0.35) else base
            }
        }.coerceIn(0.0, 1.0)
    }

    fun captureGameState(
        config: GameConfig,
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): JhanduGameState {
        val activeSeats = Engine.getActiveSeats(round)
        val opponents = activeSeats.filter { it.id != seat.id }
        val seenOpponents = opponents.count { it.seen }
        val seenOpponentRatio = if (opponents.isEmpty()) 0.0 else seenOpponents.toDouble() / opponents.size.toDouble()

        val maxPot = max(1, config.maxPotAmount)
        val potAmount = max(0, context.potAmount)
        val minCall = max(0, context.minCallAmount)
        val raiseAmt = max(minCall, context.raiseAmount)
        val potRatio = (potAmount.toDouble() / maxPot.toDouble()).coerceIn(0.0, 1.0)
        val balance = max(1, seat.balance)
        val stackPressure = (minCall.toDouble() / balance.toDouble()).coerceIn(0.0, 1.0)
        val potOddsCost = (minCall.toDouble() / max(1, potAmount + minCall).toDouble()).coerceIn(0.0, 1.0)
        val investedRatio = (seat.totalContributed.toDouble() / max(1, seat.totalContributed + seat.balance).toDouble()).coerceIn(0.0, 1.0)

        var raiseCount = 0
        var blindTurns = 0
        var actionTurns = 0
        var recentOpponentAction: String? = null
        for (entry in round.actionLog) {
            if (entry.playerId == "system") continue
            if (entry.actionType != "see" && entry.actionType != "boot" && entry.actionType != "dealer_tip") {
                actionTurns += 1
            }
            if (entry.playerId == seat.id) {
                if (entry.actionType == "blind") blindTurns += 1
                continue
            }
            if (entry.actionType == "raise") raiseCount += 1
            if (entry.actionType != "see") {
                recentOpponentAction = entry.actionType
            }
        }
        val activeCount = max(2, context.activePlayerCount)
        val bettingStage = (actionTurns.toDouble() / (activeCount * 3.0)).coerceIn(0.0, 1.0)

        return JhanduGameState(
            activePlayers = activeCount,
            headsUp = activeCount <= 2,
            potAmount = potAmount,
            minCallAmount = minCall,
            raiseAmount = raiseAmt,
            potRatio = potRatio,
            stackPressure = stackPressure,
            potOddsCost = potOddsCost,
            investedRatio = investedRatio,
            raiseCount = min(raiseCount, 6),
            blindTurnsByBot = blindTurns,
            bettingStage = bettingStage,
            seenOpponentRatio = seenOpponentRatio,
            recentOpponentAction = recentOpponentAction,
            lastSideShowOutcome = BotDecisionSupport.lastSideShowOutcome(round, seat.id),
            cycleNumber = round.variantState?.cycleNumber ?: 1,
            showUnlocked = round.variantState?.showUnlocked != false,
        )
    }

    fun estimatePairwiseWinProbability(ownAdjustedStrength: Double, opponent: JhanduOpponentProfile): Double {
        val oppExpected =
            (0.42 + (opponent.raiseRate * 0.25) - (opponent.bluffEstimate * 0.22) - (opponent.packRate * 0.06))
                .coerceIn(0.24, 0.72)
        val diff = ownAdjustedStrength - oppExpected
        return (0.5 + diff * 1.15).coerceIn(0.06, 0.94)
    }
}

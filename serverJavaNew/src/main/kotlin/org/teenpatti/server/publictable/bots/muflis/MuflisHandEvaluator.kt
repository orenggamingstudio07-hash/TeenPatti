package org.teenpatti.server.publictable.bots.muflis

import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.bots.BotDecisionSupport
import kotlin.math.max

/**
 * Muflis lowball hand evaluation & dynamic game-state snapshot.
 *
 * Delegates actual Teen Patti lowball ranking directly to [Engine] (single source of truth)
 * and maps it onto a continuous [0.0, 1.0] strength scale where:
 *   - High Card 5-3-2 is near 1.00 (strongest possible Muflis hand)
 *   - Trail A-A-A is near 0.01 (weakest possible Muflis hand)
 */
internal data class MuflisHandEvaluation(
    val evaluated: EvaluatedHand,
    val label: String,
    val category: Int,
    /** Continuous lowball strength in [0.0, 1.0], higher = stronger in Muflis. */
    val lowballStrength: Double,
    /** High-level band used purely for telemetry / analysis (never hardcoded actions). */
    val strengthBand: String,
)

internal data class MuflisGameState(
    val activePlayers: Int,
    val headsUp: Boolean,
    val seen: Boolean,
    val potAmount: Int,
    val maxPotAmount: Int,
    val potRatio: Double,
    val botInvested: Int,
    val investedRatio: Double,
    val minCallAmount: Int,
    val raiseAmount: Int,
    val balance: Int,
    val stackPressure: Double,
    val potOddsCost: Double,
    val roundActionCount: Int,
    val bettingStage: Double,
    val raiseCount: Int,
    val blindTurnsByBot: Int,
    val seenOpponentRatio: Double,
    val recentOpponentAction: String?,
    val recentOpponentId: String?,
    val lastSideShowOutcome: String?,
)

internal object MuflisHandEvaluator {
    fun evaluate(
        config: GameConfig,
        seat: SeatState,
        context: BotDecisionContext,
    ): MuflisHandEvaluation {
        val evaluated = BotDecisionSupport.evaluateOwnSeenHand(config, seat, context.visibleState)
        return fromEvaluated(evaluated)
    }

    fun fromEvaluated(evaluated: EvaluatedHand): MuflisHandEvaluation {
        val strength = computeLowballStrength(evaluated)
        val band =
            when {
                strength >= 0.72 -> "strong_low"
                strength >= 0.42 -> "mid_low"
                else -> "weak_made_or_high"
            }
        return MuflisHandEvaluation(
            evaluated = evaluated,
            label = evaluated.label.ifBlank { "category-${evaluated.category}" },
            category = evaluated.category,
            lowballStrength = strength,
            strengthBand = band,
        )
    }

    /**
     * Exact continuous strength score for Muflis lowball using all 3 card ranks when present.
     * In Muflis, Engine uses category 1 (High Card) > 2 (Pair) > 3 (Color) > 4 (Sequence) > 5 (Pure) > 6 (Trail),
     * and lower ranks beat higher ranks inside every category.
     */
    fun computeLowballStrength(evaluated: EvaluatedHand): Double {
        val r1 = (evaluated.ranks.getOrNull(0) ?: 10).coerceIn(2, 14)
        val r2 = (evaluated.ranks.getOrNull(1) ?: 8).coerceIn(2, 14)
        val r3 = (evaluated.ranks.getOrNull(2) ?: 5).coerceIn(2, 14)
        // Lower ranks produce higher closeness score (0.0 for A, 1.0 for 2).
        val low1 = ((14 - r1) / 12.0).coerceIn(0.0, 1.0)
        val low2 = ((14 - r2) / 12.0).coerceIn(0.0, 1.0)
        val low3 = ((14 - r3) / 12.0).coerceIn(0.0, 1.0)
        val compositeLow = (low1 * 0.68) + (low2 * 0.22) + (low3 * 0.10)

        return when (evaluated.category) {
            1 -> 0.42 + (compositeLow * 0.56) // High Card: 0.42 (A-K-J) .. 0.98 (5-3-2)
            2 -> 0.21 + (compositeLow * 0.19) // Pair: 0.21 (A-A-K) .. 0.40 (2-2-3)
            3 -> 0.13 + (compositeLow * 0.08) // Color: 0.13 .. 0.21
            4 -> 0.08 + (compositeLow * 0.05) // Sequence: 0.08 .. 0.13
            5 -> 0.04 + (compositeLow * 0.04) // Pure Sequence: 0.04 .. 0.08
            6 -> 0.01 + (compositeLow * 0.03) // Trail: 0.01 .. 0.04
            else -> 0.35
        }.coerceIn(0.0, 1.0)
    }

    /**
     * Estimates pairwise showdown win probability against a single opponent using only public
     * opponent aggression/style bias (never peeks at opponent cards!).
     */
    fun estimatePairwiseWinProbability(
        ownStrength: Double,
        opponentProfile: MuflisOpponentProfile,
    ): Double {
        // Opponent playing strongly aggressive / tight raises indicates slightly stronger expected hand range;
        // bluffing/loose passive opponents widen the range.
        val rangeShift =
            (opponentProfile.tightnessScore - 0.5) * 0.14 +
                (opponentProfile.aggressionScore - 0.5) * 0.08 -
                (opponentProfile.bluffEstimate * 0.18)
        val adjustedOwn = ownStrength - (rangeShift * opponentProfile.confidence)
        // Smooth calibration converting strength difference against an average Muflis seen hand (~0.52).
        val diff = adjustedOwn - 0.52
        val raw = 1.0 / (1.0 + kotlin.math.exp(-diff * 6.2))
        return raw.coerceIn(0.04, 0.96)
    }

    fun captureGameState(
        config: GameConfig,
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): MuflisGameState {
        val activeSeats = Engine.getActiveSeats(round)
        val opponents = activeSeats.filter { it.id != seat.id }
        val seenOpponents = opponents.count { it.seen }
        val seenRatio = if (opponents.isEmpty()) 0.0 else seenOpponents.toDouble() / opponents.size.toDouble()

        val maxPot = max(1, config.maxPotAmount)
        val potRatio = (context.potAmount.toDouble() / maxPot.toDouble()).coerceIn(0.0, 1.0)
        val balance = max(1, seat.balance)
        val stackPressure = (context.minCallAmount.toDouble() / balance.toDouble()).coerceIn(0.0, 1.0)
        val potOddsCost =
            (context.minCallAmount.toDouble() / max(1, context.potAmount + context.minCallAmount).toDouble()).coerceIn(0.0, 1.0)
        val invested = max(0, seat.totalContributed)
        val investedRatio = (invested.toDouble() / max(1, invested + balance).toDouble()).coerceIn(0.0, 1.0)

        var raiseCount = 0
        var blindTurns = 0
        var nonSystemActions = 0
        var lastOpponentAction: String? = null
        var lastOpponentId: String? = null
        for (entry in round.actionLog) {
            if (entry.playerId == "system") continue
            nonSystemActions += 1
            if (entry.playerId == seat.id) {
                if (entry.actionType == "blind") {
                    blindTurns += 1
                }
                continue
            }
            if (entry.actionType == "raise") {
                raiseCount += 1
            }
            lastOpponentAction = entry.actionType
            lastOpponentId = entry.playerId
        }
        val expectedRoundLen = max(4.0, activeSeats.size * 3.0)
        val bettingStage = (nonSystemActions / expectedRoundLen).coerceIn(0.0, 1.0)

        return MuflisGameState(
            activePlayers = max(2, context.activePlayerCount),
            headsUp = context.activePlayerCount <= 2,
            seen = seat.seen,
            potAmount = context.potAmount,
            maxPotAmount = maxPot,
            potRatio = potRatio,
            botInvested = invested,
            investedRatio = investedRatio,
            minCallAmount = context.minCallAmount,
            raiseAmount = context.raiseAmount,
            balance = balance,
            stackPressure = stackPressure,
            potOddsCost = potOddsCost,
            roundActionCount = nonSystemActions,
            bettingStage = bettingStage,
            raiseCount = raiseCount.coerceAtMost(8),
            blindTurnsByBot = blindTurns,
            seenOpponentRatio = seenRatio,
            recentOpponentAction = lastOpponentAction,
            recentOpponentId = lastOpponentId,
            lastSideShowOutcome = BotDecisionSupport.lastSideShowOutcome(round, seat.id),
        )
    }
}

package org.teenpatti.server.publictable.bots.flipper

import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import kotlin.math.exp
import kotlin.math.max

/**
 * Flipper hand evaluation snapshot using [Engine.evaluateFlipperHand] as the single source of truth.
 * Evaluates BOTH the 3 normal cards (before activation) and the combined 4-card result (after activation).
 */
internal data class FlipperHandEvaluation(
    val evaluated: EvaluatedHand,
    val baseEvaluated: EvaluatedHand,
    val label: String,
    val category: Int,
    val baseStrength: Double,
    val effectiveStrength: Double,
    val flipperActivated: Boolean,
    val upgradeDelta: Double,
    /** Band used solely for simulation telemetry (never hardcoded action lookup). */
    val strengthBand: String,
)

internal data class FlipperGameState(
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

internal object FlipperHandEvaluator {
    fun evaluate(
        config: GameConfig,
        seat: SeatState,
    ): FlipperHandEvaluation {
        val flipperCards = if (seat.reserveCards.isNotEmpty()) seat.reserveCards else seat.publicCards
        val baseEval = Engine.evaluateFlipperHand(seat.cards, emptyList(), config)
        val effectiveEval = Engine.evaluateFlipperHand(seat.cards, flipperCards, config)
        val flipperRank = flipperCards.firstOrNull()?.rank
        val activated = flipperRank != null && seat.cards.any { it.rank == flipperRank }
        val baseStrength = computeStandardStrength(baseEval)
        val effectiveStrength = computeStandardStrength(effectiveEval)
        val upgradeDelta = (effectiveStrength - baseStrength).coerceAtLeast(0.0)
        val band =
            when {
                effectiveEval.category >= 5 -> "monster_made"
                effectiveEval.category >= 3 -> "strong_made"
                effectiveEval.category == 2 -> "pair"
                else -> "high_card"
            }
        return FlipperHandEvaluation(
            evaluated = effectiveEval,
            baseEvaluated = baseEval,
            label = effectiveEval.label.ifBlank { "category-${effectiveEval.category}" },
            category = effectiveEval.category,
            baseStrength = baseStrength,
            effectiveStrength = effectiveStrength,
            flipperActivated = activated,
            upgradeDelta = upgradeDelta,
            strengthBand = band,
        )
    }

    fun fromEvaluated(evaluated: EvaluatedHand): FlipperHandEvaluation {
        val strength = computeStandardStrength(evaluated)
        val band =
            when {
                evaluated.category >= 5 -> "monster_made"
                evaluated.category >= 3 -> "strong_made"
                evaluated.category == 2 -> "pair"
                else -> "high_card"
            }
        return FlipperHandEvaluation(
            evaluated = evaluated,
            baseEvaluated = evaluated,
            label = evaluated.label.ifBlank { "category-${evaluated.category}" },
            category = evaluated.category,
            baseStrength = strength,
            effectiveStrength = strength,
            flipperActivated = false,
            upgradeDelta = 0.0,
            strengthBand = band,
        )
    }

    /**
     * Continuous Flipper hand strength in [0.0, 1.0].
     * Because Blue Flipper activation upgrades ~50–75% of hands, average winning hands sit slightly
     * above Classic while still keeping clear ordering: Trail > Pure > Sequence > Color > Pair > High Card.
     */
    fun computeStandardStrength(evaluated: EvaluatedHand): Double {
        val r1 = (evaluated.ranks.getOrNull(0) ?: 8).coerceIn(2, 14)
        val r2 = (evaluated.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val r3 = (evaluated.ranks.getOrNull(2) ?: 5).coerceIn(2, 14)
        val f1 = ((r1 - 2) / 12.0).coerceIn(0.0, 1.0)
        val f2 = ((r2 - 2) / 12.0).coerceIn(0.0, 1.0)
        val f3 = ((r3 - 2) / 12.0).coerceIn(0.0, 1.0)
        val composite = (f1 * 0.70) + (f2 * 0.22) + (f3 * 0.08)

        return when (evaluated.category) {
            6 -> 0.87 + (f1 * 0.12) // Trail
            5 -> 0.75 + (f1 * 0.12) // Pure Sequence
            4 -> 0.61 + (f1 * 0.13) // Sequence
            3 -> 0.48 + (composite * 0.12) // Color
            2 -> 0.30 + (composite * 0.17) // Pair
            1 -> 0.06 + (composite * 0.21) // High Card
            else -> 0.30
        }.coerceIn(0.0, 1.0)
    }

    /**
     * Pairwise win probability estimate using ONLY the bot's own Flipper strength and public opponent profile.
     * Never accesses opponent hidden cards or Blue Flipper card.
     */
    fun estimatePairwiseWinProbability(
        ownStrength: Double,
        opponentProfile: FlipperOpponentProfile,
    ): Double {
        val rangeShift =
            (opponentProfile.tightnessScore - 0.5) * 0.14 +
                (opponentProfile.aggressionScore - 0.5) * 0.09 -
                (opponentProfile.bluffEstimate * 0.18)
        val adjustedOwn = ownStrength - (rangeShift * opponentProfile.confidence)
        // Average active Flipper opponent sits slightly stronger than Classic (~0.48 vs ~0.35).
        val diff = adjustedOwn - 0.48
        val raw = 1.0 / (1.0 + exp(-diff * 5.8))
        return raw.coerceIn(0.04, 0.96)
    }

    fun captureGameState(
        config: GameConfig,
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): FlipperGameState {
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
        val recentSs = round.recentSideShowResult
        val ssOutcome =
            when {
                recentSs != null && recentSs.winnerId == seat.id -> "won"
                seat.lastAction?.type == "sideshow-denied" -> "denied"
                else -> null
            }

        return FlipperGameState(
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
            lastSideShowOutcome = ssOutcome,
        )
    }
}

package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamic, situation-aware Classic bot policy.
 *
 * Replaces fixed hand-category rules with continuous utility scoring over the live game
 * state (hand strength + kickers, pot size, call/chaal cost vs stack, active player count,
 * recent opponent actions, side-show history, and blind turns) combined with temperature-scaled
 * softmax sampling driven by the injected [RandomSource] (backed by SecureRandom in production).
 *
 * Guarantees:
 * - Only ever chooses from [BotDecisionContext.legalActions].
 * - Never peeks at opponents' hidden cards.
 * - Never uses fixed per-category probability tables; identical cards in different rounds
 *   and table situations produce varied, realistic decisions.
 */
internal class ClassicBotPolicy(
    private val config: GameConfig,
    private val randomSource: RandomSource,
) : BotVariantPolicy {
    override fun supports(variantId: String): Boolean = variantId.equals("classic", ignoreCase = true)

    override fun chooseUnseenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): Boolean {
        val legal = context.legalActions.toSet()
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Classic (dynamic): no legal action available."
            return true
        }

        val situation = extractSituation(round, seat, context)
        // Small per-turn mood jitter so bots don't feel robotic or mirror identical blind streaks.
        val mood = centeredNoise(0.35)
        val utilities = linkedMapOf<String, Double>()

        if (legal.contains("blind")) {
            val blindStay =
                1.35 -
                    (situation.blindTurns * 0.42) -
                    (situation.raiseCount * 0.35) -
                    (situation.stackPressure * 1.8) -
                    (if (situation.recentOpponentAction == "raise") 0.55 else 0.0) -
                    (if (situation.headsUp) 0.25 else 0.0) +
                    mood
            utilities["blind"] = blindStay
        }

        if (legal.contains("see")) {
            val seeDrive =
                0.75 +
                    (situation.blindTurns * 0.55) +
                    (situation.raiseCount * 0.48) +
                    (situation.potRatio * 0.65) +
                    (situation.seenOpponentRatio * 0.35) +
                    (if (situation.recentOpponentAction == "raise" || situation.recentOpponentAction == "sideshow-requested") 0.45 else 0.0) +
                    (if (situation.headsUp) 0.2 else 0.0) +
                    centeredNoise(0.3)
            utilities["see"] = seeDrive
        }

        if (legal.contains("raise")) {
            val blindRaiseDrive =
                -0.85 -
                    (situation.stackPressure * 2.2) -
                    (situation.potRatio * 0.5) -
                    (situation.raiseCount * 0.45) +
                    (if (situation.recentOpponentAction == "blind") 0.5 else 0.0) +
                    (if (situation.activePlayers >= 3) 0.15 else 0.0) +
                    centeredNoise(0.45)
            utilities["raise"] = blindRaiseDrive
        }

        if (legal.contains("pack")) {
            val blindPackDrive =
                -2.6 +
                    (situation.stackPressure * 3.8) +
                    (situation.raiseCount * 0.55) +
                    (situation.potOddsCost * 1.4) +
                    centeredNoise(0.25)
            utilities["pack"] = blindPackDrive
        }

        val temperature = (0.72 + randomSource.nextDouble() * 0.35).coerceIn(0.65, 1.15)
        val picked = sampleSoftmax(utilities, temperature)
        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Classic (dynamic blind): chose '$picked' (blindTurns=${situation.blindTurns}, raises=${situation.raiseCount}, pot=${round.potAmount}, call=${context.minCallAmount})."
        recordScores(context, utilities, temperature)
        return true
    }

    override fun chooseSeenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        actorIndex: Int,
    ): Boolean {
        val legal = context.legalActions.toSet()
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Classic (dynamic): no legal action available."
            return true
        }

        val evaluation = BotDecisionSupport.evaluateOwnSeenHand(config, seat, context.visibleState)
        val baseStrength = computeHandStrength(evaluation)
        val situation = extractSituation(round, seat, context)

        // Perceived danger reflects opponent aggression, table size, and steepness of the call.
        val opponentDanger =
            (
                (situation.raiseCount * 0.22) +
                    (if (situation.recentOpponentAction == "raise") 0.18 else 0.0) +
                    (if (situation.recentOpponentAction == "sideshow-requested") 0.08 else 0.0) +
                    (situation.potOddsCost * 0.28) +
                    (situation.stackPressure * 0.32) +
                    ((situation.activePlayers - 2).coerceAtLeast(0) * 0.06)
            ).coerceIn(0.0, 1.0)

        val confidenceBonus =
            when (situation.sideShowOutcome) {
                "won" -> 0.12
                "denied" -> -0.05
                else -> 0.0
            }
        val blindOpponentBonus = if (situation.seenOpponentRatio < 0.5) 0.08 else 0.0
        val effectiveStrength = (baseStrength + confidenceBonus + blindOpponentBonus - (opponentDanger * 0.38) + centeredNoise(0.08)).coerceIn(0.0, 1.0)

        context.winProbability = effectiveStrength
        val utilities = linkedMapOf<String, Double>()

        val highRank = (evaluation.ranks.firstOrNull() ?: 8).coerceIn(2, 14)
        val secondRank = (evaluation.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val kickerFrac = ((secondRank - 2) / 12.0).coerceIn(0.0, 1.0)
        // Real Teen Patti players strongly respect Ace-high hands (especially A-Q/A-K) and avoid
        // trivially tossing them on calm or single-raise pots, while still folding under heavy pressure.
        val aceHighHold =
            if (evaluation.category == 1 && highRank == 14) {
                (0.45 + kickerFrac * 0.55) * (1.0 - opponentDanger * 0.65)
            } else {
                0.0
            }

        if (legal.contains("pack")) {
            val packUtility =
                1.45 -
                    (effectiveStrength * 4.2) +
                    (opponentDanger * 1.45) +
                    (situation.stackPressure * 1.2) -
                    (situation.potRatio * 0.55) -
                    aceHighHold +
                    (if (situation.headsUp) -0.35 else 0.15) +
                    centeredNoise(0.32)
            utilities["pack"] = packUtility
        }

        if (legal.contains("chaal")) {
            // Strong hands sometimes slow-play (trap) via chaal; marginal hands float based on pot odds.
            val sweetSpot = 1.0 - kotlin.math.abs(effectiveStrength - 0.58)
            val chaalUtility =
                1.05 +
                    (sweetSpot * 0.95) +
                    (situation.potRatio * 0.35) +
                    (if (situation.recentOpponentAction == "raise" && baseStrength >= 0.68) 0.45 else 0.0) -
                    (situation.stackPressure * 0.75) +
                    centeredNoise(0.35)
            utilities["chaal"] = chaalUtility
        }

        if (legal.contains("raise")) {
            // Value-raise stronger hands, mix in occasional bluffs on calm/blind/small tables.
            val calmBluffWindow =
                if (baseStrength < 0.42 && situation.raiseCount == 0 && situation.stackPressure < 0.25) 0.55 else 0.0
            val raiseUtility =
                -0.65 +
                    (effectiveStrength * 2.85) +
                    calmBluffWindow -
                    (situation.stackPressure * 1.65) -
                    (situation.potOddsCost * 0.6) -
                    (situation.raiseCount * 0.28) +
                    (if (situation.recentOpponentAction == "blind") 0.35 else 0.0) +
                    (if (situation.headsUp) 0.2 else 0.0) +
                    centeredNoise(0.45)
            utilities["raise"] = raiseUtility
        }

        if (legal.contains("sideshow")) {
            // Sideshow is attractive with medium hands or when probing an aggressive seen opponent.
            val mediumFit = 1.0 - kotlin.math.abs(baseStrength - 0.45) * 1.6
            val sideShowUtility =
                0.1 +
                    (mediumFit * 1.35) +
                    (situation.potRatio * 0.5) +
                    (if (situation.recentOpponentAction == "raise") 0.3 else 0.0) +
                    (if (situation.sideShowOutcome == "won") 0.35 else 0.0) +
                    (if (situation.sideShowOutcome == "denied") -0.65 else 0.0) -
                    (if (baseStrength >= 0.85) 0.9 else 0.0) +
                    centeredNoise(0.4)
            utilities["sideshow"] = sideShowUtility
        }

        if (legal.contains("show")) {
            // Heads-up showdown becomes increasingly attractive as pot grows, stake rises, or hand is contested.
            val showUtility =
                0.35 +
                    (situation.potRatio * 1.25) +
                    (situation.stackPressure * 0.95) +
                    (if (situation.raiseCount > 0) 0.35 else 0.0) +
                    (if (baseStrength in 0.2..0.72) 0.55 else -0.1) +
                    centeredNoise(0.42)
            utilities["show"] = showUtility
        }

        // Dynamic temperature keeps decisions varied and less predictable while respecting strong/weak context.
        val clarity = kotlin.math.abs(effectiveStrength - 0.5) * 2.0
        val temperature = (0.95 - (clarity * 0.22) + (randomSource.nextDouble() * 0.35)).coerceIn(0.62, 1.3)
        val picked = sampleSoftmax(utilities, temperature)
        context.chosenAction = picked
        context.rationale =
            "Classic (dynamic seen): ${evaluation.label.ifBlank { "hand" }} (strength=${"%.2f".format(baseStrength)}, danger=${"%.2f".format(opponentDanger)}, active=${situation.activePlayers}, pot=${round.potAmount}, call=${context.minCallAmount}, raises=${situation.raiseCount}) -> '$picked'."
        recordScores(context, utilities, temperature)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        val strength = computeHandStrength(evaluation)
        val acceptBias = (strength - 0.36) * 4.5 + centeredNoise(0.4)
        val acceptProb = 1.0 / (1.0 + exp(-acceptBias))
        return if (randomSource.nextDouble() < acceptProb) "sideshow_accept" else "sideshow_deny"
    }

    /**
     * Continuous hand strength in [0.0, 1.0] combining Teen Patti category and normalized rank/kicker values.
     */
    private fun computeHandStrength(evaluation: EvaluatedHand): Double {
        val highRank = (evaluation.ranks.firstOrNull() ?: 8).coerceIn(2, 14)
        val secondRank = (evaluation.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val rankFrac = ((highRank - 2) / 12.0).coerceIn(0.0, 1.0)
        val kickerFrac = ((secondRank - 2) / 12.0).coerceIn(0.0, 1.0)
        return when (evaluation.category) {
            6 -> 0.90 + (rankFrac * 0.10) // Trail
            5 -> 0.80 + (rankFrac * 0.10) // Pure Sequence
            4 -> 0.68 + (rankFrac * 0.11) // Sequence
            3 -> 0.58 + (rankFrac * 0.09) + (kickerFrac * 0.02) // Color
            2 -> 0.38 + (rankFrac * 0.17) + (kickerFrac * 0.03) // Pair
            else -> {
                val base = 0.05 + (rankFrac * 0.20) + (kickerFrac * 0.06)
                if (highRank == 14) {
                    (base + 0.02 + (kickerFrac * 0.04)).coerceAtMost(0.36)
                } else {
                    base
                }
            } // High Card
        }.coerceIn(0.0, 1.0)
    }

    private fun extractSituation(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): TableSituation {
        val activeSeats = Engine.getActiveSeats(round)
        val opponents = activeSeats.filter { it.id != seat.id }
        val seenOpponents = opponents.count { it.seen }
        val seenOpponentRatio = if (opponents.isEmpty()) 0.0 else seenOpponents.toDouble() / opponents.size.toDouble()

        val maxPot = max(1, config.maxPotAmount)
        val potRatio = (context.potAmount.toDouble() / maxPot.toDouble()).coerceIn(0.0, 1.0)
        val balance = max(1, seat.balance)
        val stackPressure = (context.minCallAmount.toDouble() / balance.toDouble()).coerceIn(0.0, 1.0)
        val potOddsCost =
            (context.minCallAmount.toDouble() / max(1, context.potAmount + context.minCallAmount).toDouble()).coerceIn(0.0, 1.0)

        var raiseCount = 0
        var blindTurns = 0
        var recentOpponentAction: String? = null
        for (entry in round.actionLog) {
            if (entry.playerId == seat.id) {
                if (entry.actionType == "blind") {
                    blindTurns += 1
                }
                continue
            }
            if (entry.playerId == "system") {
                continue
            }
            if (entry.actionType == "raise") {
                raiseCount += 1
            }
            recentOpponentAction = entry.actionType
        }

        return TableSituation(
            activePlayers = max(2, context.activePlayerCount),
            headsUp = context.activePlayerCount <= 2,
            potRatio = potRatio,
            stackPressure = stackPressure,
            potOddsCost = potOddsCost,
            raiseCount = min(raiseCount, 6),
            blindTurns = blindTurns,
            recentOpponentAction = recentOpponentAction,
            seenOpponentRatio = seenOpponentRatio,
            sideShowOutcome = BotDecisionSupport.lastSideShowOutcome(round, seat.id),
        )
    }

    private fun sampleSoftmax(utilities: Map<String, Double>, temperature: Double): String {
        val weights = computeSoftmaxWeights(utilities, temperature)
        val roll = randomSource.nextDouble()
        var cumulative = 0.0
        var lastAction = utilities.keys.first()
        for ((action, weight) in weights) {
            lastAction = action
            cumulative += weight
            if (roll <= cumulative) {
                return action
            }
        }
        return lastAction
    }

    private fun computeSoftmaxWeights(utilities: Map<String, Double>, temperature: Double): Map<String, Double> {
        val safeTemp = max(0.05, temperature)
        val maxUtility = utilities.values.maxOrNull() ?: 0.0
        val expValues = linkedMapOf<String, Double>()
        var sum = 0.0
        for ((action, utility) in utilities) {
            val v = exp(((utility - maxUtility) / safeTemp).coerceIn(-20.0, 20.0))
            expValues[action] = v
            sum += v
        }
        val normalized = linkedMapOf<String, Double>()
        val safeSum = if (sum > 0.0) sum else utilities.size.toDouble()
        for ((action, v) in expValues) {
            normalized[action] = v / safeSum
        }
        return normalized
    }

    private fun recordScores(
        context: BotDecisionContext,
        utilities: Map<String, Double>,
        temperature: Double,
    ) {
        val weights = computeSoftmaxWeights(utilities, temperature)
        for ((action, utility) in utilities) {
            val prob = weights[action] ?: 0.0
            BotDecisionSupport.addScore(
                context,
                action,
                utility,
                0.0,
                prob,
                "Dynamic weight ${"%.1f".format(prob * 100.0)}% (T=${"%.2f".format(temperature)}).",
            )
        }
    }

    /** Approximate zero-mean noise using Box-Muller transform from [randomSource]. */
    private fun centeredNoise(scale: Double): Double {
        val u1 = randomSource.nextDouble().coerceIn(1e-6, 1.0 - 1e-6)
        val u2 = randomSource.nextDouble()
        val gaussian = kotlin.math.sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2.0 * Math.PI * u2)
        return (gaussian.coerceIn(-2.5, 2.5)) * scale
    }

    private data class TableSituation(
        val activePlayers: Int,
        val headsUp: Boolean,
        val potRatio: Double,
        val stackPressure: Double,
        val potOddsCost: Double,
        val raiseCount: Int,
        val blindTurns: Int,
        val recentOpponentAction: String?,
        val seenOpponentRatio: Double,
        val sideShowOutcome: String?,
    )
}

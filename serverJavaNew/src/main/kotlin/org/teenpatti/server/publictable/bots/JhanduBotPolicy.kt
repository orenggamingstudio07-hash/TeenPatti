package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Jhandu anti-predictable dynamic bot policy — same architecture as Classic & AK47:
 * - Continuous, overlapping hand strength evaluated with legitimately revealed shared Jokers only
 * - Smooth blind-to-see probability influenced by revealed shared Joker count (no fixed 3-joker gate)
 * - Live table situation shifts (pot ratio, call cost vs stack, active players, raises, blind turns)
 * - Bluff raises in calm spots & slow-play traps on strong hands facing raises
 * - Anti-repetition damping (`-0.22` when repeating `lastOwnAction`)
 * - Box-Muller Gaussian noise + temperature-scaled softmax sampling backed by [RandomSource]
 *
 * Guarantees:
 * - Only selects from [BotDecisionContext.legalActions] (never `chaal`/`raise` when unseen).
 * - Never peeks at unrevealed shared Joker cards or opponents' hidden cards.
 * - Preserves Jhandu shared Joker reveal rules, auto-accepted sideshows, and global heads-up rule.
 */
internal class JhanduBotPolicy(
    private val config: GameConfig,
    private val randomSource: RandomSource,
) : BotVariantPolicy {
    override fun supports(variantId: String): Boolean = variantId.equals("jhandu", ignoreCase = true)

    override fun chooseUnseenTurn(round: RoundState, seat: SeatState, context: BotDecisionContext): Boolean {
        val legal = context.legalActions.filter { it != "chaal" && it != "raise" }.toSet()
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Jhandu (dynamic): no legal action available."
            return true
        }

        val revealedJokers = (round.variantState?.revealedSharedJokerCount ?: 0).coerceIn(0, 3)
        val jokerStage = revealedJokers / 3.0
        val situation = extractSituation(round, seat, context)
        val utilities = linkedMapOf<String, Double>()

        if (legal.contains("see")) {
            utilities["see"] =
                0.70 +
                    (jokerStage * 0.75) +
                    (situation.blindTurns * 0.42) +
                    (situation.raiseCount * 0.45) +
                    (situation.potRatio * 0.50) +
                    (situation.seenOpponentRatio * 0.28) +
                    (if (situation.recentOpponentAction == "raise" || situation.recentOpponentAction == "sideshow-requested") 0.38 else 0.0) +
                    centeredNoise(0.42)
        }
        if (legal.contains("blind")) {
            utilities["blind"] =
                1.25 -
                    (jokerStage * 0.65) -
                    (situation.blindTurns * 0.40) -
                    (situation.raiseCount * 0.35) -
                    (situation.stackPressure * 1.85) -
                    (if (situation.recentOpponentAction == "raise") 0.48 else 0.0) +
                    centeredNoise(0.42)
        }
        if (legal.contains("pack")) {
            utilities["pack"] =
                -2.45 +
                    (situation.stackPressure * 3.50) +
                    (situation.raiseCount * 0.55) +
                    (situation.potOddsCost * 1.30) +
                    centeredNoise(0.28)
        }

        val temperature = (0.80 + randomSource.nextDouble() * 0.42).coerceIn(0.72, 1.32)
        val picked = sampleSoftmax(utilities, temperature)
        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Jhandu (dynamic blind): '$picked' (jokers=$revealedJokers/3, blindTurns=${situation.blindTurns}, raises=${situation.raiseCount}, pot=${round.potAmount}, call=${context.minCallAmount})."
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
            context.rationale = "Jhandu (dynamic): no legal action available."
            return true
        }

        val evaluation = BotDecisionSupport.evaluateOwnSeenHand(config, seat, context.visibleState)
        val revealedJokers = (round.variantState?.revealedSharedJokerCount ?: 0).coerceIn(0, 3)
        val wildcardRanks = context.visibleState.wildcardRanks.map { it.uppercase() }.toSet()
        val jokerCountInHand = seat.cards.count { it.rank != null && wildcardRanks.contains(it.rank!!.uppercase()) }
        val baseStrength = computeJhanduHandStrength(evaluation, jokerCountInHand, revealedJokers)
        val situation = extractSituation(round, seat, context)

        val opponentDanger =
            (
                (situation.raiseCount * 0.22) +
                    (if (situation.recentOpponentAction == "raise") 0.18 else 0.0) +
                    (if (situation.recentOpponentAction == "sideshow-requested") 0.10 else 0.0) +
                    (situation.potOddsCost * 0.26) +
                    (situation.stackPressure * 0.34) +
                    ((situation.activePlayers - 2).coerceAtLeast(0) * 0.08)
            ).coerceIn(0.0, 1.0)

        val confidenceAdjust =
            when (situation.sideShowOutcome) {
                "won" -> 0.10
                "denied" -> -0.05
                else -> 0.0
            } + (if (situation.seenOpponentRatio < 0.5) 0.07 else 0.0)

        val effectiveStrength =
            (baseStrength + confidenceAdjust - (opponentDanger * 0.36) + centeredNoise(0.11)).coerceIn(0.0, 1.0)

        fun repeatPenalty(action: String): Double =
            if (situation.lastOwnAction == action) -0.22 else 0.0

        context.winProbability = effectiveStrength
        val utilities = linkedMapOf<String, Double>()

        val jokerHold =
            if (jokerCountInHand > 0) {
                (0.40 + (jokerCountInHand.coerceIn(1, 3) * 0.25)) * (1.0 - opponentDanger * 0.65)
            } else {
                0.0
            }

        if (legal.contains("pack")) {
            utilities["pack"] =
                1.45 -
                    (effectiveStrength * 4.2) +
                    (opponentDanger * 1.45) +
                    (situation.stackPressure * 1.2) -
                    (situation.potRatio * 0.55) -
                    jokerHold +
                    (if (situation.headsUp) -0.35 else 0.15) +
                    repeatPenalty("pack") +
                    centeredNoise(0.32)
        }

        if (legal.contains("chaal")) {
            val mediumFit = 1.0 - abs(effectiveStrength - 0.55)
            utilities["chaal"] =
                0.95 +
                    (mediumFit * 0.85) +
                    (situation.potRatio * 0.35) +
                    (if (situation.recentOpponentAction == "raise" && baseStrength >= 0.65) 0.35 else 0.0) -
                    (situation.stackPressure * 0.70) +
                    repeatPenalty("chaal") +
                    centeredNoise(0.48)
        }

        if (legal.contains("raise")) {
            val calmBluffBonus =
                if (baseStrength < 0.45 && situation.raiseCount == 0 && situation.stackPressure < 0.28) 0.65 else 0.0
            utilities["raise"] =
                -0.45 +
                    (effectiveStrength * 2.55) +
                    calmBluffBonus -
                    (situation.stackPressure * 1.55) -
                    (situation.potOddsCost * 0.55) -
                    (situation.raiseCount * 0.25) +
                    (if (situation.recentOpponentAction == "blind") 0.38 else 0.0) +
                    (if (situation.headsUp) 0.22 else 0.0) +
                    repeatPenalty("raise") +
                    centeredNoise(0.55)
        }

        if (legal.contains("sideshow")) {
            val probeFit = 1.0 - abs(baseStrength - 0.52) * 1.35
            utilities["sideshow"] =
                0.15 +
                    (probeFit * 1.15) +
                    (situation.potRatio * 0.52) +
                    (if (situation.recentOpponentAction == "raise") 0.28 else 0.0) +
                    (if (situation.sideShowOutcome == "won") 0.30 else 0.0) +
                    (if (situation.sideShowOutcome == "denied") -0.55 else 0.0) +
                    repeatPenalty("sideshow") +
                    centeredNoise(0.50)
        }

        if (legal.contains("show")) {
            utilities["show"] =
                0.40 +
                    (situation.potRatio * 1.25) +
                    (situation.stackPressure * 0.90) +
                    (if (situation.raiseCount > 0) 0.30 else 0.0) +
                    centeredNoise(0.45)
        }

        val clarity = abs(effectiveStrength - 0.5) * 2.0
        val temperature = (1.12 - (clarity * 0.22) + (randomSource.nextDouble() * 0.42)).coerceIn(0.85, 1.48)
        val picked = sampleSoftmax(utilities, temperature)
        context.chosenAction = picked
        context.rationale =
            "Jhandu (dynamic seen): ${evaluation.label.ifBlank { "hand" }} (jokers=$revealedJokers/3, held=$jokerCountInHand, str=${"%.2f".format(baseStrength)}, danger=${"%.2f".format(opponentDanger)}, active=${situation.activePlayers}, pot=${round.potAmount}, call=${context.minCallAmount}, raises=${situation.raiseCount}) -> '$picked'."
        recordScores(context, utilities, temperature)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        if (config.variant.autoAcceptSideshow) {
            return "sideshow_accept"
        }
        val strength = computeJhanduHandStrength(evaluation, jokerCountInHand = 0, revealedJokers = 0)
        val acceptBias = (strength - 0.40) * 4.2 + centeredNoise(0.45)
        val acceptProb = 1.0 / (1.0 + exp(-acceptBias))
        return if (randomSource.nextDouble() < acceptProb) "sideshow_accept" else "sideshow_deny"
    }

    /**
     * Jhandu-calibrated overlapping hand strength in [0.0, 1.0].
     * Scales gently down on weaker made hands as more shared jokers reveal (field inflation).
     */
    private fun computeJhanduHandStrength(
        evaluation: EvaluatedHand,
        jokerCountInHand: Int,
        revealedJokers: Int,
    ): Double {
        val highRank = (evaluation.ranks.firstOrNull() ?: 8).coerceIn(2, 14)
        val secondRank = (evaluation.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val rankFrac = ((highRank - 2) / 12.0).coerceIn(0.0, 1.0)
        val kickerFrac = ((secondRank - 2) / 12.0).coerceIn(0.0, 1.0)
        val jokerBonus = jokerCountInHand.coerceIn(0, 3) * 0.025
        val inflation = revealedJokers * 0.04
        val base =
            when (evaluation.category) {
                6 -> 0.86 + (rankFrac * 0.12) // Trail
                5 -> 0.72 + (rankFrac * 0.14) // Pure Sequence
                4 -> 0.57 + (rankFrac * 0.14) // Sequence
                3 -> 0.44 + (rankFrac * 0.12) + (kickerFrac * 0.03) // Color
                2 -> 0.29 + (rankFrac * 0.15) + (kickerFrac * 0.04) // Pair
                else -> 0.06 + (rankFrac * 0.15) + (kickerFrac * 0.05) // High Card
            }
        return (base + jokerBonus - (inflation * (1.0 - base * 0.7))).coerceIn(0.0, 1.0)
    }

    private fun extractSituation(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): TableSituation {
        val activeSeats = Engine.getActiveSeats(round)
        val opponents = activeSeats.filter { it.id != seat.id }
        val seenOpponentRatio = if (opponents.isEmpty()) 0.0 else opponents.count { it.seen }.toDouble() / opponents.size.toDouble()

        val maxPot = max(1, config.maxPotAmount)
        val potRatio = (context.potAmount.toDouble() / maxPot.toDouble()).coerceIn(0.0, 1.0)
        val balance = max(1, seat.balance)
        val stackPressure = (context.minCallAmount.toDouble() / balance.toDouble()).coerceIn(0.0, 1.0)
        val potOddsCost = (context.minCallAmount.toDouble() / max(1, context.potAmount + context.minCallAmount).toDouble()).coerceIn(0.0, 1.0)

        var raiseCount = 0
        var blindTurns = 0
        var recentOpponentAction: String? = null
        var lastOwnAction: String? = null
        for (entry in round.actionLog) {
            if (entry.playerId == "system") continue
            if (entry.playerId == seat.id) {
                if (entry.actionType == "blind") blindTurns += 1
                if (entry.actionType != "see" && entry.actionType != "boot" && entry.actionType != "dealer_tip") {
                    lastOwnAction = entry.actionType
                }
                continue
            }
            if (entry.actionType == "raise") raiseCount += 1
            if (entry.actionType != "see") recentOpponentAction = entry.actionType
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
            lastOwnAction = lastOwnAction,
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
            if (roll <= cumulative) return action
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
        val safeSum = if (sum > 0.0) sum else utilities.size.toDouble()
        return expValues.mapValues { (_, v) -> v / safeSum }
    }

    private fun recordScores(context: BotDecisionContext, utilities: Map<String, Double>, temperature: Double) {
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

    private fun centeredNoise(scale: Double): Double {
        val u1 = randomSource.nextDouble().coerceIn(1e-6, 1.0 - 1e-6)
        val u2 = randomSource.nextDouble()
        val gaussian = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
        return gaussian.coerceIn(-2.5, 2.5) * scale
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
        val lastOwnAction: String?,
        val seenOpponentRatio: Double,
        val sideShowOutcome: String?,
    )
}

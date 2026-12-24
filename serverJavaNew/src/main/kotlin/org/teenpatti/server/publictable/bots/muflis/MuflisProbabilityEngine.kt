package org.teenpatti.server.publictable.bots.muflis

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Pure dynamic probability engine for Muflis Teen Patti.
 *
 * Computes normalized action probabilities from:
 * - Continuous Muflis lowball hand strength (never fixed actions for weak/strong hands!)
 * - Full live game state (pot, invested chips, chaal/raise amount, stage, player count)
 * - Aggregated & recent opponent behaviour profile (Bayesian confidence-weighted)
 * - Bot's recent action history (anti-repetition damping)
 * - Legal actions only
 */
internal object MuflisProbabilityEngine {
    data class ProbabilityResult(
        val probabilities: Map<String, Double>,
        val utilities: Map<String, Double>,
        val temperature: Double,
        val effectiveStrength: Double,
        val danger: Double,
    )

    fun computeUnseenProbabilities(
        state: MuflisGameState,
        opponent: MuflisOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val oppAgg = (opponent.aggressionScore - 0.5) * opponent.confidence
        val utilities = linkedMapOf<String, Double>()

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        if (legal.contains("blind")) {
            // Dynamically stay blind longer on calm/passive tables, transition earlier under pressure.
            utilities["blind"] =
                1.05 -
                    (state.blindTurnsByBot * 0.34) -
                    (state.raiseCount * 0.32) -
                    (state.bettingStage * 0.45) -
                    (state.stackPressure * 1.65) -
                    (oppAgg * 0.60) +
                    (if (opponent.passivityScore > 0.55) 0.25 else 0.0) +
                    antiRepeat("blind") +
                    noise(0.45)
        }
        if (legal.contains("see")) {
            utilities["see"] =
                0.70 +
                    (state.blindTurnsByBot * 0.40) +
                    (state.raiseCount * 0.42) +
                    (state.potRatio * 0.55) +
                    (state.seenOpponentRatio * 0.32) +
                    (oppAgg * 0.50) +
                    (if (state.recentOpponentAction == "raise" || state.recentOpponentAction == "sideshow-requested") 0.35 else 0.0) +
                    antiRepeat("see") +
                    noise(0.42)
        }
        if (legal.contains("raise")) {
            // Occasional blind raises pressure tight/high-folding opponents.
            utilities["raise"] =
                -0.65 +
                    (opponent.pressureFoldRate * opponent.confidence * 0.85) -
                    (state.stackPressure * 1.90) -
                    (state.raiseCount * 0.35) +
                    (if (state.recentOpponentAction == "blind") 0.40 else 0.0) +
                    antiRepeat("raise") +
                    noise(0.55)
        }
        if (legal.contains("pack")) {
            utilities["pack"] =
                -2.15 +
                    (state.stackPressure * 3.10) +
                    (state.raiseCount * 0.48) +
                    (state.potOddsCost * 1.15) +
                    antiRepeat("pack") +
                    noise(0.38)
        }

        val temperature = (0.88 + (opponent.unpredictabilityScore * 0.22) + (noise(0.15))).coerceIn(0.72, 1.42)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = 0.5,
            danger = computeDanger(state, opponent),
        )
    }

    fun computeSeenProbabilities(
        hand: MuflisHandEvaluation,
        state: MuflisGameState,
        opponent: MuflisOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val base = hand.lowballStrength
        val danger = computeDanger(state, opponent)
        val bluffVulnerability = (opponent.bluffEstimate - 0.15) * opponent.confidence
        val foldEquity = (opponent.pressureFoldRate * 0.6 + opponent.largePotPackRate * 0.4) * opponent.confidence
        val sideShowBonus =
            when (state.lastSideShowOutcome) {
                "won" -> 0.08
                "denied" -> -0.05
                else -> 0.0
            }

        // Lowball effective strength adjusts dynamically for table danger & opponent bluff frequency.
        val effective =
            (base + sideShowBonus + (bluffVulnerability * 0.14) - (danger * 0.34) + noise(0.10)).coerceIn(0.0, 1.0)

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        val utilities = linkedMapOf<String, Double>()

        if (legal.contains("pack")) {
            utilities["pack"] =
                1.05 -
                    (effective * 3.20) +
                    (danger * 1.25) +
                    (state.stackPressure * 1.05) -
                    (state.potRatio * 0.45) -
                    (state.investedRatio * 0.35) +
                    (if (state.headsUp) -0.25 else 0.10) +
                    antiRepeat("pack") +
                    noise(0.45)
        }

        if (legal.contains("chaal")) {
            val midFit = 1.0 - abs(effective - 0.55)
            // Strong lowball hands occasionally slow-play trap via chaal; weak hands occasionally float.
            utilities["chaal"] =
                0.85 +
                    (midFit * 0.85) +
                    (state.potRatio * 0.35) +
                    (if (state.recentOpponentAction == "raise" && base >= 0.72) 0.35 else 0.0) -
                    (state.stackPressure * 0.65) +
                    antiRepeat("chaal") +
                    noise(0.48)
        }

        if (legal.contains("raise")) {
            // Mixes value raises on strong lowball hands with situational bluffs against tight/folding opponents.
            val bluffBonus =
                if (base < 0.42 && state.stackPressure < 0.30) {
                    0.35 + (foldEquity * 0.90) - (state.raiseCount * 0.18)
                } else {
                    0.0
                }
            utilities["raise"] =
                -0.45 +
                    (effective * 2.45) +
                    bluffBonus +
                    (if (state.recentOpponentAction == "blind") 0.30 else 0.0) +
                    (if (state.headsUp) 0.25 else 0.0) -
                    (state.stackPressure * 1.45) -
                    (state.potOddsCost * 0.50) -
                    (state.raiseCount * 0.22) +
                    antiRepeat("raise") +
                    noise(0.55)
        }

        if (legal.contains("sideshow")) {
            val probeFit = 1.0 - abs(base - 0.55) * 1.35
            utilities["sideshow"] =
                0.10 +
                    (probeFit * 1.10) +
                    (state.potRatio * 0.48) +
                    (opponent.sideshowAcceptRate * opponent.confidence * 0.35) +
                    (if (state.lastSideShowOutcome == "won") 0.22 else 0.0) +
                    (if (state.lastSideShowOutcome == "denied") -0.45 else 0.0) +
                    (if (state.recentOpponentAction == "raise") 0.22 else 0.0) +
                    antiRepeat("sideshow") +
                    noise(0.50)
        }

        if (legal.contains("show")) {
            // Heads-up SHOW is dynamically balanced against continuing, raising, or folding — NEVER fixed!
            val showdownDrive =
                0.15 +
                    (state.potRatio * 1.15) +
                    (state.stackPressure * 0.85) +
                    (state.investedRatio * 0.45) +
                    (if (state.raiseCount > 0) 0.30 else 0.0) +
                    (if (effective in 0.25..0.82) 0.45 else -0.15) +
                    antiRepeat("show") +
                    noise(0.50)
            utilities["show"] = showdownDrive
        }

        // Higher randomized temperature keeps even identical hands diverse across rounds.
        val clarity = abs(effective - 0.5) * 2.0
        val temperature =
            (1.10 - (clarity * 0.20) + (opponent.unpredictabilityScore * 0.18) + (noise(0.12))).coerceIn(0.82, 1.48)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = effective,
            danger = danger,
        )
    }

    /**
     * Dynamic expected-benefit evaluation for responding to a side-show request in Muflis.
     * Replaces the permanent 62% cutoff with smooth EV + opponent behaviour + randomized temperature.
     */
    fun computeSideShowResponseProbabilities(
        winProbability: Double,
        hand: MuflisHandEvaluation,
        state: MuflisGameState,
        opponent: MuflisOpponentProfile,
        legalActions: List<String>,
        recentResponses: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        if (legal.size == 1) {
            val only = legal.first()
            return ProbabilityResult(mapOf(only to 1.0), mapOf(only to 1.0), 1.0, hand.lowballStrength, 0.0)
        }

        // Dynamic EV: winning earns the pot; denying forces betting to continue under future risk.
        val winEv = winProbability * state.potAmount
        val denyCost = state.minCallAmount * (0.4 + state.stackPressure * 0.6)
        val evEdge = ((winEv - (1.0 - winProbability) * max(1, state.potAmount)) / max(1, state.potAmount).toDouble())
        val bluffAdjust = (opponent.bluffEstimate - 0.15) * opponent.confidence * 0.45
        val oppAggAdjust = (opponent.aggressionScore - 0.5) * opponent.confidence * -0.25
        val potUrgency = state.potRatio * 0.35 + (denyCost / max(1, state.potAmount)) * 0.40

        val acceptUtility =
            (evEdge * 3.1) +
                ((hand.lowballStrength - 0.48) * 1.4) +
                bluffAdjust +
                oppAggAdjust +
                potUrgency +
                repeatPenalty("sideshow_accept", recentResponses, scale = 0.25) +
                noise(0.42)

        val denyUtility =
            (-evEdge * 2.6) +
                ((0.48 - hand.lowballStrength) * 1.1) +
                (if (opponent.tightnessScore > 0.65) 0.22 * opponent.confidence else 0.0) +
                repeatPenalty("sideshow_deny", recentResponses, scale = 0.25) +
                noise(0.42)

        val utilities = linkedMapOf<String, Double>()
        if (legal.contains("sideshow_accept")) utilities["sideshow_accept"] = acceptUtility
        if (legal.contains("sideshow_deny")) utilities["sideshow_deny"] = denyUtility

        val temperature = (0.78 + (noise(0.10))).coerceIn(0.62, 1.15)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = hand.lowballStrength,
            danger = computeDanger(state, opponent),
        )
    }

    private fun computeDanger(state: MuflisGameState, opponent: MuflisOpponentProfile): Double {
        val oppAgg = (opponent.aggressionScore - 0.5) * opponent.confidence
        return (
            (state.raiseCount * 0.19) +
                (if (state.recentOpponentAction == "raise") 0.16 else 0.0) +
                (if (state.recentOpponentAction == "sideshow-requested") 0.08 else 0.0) +
                (state.potOddsCost * 0.26) +
                (state.stackPressure * 0.34) +
                ((state.activePlayers - 2).coerceAtLeast(0) * 0.07) +
                (oppAgg * 0.22)
        ).coerceIn(0.0, 1.0)
    }

    private fun repeatPenalty(action: String, recent: List<String>, scale: Double = 0.28): Double {
        if (recent.isEmpty()) return 0.0
        var penalty = 0.0
        if (recent.last() == action) penalty -= scale
        val recentCount = recent.takeLast(3).count { it == action }
        if (recentCount >= 2) penalty -= scale * 0.85
        return penalty
    }

    private fun softmax(utilities: Map<String, Double>, temperature: Double): Map<String, Double> {
        if (utilities.isEmpty()) return emptyMap()
        val safeTemp = max(0.05, temperature)
        val maxU = utilities.values.maxOrNull() ?: 0.0
        val expMap = linkedMapOf<String, Double>()
        var sum = 0.0
        for ((k, u) in utilities) {
            val e = exp(((u - maxU) / safeTemp).coerceIn(-20.0, 20.0))
            expMap[k] = e
            sum += e
        }
        val denom = if (sum > 0.0) sum else utilities.size.toDouble()
        return expMap.mapValues { (_, v) -> v / denom }
    }
}

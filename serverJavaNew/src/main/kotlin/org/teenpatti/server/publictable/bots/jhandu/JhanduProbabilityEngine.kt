package org.teenpatti.server.publictable.bots.jhandu

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Pure dynamic probability engine for Jhandu Teen Patti.
 *
 * Key design choices:
 * - No fixed shared-joker reveal threshold for Blind -> See transitions.
 * - No fixed hand-category-to-action mappings (no 55/45 Trail, no auto-sideshow, no auto-pack High Card).
 * - No unconditional heads-up Show.
 * - Single non-double-counted threat signal with Bayesian range-width & surviving-range adjustments.
 * - Anti-repetition damping across recent bot actions.
 */
internal object JhanduProbabilityEngine {
    data class ProbabilityResult(
        val probabilities: Map<String, Double>,
        val utilities: Map<String, Double>,
        val temperature: Double,
        val effectiveStrength: Double,
        val danger: Double,
    )

    fun computeUnseenProbabilities(
        state: JhanduGameState,
        jokerState: JhanduJokerState,
        opponent: JhanduOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val conf = opponent.confidence
        val oppAgg = (opponent.aggressionScore - 0.5) * conf
        val utilities = linkedMapOf<String, Double>()

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        if (legal.contains("blind")) {
            // Smoothly prefers staying blind early with fewer jokers revealed, while remaining
            // genuinely stochastic at every joker count (0, 1, 2, and 3).
            utilities["blind"] =
                1.08 +
                    (jokerState.uncertainty * 0.45) -
                    (state.blindTurnsByBot * 0.32) -
                    (state.raiseCount * 0.28) -
                    (state.bettingStage * 0.38) -
                    (state.stackPressure * 1.55) -
                    (oppAgg * 0.50) +
                    (if (opponent.passivityScore > 0.55) 0.22 else 0.0) +
                    antiRepeat("blind") +
                    noise(0.50)
        }
        if (legal.contains("see")) {
            // Smoothly rises as jokers reveal, blind turns accumulate, pot grows, or pressure increases.
            utilities["see"] =
                0.55 +
                    (jokerState.revealStage * 0.62) +
                    (state.blindTurnsByBot * 0.34) +
                    (state.raiseCount * 0.40) +
                    (state.potRatio * 0.48) +
                    (state.seenOpponentRatio * 0.28) +
                    (oppAgg * 0.45) +
                    (if (state.recentOpponentAction == "raise" || state.recentOpponentAction == "sideshow-requested") 0.35 else 0.0) +
                    antiRepeat("see") +
                    noise(0.50)
        }
        if (legal.contains("pack")) {
            utilities["pack"] =
                -2.20 +
                    (state.stackPressure * 3.10) +
                    (state.raiseCount * 0.48) +
                    (state.potOddsCost * 1.15) +
                    antiRepeat("pack") +
                    noise(0.38)
        }

        val temperature = (0.90 + (opponent.unpredictabilityScore * 0.22) + noise(0.14)).coerceIn(0.72, 1.42)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = 0.5,
            danger = computeDanger(state, opponent),
        )
    }

    fun computeSeenProbabilities(
        hand: JhanduHandEvaluation,
        state: JhanduGameState,
        opponent: JhanduOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        autoAcceptSideshow: Boolean,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val base = hand.adjustedStrength
        val joker = hand.jokerState
        val conf = opponent.confidence

        // Bayesian range-width estimation from public stats only:
        val wideRangeDiscount = ((opponent.raiseRate - 0.18).coerceAtLeast(0.0) * 1.9 * conf).coerceIn(0.0, 0.72)
        val tightRaiserBoost = ((0.18 - opponent.raiseRate).coerceAtLeast(0.0) * 2.4 * conf).coerceIn(0.0, 0.45)
        val survivingRangeTightness =
            (
                ((opponent.packRate - 0.22).coerceAtLeast(0.0) * 0.90) +
                    ((opponent.pressureFoldRate - 0.34).coerceAtLeast(0.0) * 0.55)
            ).coerceIn(0.0, 0.42) *
                conf *
                (0.45 + state.bettingStage * 0.55 + (if (state.raiseCount > 0) 0.35 else 0.0)).coerceIn(0.45, 1.25)
        val bluffAdj = ((opponent.bluffEstimate - 0.15) * conf).coerceIn(-0.10, 0.25)

        val raiseEventThreat =
            ((state.raiseCount.coerceAtMost(3) * 0.14) + (if (state.recentOpponentAction == "raise") 0.15 else 0.0)) *
                (1.0 - wideRangeDiscount + tightRaiserBoost)
        val cardThreat =
            (
                raiseEventThreat +
                    (survivingRangeTightness * 0.42) +
                    ((state.activePlayers - 2).coerceAtLeast(0) * 0.06) +
                    (if (state.recentOpponentAction == "sideshow-requested") 0.05 else 0.0)
            ).coerceIn(0.0, 0.92)

        val foldEquity = (opponent.pressureFoldRate * 0.60 + opponent.largePotPackRate * 0.40) * conf
        val jokerEdge = if (hand.jokerUpgradeDelta > 0.0) (0.03 + hand.jokerUpgradeDelta * 0.14) else 0.0
        val sideShowBonus =
            when (state.lastSideShowOutcome) {
                "won" -> 0.06
                "denied" -> -0.04
                else -> 0.0
            }

        val effective =
            (base + jokerEdge + sideShowBonus + (bluffAdj * 0.16) - (cardThreat * 0.26) + noise(0.09)).coerceIn(0.0, 1.0)

        val requiredEquity =
            (state.potOddsCost * 0.92 + state.stackPressure * 0.26 + survivingRangeTightness * 0.34).coerceIn(0.06, 0.84)
        val equityEdge = effective - requiredEquity

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        val utilities = linkedMapOf<String, Double>()

        if (legal.contains("pack")) {
            val tightValueFear =
                if ((state.recentOpponentAction == "raise" || state.raiseCount > 0) && base < 0.60) {
                    tightRaiserBoost * (0.60 - base) * 4.2
                } else {
                    0.0
                }
            utilities["pack"] =
                -0.08 -
                    (equityEdge * 4.5) +
                    tightValueFear +
                    (survivingRangeTightness * 0.90) +
                    (state.stackPressure * 0.65) -
                    (state.potRatio * 0.35) -
                    (state.investedRatio * 0.28) +
                    (if (state.headsUp) -0.45 else 0.12) +
                    antiRepeat("pack") +
                    noise(0.40)
        }

        if (legal.contains("chaal")) {
            val trapAgainstAgg =
                if ((base >= 0.60 || hand.jokerUpgradeDelta >= 0.22) &&
                    (state.recentOpponentAction == "raise" || opponent.raiseRate > 0.28)
                ) {
                    0.55
                } else {
                    0.0
                }
            val equityCallBonus = (equityEdge * 1.45).coerceIn(-0.85, 0.90)
            utilities["chaal"] =
                0.82 +
                    equityCallBonus +
                    trapAgainstAgg +
                    (state.potRatio * 0.30) -
                    (state.stackPressure * 0.55) +
                    antiRepeat("chaal") +
                    noise(0.42)
        }

        if (legal.contains("raise")) {
            val bluffBonus =
                if (base < 0.42 && state.stackPressure < 0.25 && state.raiseCount == 0) {
                    0.18 + (foldEquity * 1.40) - (wideRangeDiscount * 0.50)
                } else {
                    0.0
                }
            val valueRaiseDrive = if (effective >= 0.54) (effective - 0.50) * 3.8 else (effective - 0.50) * 1.9
            utilities["raise"] =
                -0.12 +
                    valueRaiseDrive +
                    bluffBonus +
                    (if (hand.jokerUpgradeDelta >= 0.20) 0.18 else 0.0) +
                    (if (state.recentOpponentAction == "blind") 0.30 else 0.0) +
                    (if (state.headsUp) 0.20 else 0.0) -
                    (state.stackPressure * 1.45) -
                    (state.potOddsCost * 0.45) -
                    (state.raiseCount * 0.20) +
                    antiRepeat("raise") +
                    noise(0.48)
        }

        if (legal.contains("sideshow")) {
            // In Jhandu, sideshow is auto-accepted: it's an immediate 1-v-1 showdown against the previous seen seat.
            // Stronger hands enjoy knocking out bluffers/medium hands; weak hands avoid guaranteed auto-accepted elimination.
            val probeFit =
                if (autoAcceptSideshow) {
                    1.0 - abs(base - 0.56) * 1.35
                } else {
                    1.0 - abs(base - 0.48) * 1.25
                }
            val autoAcceptRisk = if (autoAcceptSideshow && base < 0.32) -0.55 else 0.0
            val monsterSlowPlay = if (base >= 0.86 && state.activePlayers >= 3) -0.45 else 0.0
            utilities["sideshow"] =
                0.08 +
                    (probeFit * 1.15) +
                    autoAcceptRisk +
                    monsterSlowPlay +
                    (state.potRatio * 0.42) +
                    (wideRangeDiscount * 0.42) +
                    (if (autoAcceptSideshow) 0.12 else opponent.sideshowAcceptRate * conf * 0.28) +
                    (if (state.lastSideShowOutcome == "won") 0.14 else 0.0) +
                    (if (state.lastSideShowOutcome == "denied") -0.35 else 0.0) +
                    antiRepeat("sideshow") +
                    noise(0.46)
        }

        if (legal.contains("show")) {
            // Dynamic heads-up show (NOT unconditional): scales with pot commitment, bluff-catching, and joker reveal stage.
            utilities["show"] =
                0.30 +
                    (state.potRatio * 1.12) +
                    (state.stackPressure * 0.85) +
                    (state.investedRatio * 0.38) +
                    (wideRangeDiscount * 0.45) +
                    (joker.revealStage * 0.18) +
                    (if (state.raiseCount > 0) 0.28 else 0.0) +
                    (if (effective in 0.25..0.85) 0.42 else -0.12) +
                    antiRepeat("show") +
                    noise(0.46)
        }

        val clarity = abs(effective - 0.5) * 2.0
        val temperature =
            (0.98 - (clarity * 0.18) + (opponent.unpredictabilityScore * 0.16) + noise(0.10)).coerceIn(0.70, 1.34)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = effective,
            danger = cardThreat,
        )
    }

    /** Dynamic side-show response probabilities if `autoAcceptSideshow` is disabled. */
    fun computeSideShowResponseProbabilities(
        winProbability: Double,
        hand: JhanduHandEvaluation,
        state: JhanduGameState,
        opponent: JhanduOpponentProfile,
        legalActions: List<String>,
        recentResponses: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        if (legal.size == 1) {
            val only = legal.first()
            return ProbabilityResult(mapOf(only to 1.0), mapOf(only to 1.0), 1.0, hand.adjustedStrength, 0.0)
        }

        val evEdge = (winProbability * 2.0) - 1.0
        val bluffAdjust = (opponent.bluffEstimate - 0.15) * opponent.confidence * 0.45
        val oppAggAdjust = (opponent.aggressionScore - 0.5) * opponent.confidence * -0.25
        val denyCost = state.minCallAmount * (0.4 + state.stackPressure * 0.6)
        val potUrgency = state.potRatio * 0.35 + (denyCost / max(1, state.potAmount)) * 0.40

        val acceptUtility =
            (evEdge * 2.8) +
                ((hand.adjustedStrength - 0.46) * 1.35) +
                bluffAdjust +
                oppAggAdjust +
                potUrgency +
                repeatPenalty("sideshow_accept", recentResponses, scale = 0.25) +
                noise(0.42)
        val denyUtility =
            (-evEdge * 2.4) +
                ((0.46 - hand.adjustedStrength) * 1.05) +
                (if (opponent.tightnessScore > 0.65) 0.22 * opponent.confidence else 0.0) +
                repeatPenalty("sideshow_deny", recentResponses, scale = 0.25) +
                noise(0.42)

        val utilities = linkedMapOf<String, Double>()
        if (legal.contains("sideshow_accept")) utilities["sideshow_accept"] = acceptUtility
        if (legal.contains("sideshow_deny")) utilities["sideshow_deny"] = denyUtility

        val temperature = (0.78 + noise(0.10)).coerceIn(0.62, 1.15)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = hand.adjustedStrength,
            danger = computeDanger(state, opponent),
        )
    }

    private fun computeDanger(state: JhanduGameState, opponent: JhanduOpponentProfile): Double {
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
        if (recent.takeLast(3).count { it == action } >= 2) penalty -= scale * 0.85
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

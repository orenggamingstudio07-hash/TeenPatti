package org.teenpatti.server.publictable.bots.flipper

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Pure dynamic probability engine for Flipper Teen Patti.
 * Incorporates Blue Flipper activation & upgrade delta, continuous hand strength, live game state,
 * Bayesian-smoothed opponent profile, and anti-repetition damping across legal actions only.
 */
internal object FlipperProbabilityEngine {
    data class ProbabilityResult(
        val probabilities: Map<String, Double>,
        val utilities: Map<String, Double>,
        val temperature: Double,
        val effectiveStrength: Double,
        val danger: Double,
    )

    fun computeUnseenProbabilities(
        state: FlipperGameState,
        opponent: FlipperOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val oppAgg = (opponent.aggressionScore - 0.5) * opponent.confidence
        val utilities = linkedMapOf<String, Double>()

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        if (legal.contains("blind")) {
            utilities["blind"] =
                1.05 -
                    (state.blindTurnsByBot * 0.34) -
                    (state.raiseCount * 0.30) -
                    (state.bettingStage * 0.42) -
                    (state.stackPressure * 1.65) -
                    (oppAgg * 0.58) +
                    (if (opponent.passivityScore > 0.55) 0.24 else 0.0) +
                    antiRepeat("blind") +
                    noise(0.45)
        }
        if (legal.contains("see")) {
            utilities["see"] =
                0.72 +
                    (state.blindTurnsByBot * 0.40) +
                    (state.raiseCount * 0.42) +
                    (state.potRatio * 0.52) +
                    (state.seenOpponentRatio * 0.30) +
                    (oppAgg * 0.48) +
                    (if (state.recentOpponentAction == "raise" || state.recentOpponentAction == "sideshow-requested") 0.35 else 0.0) +
                    antiRepeat("see") +
                    noise(0.42)
        }
        if (legal.contains("raise")) {
            utilities["raise"] =
                -0.65 +
                    (opponent.pressureFoldRate * opponent.confidence * 0.85) -
                    (state.stackPressure * 1.90) -
                    (state.raiseCount * 0.35) +
                    (if (state.recentOpponentAction == "blind") 0.38 else 0.0) +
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

        val temperature = (0.88 + (opponent.unpredictabilityScore * 0.22) + noise(0.15)).coerceIn(0.72, 1.42)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = 0.5,
            danger = computeDanger(state, opponent),
        )
    }

    fun computeSeenProbabilities(
        hand: FlipperHandEvaluation,
        state: FlipperGameState,
        opponent: FlipperOpponentProfile,
        legalActions: List<String>,
        recentOwnActions: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        val base = hand.effectiveStrength

        // Estimate how narrow/strong an opponent's range actually is using only public observable stats:
        // Frequent raisers (high raiseRate) carry a wide/bluffy range; rare raisers carry a tight value range.
        // High-pack-rate opponents who stay in past betting rounds also hold a narrowed, stronger surviving range.
        val conf = opponent.confidence
        val wideRangeDiscount = ((opponent.raiseRate - 0.18).coerceAtLeast(0.0) * 1.9 * conf).coerceIn(0.0, 0.72)
        val tightRaiserBoost = ((0.18 - opponent.raiseRate).coerceAtLeast(0.0) * 2.4 * conf).coerceIn(0.0, 0.45)
        val survivingRangeTightness =
            (
                ((opponent.packRate - 0.22).coerceAtLeast(0.0) * 0.90) +
                    ((opponent.pressureFoldRate - 0.34).coerceAtLeast(0.0) * 0.55)
            ).coerceIn(0.0, 0.42) * conf * (0.45 + state.bettingStage * 0.55 + (if (state.raiseCount > 0) 0.35 else 0.0)).coerceIn(0.45, 1.25)
        val bluffAdj = ((opponent.bluffEstimate - 0.15) * conf).coerceIn(-0.10, 0.25)

        // Single, non-double-counted threat signal combining range-adjusted raises, surviving-range tightness, and table size.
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

        // Fold equity rises against opponents who statistically fold under pressure or in large pots.
        val foldEquity = (opponent.pressureFoldRate * 0.60 + opponent.largePotPackRate * 0.40) * conf
        val hiddenFlipperEdge = if (hand.flipperActivated) (0.04 + hand.upgradeDelta * 0.14) else 0.0
        val sideShowBonus =
            when (state.lastSideShowOutcome) {
                "won" -> 0.07
                "denied" -> -0.04
                else -> 0.0
            }

        val effective =
            (base + hiddenFlipperEdge + sideShowBonus + (bluffAdj * 0.16) - (cardThreat * 0.28) + noise(0.09)).coerceIn(0.0, 1.0)

        // Pot-odds driven equity edge adjusted for the opponent's surviving range tightness.
        val requiredEquity =
            (state.potOddsCost * 0.92 + state.stackPressure * 0.26 + survivingRangeTightness * 0.36).coerceIn(0.06, 0.84)
        val equityEdge = effective - requiredEquity

        fun antiRepeat(action: String): Double = repeatPenalty(action, recentOwnActions)

        val utilities = linkedMapOf<String, Double>()

        if (legal.contains("pack")) {
            // Rational fold: driven by negative range-adjusted equity edge & tight-raiser value threat.
            // Never double-counts raise danger against frequent/wide raisers!
            val tightValueFear =
                if ((state.recentOpponentAction == "raise" || state.raiseCount > 0) && base < 0.62) {
                    tightRaiserBoost * (0.62 - base) * 4.5
                } else {
                    0.0
                }
            utilities["pack"] =
                -0.05 -
                    (equityEdge * 4.6) +
                    tightValueFear +
                    (survivingRangeTightness * 0.95) +
                    (state.stackPressure * 0.65) -
                    (state.potRatio * 0.35) -
                    (state.investedRatio * 0.30) +
                    (if (state.headsUp) -0.45 else 0.12) +
                    antiRepeat("pack") +
                    noise(0.38)
        }

        if (legal.contains("chaal")) {
            // Calls comfortably with positive equity, and slow-plays strong hands/upgrades against frequent raisers.
            val trapAgainstAgg =
                if ((base >= 0.62 || (hand.flipperActivated && hand.upgradeDelta >= 0.15)) &&
                    (state.recentOpponentAction == "raise" || opponent.raiseRate > 0.28)
                ) {
                    0.55
                } else {
                    0.0
                }
            val equityCallBonus = (equityEdge * 1.5).coerceIn(-0.9, 0.9)
            utilities["chaal"] =
                0.80 +
                    equityCallBonus +
                    trapAgainstAgg +
                    (state.potRatio * 0.30) -
                    (state.stackPressure * 0.55) +
                    antiRepeat("chaal") +
                    noise(0.40)
        }

        if (legal.contains("raise")) {
            // Value-raise strong hands; bluff-raise selectively ONLY against high-fold-rate opponents in calm spots.
            val bluffBonus =
                if (base < 0.42 && state.stackPressure < 0.25 && state.raiseCount == 0) {
                    0.18 + (foldEquity * 1.45) - (wideRangeDiscount * 0.50)
                } else {
                    0.0
                }
            val valueRaiseDrive = if (effective >= 0.55) (effective - 0.50) * 3.8 else (effective - 0.50) * 1.9
            utilities["raise"] =
                -0.12 +
                    valueRaiseDrive +
                    bluffBonus +
                    (if (hand.flipperActivated && hand.upgradeDelta >= 0.18) 0.20 else 0.0) +
                    (if (state.recentOpponentAction == "blind") 0.30 else 0.0) +
                    (if (state.headsUp) 0.20 else 0.0) -
                    (state.stackPressure * 1.50) -
                    (state.potOddsCost * 0.45) -
                    (state.raiseCount * 0.20) +
                    antiRepeat("raise") +
                    noise(0.46)
        }

        if (legal.contains("sideshow")) {
            // Probe medium hands and challenge high-frequency raisers cheaply when pot odds are reasonable.
            val probeFit = 1.0 - abs(base - 0.48) * 1.25
            utilities["sideshow"] =
                0.12 +
                    (probeFit * 1.15) +
                    (state.potRatio * 0.42) +
                    (wideRangeDiscount * 0.40) +
                    (opponent.sideshowAcceptRate * conf * 0.30) +
                    (if (state.lastSideShowOutcome == "won") 0.18 else 0.0) +
                    (if (state.lastSideShowOutcome == "denied") -0.38 else 0.0) +
                    antiRepeat("sideshow") +
                    noise(0.44)
        }

        if (legal.contains("show")) {
            // Heads-up show scales naturally with pot commitment, wide-range bluff catching, and hand strength.
            utilities["show"] =
                0.35 +
                    (state.potRatio * 1.15) +
                    (state.stackPressure * 0.85) +
                    (state.investedRatio * 0.40) +
                    (wideRangeDiscount * 0.45) +
                    (if (state.raiseCount > 0) 0.30 else 0.0) +
                    (if (effective in 0.25..0.85) 0.45 else -0.10) +
                    antiRepeat("show") +
                    noise(0.44)
        }

        val clarity = abs(effective - 0.5) * 2.0
        val temperature =
            (0.98 - (clarity * 0.20) + (opponent.unpredictabilityScore * 0.16) + noise(0.10)).coerceIn(0.70, 1.32)
        return ProbabilityResult(
            probabilities = softmax(utilities, temperature),
            utilities = utilities,
            temperature = temperature,
            effectiveStrength = effective,
            danger = cardThreat,
        )
    }

    /**
     * Dynamic expected-benefit evaluation for Flipper side-show responses (no permanent 62% cutoff).
     */
    fun computeSideShowResponseProbabilities(
        winProbability: Double,
        hand: FlipperHandEvaluation,
        state: FlipperGameState,
        opponent: FlipperOpponentProfile,
        legalActions: List<String>,
        recentResponses: List<String>,
        noise: (Double) -> Double,
    ): ProbabilityResult {
        val legal = legalActions.distinct()
        if (legal.size == 1) {
            val only = legal.first()
            return ProbabilityResult(mapOf(only to 1.0), mapOf(only to 1.0), 1.0, hand.effectiveStrength, 0.0)
        }

        val evEdge = (winProbability * 2.0) - 1.0
        val bluffAdjust = (opponent.bluffEstimate - 0.15) * opponent.confidence * 0.45
        val oppAggAdjust = (opponent.aggressionScore - 0.5) * opponent.confidence * -0.25
        val hiddenEdge = if (hand.flipperActivated) 0.18 + (hand.upgradeDelta * 0.45) else 0.0
        val denyCost = state.minCallAmount * (0.4 + state.stackPressure * 0.6)
        val potUrgency = state.potRatio * 0.35 + (denyCost / max(1, state.potAmount)) * 0.40

        val acceptUtility =
            (evEdge * 2.8) +
                ((hand.effectiveStrength - 0.46) * 1.35) +
                hiddenEdge +
                bluffAdjust +
                oppAggAdjust +
                potUrgency +
                repeatPenalty("sideshow_accept", recentResponses, scale = 0.25) +
                noise(0.42)

        val denyUtility =
            (-evEdge * 2.4) +
                ((0.46 - hand.effectiveStrength) * 1.05) +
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
            effectiveStrength = hand.effectiveStrength,
            danger = computeDanger(state, opponent),
        )
    }

    private fun computeDanger(state: FlipperGameState, opponent: FlipperOpponentProfile): Double {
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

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
 * Human-focused dynamic Classic bot policy.
 *
 * Target analysis rule:
 * - While at least one real human player is active (not packed), bots analyze ONLY real human
 *   player(s) and ignore other bots completely.
 * - Once all real human players have packed, bots fall back to analyzing other active bots as
 *   if they were human players.
 *
 * Blind / unseen rule:
 * - As soon as any analyzed player sees their cards, the bot immediately chooses `see` on its turn.
 * - Otherwise it dynamically mixes `blind` / `see` / `pack` (never `chaal` or `raise` while unseen).
 *
 * Seen hand rules:
 * - High Card without A, K, Q, J -> `pack` (heads-up -> `show`).
 * - High Card with A, K, Q, J -> random mix of `chaal`, `sideshow`, `raise` (heads-up -> `show`).
 * - Trail / Pure Sequence / Sequence -> random mix of `raise` and `chaal` up to 100% of pot.
 * - Color or Pair of A/K/Q/J -> random mix of `raise`, `chaal`, `sideshow` up to 60–70% of pot,
 *   then `show` if available (else `sideshow` / `pack`).
 * - Pair of 2..10 -> random mix of `raise`, `chaal`, `sideshow` up to 50% of pot,
 *   then `show` if available (else `sideshow` / `pack`).
 *
 * Uses SecureRandom-backed softmax sampling, Box-Muller noise, and light anti-repetition damping
 * so the mix of legal actions stays unpredictable.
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
        val legal = context.legalActions.filter { it != "chaal" && it != "raise" }.toSet()
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Classic: no legal action available."
            return true
        }

        val situation = extractSituation(round, seat, context)

        // Immediately see cards on this bot's turn if any analyzed target (human, or bot fallback) has seen.
        if (situation.anyTargetSeen && legal.contains("see")) {
            context.winProbability = 0.0
            context.chosenAction = "see"
            context.rationale =
                "Classic (human-watch): analyzed ${situation.targetMode} saw cards, so bot immediately sees."
            BotDecisionSupport.addScore(context, "see", 1.0, 0.0, 1.0, context.rationale)
            return true
        }

        val utilities = linkedMapOf<String, Double>()
        if (legal.contains("blind")) {
            utilities["blind"] =
                1.35 -
                    (situation.blindTurns * 0.42) -
                    (situation.raiseCount * 0.35) -
                    (situation.stackPressure * 1.8) -
                    (if (situation.recentTargetAction == "raise") 0.55 else 0.0) -
                    (if (situation.headsUp) 0.25 else 0.0) +
                    centeredNoise(0.35)
        }
        if (legal.contains("see")) {
            utilities["see"] =
                0.75 +
                    (situation.blindTurns * 0.55) +
                    (situation.raiseCount * 0.48) +
                    (situation.potRatio * 0.65) +
                    (if (situation.recentTargetAction == "raise" || situation.recentTargetAction == "sideshow-requested") 0.45 else 0.0) +
                    (if (situation.headsUp) 0.2 else 0.0) +
                    centeredNoise(0.30)
        }
        if (legal.contains("pack")) {
            utilities["pack"] =
                -2.6 +
                    (situation.stackPressure * 3.8) +
                    (situation.raiseCount * 0.55) +
                    (situation.potOddsCost * 1.4) +
                    centeredNoise(0.25)
        }

        val temperature = (0.72 + randomSource.nextDouble() * 0.35).coerceIn(0.65, 1.15)
        val picked = sampleSoftmax(utilities, temperature)
        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Classic (dynamic blind, ${situation.targetMode}): '$picked' (blindTurns=${situation.blindTurns}, raises=${situation.raiseCount}, pot=${round.potAmount})."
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
            context.rationale = "Classic: no legal action available."
            return true
        }

        val evaluation = BotDecisionSupport.evaluateOwnSeenHand(config, seat, context.visibleState)
        val baseStrength = computeHandStrength(evaluation)
        val situation = extractSituation(round, seat, context)
        val label = evaluation.label.ifBlank { "category-${evaluation.category}" }
        val ranks = evaluation.ranks.ifEmpty { seat.cards.mapNotNull { cardRankValue(it.rank) } }
        val targetPlayedRaiseOrChaal = situation.recentTargetAction == "raise" || situation.recentTargetAction == "chaal"

        context.winProbability = baseStrength

        fun repeatPenalty(action: String): Double =
            if (situation.lastOwnAction == action) -0.35 else 0.0

        // Helper: random unpredictable mix across the requested candidate actions (only legal ones).
        fun chooseRandomMix(
            candidates: List<String>,
            biases: Map<String, Double> = emptyMap(),
            temperature: Double = (0.95 + randomSource.nextDouble() * 0.35).coerceIn(0.85, 1.40),
            note: String,
        ): Boolean {
            val utilities = linkedMapOf<String, Double>()
            for (action in candidates) {
                if (legal.contains(action)) {
                    utilities[action] = (biases[action] ?: 0.0) + repeatPenalty(action) + centeredNoise(0.38)
                }
            }
            if (utilities.isEmpty()) {
                val fallback = BotDecisionSupport.firstLegal(context, "show", "sideshow", "chaal", "raise", "pack")
                context.chosenAction = fallback
                context.rationale = "Classic ($note): fallback to '$fallback'."
                return true
            }
            val picked = sampleSoftmax(utilities, temperature)
            context.chosenAction = picked
            context.rationale =
                "Classic ($note, target=${situation.targetMode}, last=${situation.recentTargetAction ?: "none"}, pot=${"%.0f".format(situation.potRatio * 100)}%): $label -> '$picked'."
            recordScores(context, utilities, temperature)
            return true
        }

        // Helper: enforce pot-cap threshold for Group B (60-70%) and Group C (50%).
        fun handlePotCapReached(capLabel: String): Boolean {
            val chosen =
                when {
                    legal.contains("show") -> "show"
                    legal.contains("sideshow") -> "sideshow"
                    legal.contains("pack") -> "pack"
                    else -> BotDecisionSupport.firstLegal(context, "chaal", "raise", "pack")
                }
            context.chosenAction = chosen
            context.rationale =
                "Classic ($capLabel cap reached at ${"%.0f".format(situation.potRatio * 100)}%): $label -> '$chosen'."
            BotDecisionSupport.addScore(context, chosen, 1.0, 0.0, 1.0, context.rationale)
            return true
        }

        val pairRank = findPairRank(evaluation, seat)
        val hasAce = ranks.any { it == 14 } || seat.cards.any { it.rank.equals("A", ignoreCase = true) }
        val hasHighFaceOrAce = ranks.any { it in HIGH_CARD_KEEP_RANKS }

        // 0. Heads-up against a real human player: High Card WITHOUT Ace packs (never show).
        if (situation.headsUp && situation.targetMode == "human" && evaluation.category == 1 && !hasAce && legal.contains("pack")) {
            context.chosenAction = "pack"
            context.rationale = "Classic (heads-up vs human): $label without Ace -> 'pack'."
            BotDecisionSupport.addScore(context, "pack", 1.0, 0.0, 1.0, context.rationale)
            return true
        }

        // 1. Trail (6), Pure Sequence (5), Sequence (4): mix Raise & Chaal up to 100% of pot.
        if (evaluation.category in 4..6) {
            if (legal.contains("show") && situation.headsUp) {
                context.chosenAction = "show"
                context.rationale = "Classic (heads-up strong made hand): $label -> 'show'."
                return true
            }
            val biases =
                if (targetPlayedRaiseOrChaal) {
                    mapOf("raise" to 0.15, "chaal" to 0.15)
                } else {
                    mapOf("raise" to 0.10, "chaal" to 0.20)
                }
            return chooseRandomMix(
                candidates = listOf("raise", "chaal"),
                biases = biases,
                note = "monster/sequence up to 100% pot",
            )
        }

        // 2. Color (3) or Pair of A/K/Q/J (14, 13, 12, 11): mix Raise, Chaal & SideShow up to 60-70% pot, then show.
        if (evaluation.category == 3 || (evaluation.category == 2 && pairRank in HIGH_CARD_KEEP_RANKS)) {
            val colorOrHighPairCap = computeStablePotCap(round.id, seat.id, minCap = 0.60, maxCap = 0.70)
            if (situation.potRatio >= colorOrHighPairCap) {
                return handlePotCapReached("color/high-pair ${(colorOrHighPairCap * 100).toInt()}%")
            }
            val biases =
                if (situation.sideShowOutcome == "denied") {
                    mapOf("raise" to 0.15, "chaal" to 0.20, "sideshow" to -0.35)
                } else if (targetPlayedRaiseOrChaal) {
                    mapOf("raise" to 0.10, "chaal" to 0.12, "sideshow" to 0.12)
                } else {
                    mapOf("raise" to 0.05, "chaal" to 0.15, "sideshow" to 0.10)
                }
            return chooseRandomMix(
                candidates = listOf("raise", "chaal", "sideshow"),
                biases = biases,
                note = "color/high-pair up to ${(colorOrHighPairCap * 100).toInt()}% pot",
            )
        }

        // 3. Pair of 2..10: mix Raise, Chaal & SideShow up to 50% pot, then show.
        if (evaluation.category == 2) {
            if (situation.potRatio >= LOW_PAIR_POT_CAP) {
                return handlePotCapReached("low-pair 50%")
            }
            val biases =
                if (situation.sideShowOutcome == "denied") {
                    mapOf("raise" to 0.05, "chaal" to 0.20, "sideshow" to -0.35)
                } else if (targetPlayedRaiseOrChaal) {
                    mapOf("raise" to 0.05, "chaal" to 0.15, "sideshow" to 0.15)
                } else {
                    mapOf("raise" to 0.0, "chaal" to 0.15, "sideshow" to 0.12)
                }
            return chooseRandomMix(
                candidates = listOf("raise", "chaal", "sideshow"),
                biases = biases,
                note = "low-pair up to 50% pot",
            )
        }

        // 4. High Card WITH A, K, Q, or J: random mix of Chaal, SideShow & Raise (heads-up -> show).
        if (evaluation.category == 1 && hasHighFaceOrAce) {
            if (legal.contains("show") && situation.headsUp) {
                context.chosenAction = "show"
                context.rationale = "Classic (heads-up high card): $label -> 'show'."
                return true
            }
            val biases =
                if (situation.sideShowOutcome == "denied") {
                    mapOf("chaal" to 0.20, "raise" to 0.05, "sideshow" to -0.40)
                } else {
                    mapOf("chaal" to 0.15, "sideshow" to 0.10, "raise" to 0.05)
                }
            return chooseRandomMix(
                candidates = listOf("chaal", "sideshow", "raise"),
                biases = biases,
                note = "high-card with A/K/Q/J",
            )
        }

        // 5. High Card WITHOUT A, K, Q, or J: pack multiway; heads-up -> show.
        val chosen = BotDecisionSupport.firstLegal(context, "show", "pack")
        context.chosenAction = chosen
        context.rationale =
            if (chosen == "show") {
                "Classic (heads-up): $label without A/K/Q/J -> 'show'."
            } else {
                "Classic (trap discipline): $label without A/K/Q/J -> 'pack'."
            }
        BotDecisionSupport.addScore(context, chosen, 1.0, 0.0, 1.0, context.rationale)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        val strength = computeHandStrength(evaluation)
        val acceptBias = (strength - 0.36) * 4.5 + centeredNoise(0.4)
        val acceptProb = 1.0 / (1.0 + exp(-acceptBias))
        return if (randomSource.nextDouble() < acceptProb) "sideshow_accept" else "sideshow_deny"
    }

    /** Deterministic per-(round, seat) pot cap inside [minCap, maxCap] so bot stays consistent inside a round. */
    private fun computeStablePotCap(roundId: String?, seatId: String, minCap: Double, maxCap: Double): Double {
        val seed = ((roundId ?: "").hashCode() * 31) xor seatId.hashCode()
        val frac = (abs(seed.toLong()) % 101L) / 100.0
        return minCap + (maxCap - minCap) * frac
    }

    private fun findPairRank(evaluation: EvaluatedHand, seat: SeatState): Int {
        val evalRank = evaluation.ranks.firstOrNull()
        if (evalRank != null && evalRank in 2..14) return evalRank
        val counts = seat.cards.mapNotNull { cardRankValue(it.rank) }.groupingBy { it }.eachCount()
        return counts.entries.firstOrNull { it.value >= 2 }?.key ?: 0
    }

    private fun cardRankValue(rank: String?): Int? =
        when (rank?.uppercase()) {
            "A" -> 14
            "K" -> 13
            "Q" -> 12
            "J" -> 11
            "10", "T" -> 10
            "9" -> 9
            "8" -> 8
            "7" -> 7
            "6" -> 6
            "5" -> 5
            "4" -> 4
            "3" -> 3
            "2" -> 2
            else -> null
        }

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
                if (highRank == 14) (base + 0.02 + (kickerFrac * 0.04)).coerceAtMost(0.36) else base
            }
        }.coerceIn(0.0, 1.0)
    }

    private fun extractSituation(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
    ): TableSituation {
        val activeSeats = Engine.getActiveSeats(round)
        val activeHumans = activeSeats.filter { !it.isBot && it.id != seat.id }
        // Analyze ONLY real human player(s) while any human is still active;
        // once all humans pack, treat other active bots as human players.
        val analyzedTargets =
            if (activeHumans.isNotEmpty()) {
                activeHumans
            } else {
                activeSeats.filter { it.id != seat.id }
            }
        val targetMode = if (activeHumans.isNotEmpty()) "human" else "bot-fallback"
        val analyzedIds = analyzedTargets.map { it.id }.toSet()
        val anyTargetSeen = analyzedTargets.any { it.seen }

        val maxPot = max(1, config.maxPotAmount)
        val potRatio = (context.potAmount.toDouble() / maxPot.toDouble()).coerceIn(0.0, 1.0)
        val balance = max(1, seat.balance)
        val stackPressure = (context.minCallAmount.toDouble() / balance.toDouble()).coerceIn(0.0, 1.0)
        val potOddsCost =
            (context.minCallAmount.toDouble() / max(1, context.potAmount + context.minCallAmount).toDouble()).coerceIn(0.0, 1.0)

        var raiseCount = 0
        var blindTurns = 0
        var recentTargetAction: String? = null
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
            if (!analyzedIds.contains(entry.playerId)) {
                // Ignore non-analyzed players (e.g. other bots while a real human is still active).
                continue
            }
            if (entry.actionType == "raise") raiseCount += 1
            if (entry.actionType != "see" && entry.actionType != "boot" && entry.actionType != "dealer_tip") {
                recentTargetAction = entry.actionType
            }
        }

        return TableSituation(
            activePlayers = max(2, context.activePlayerCount),
            headsUp = context.activePlayerCount <= 2,
            targetMode = targetMode,
            anyTargetSeen = anyTargetSeen,
            potRatio = potRatio,
            stackPressure = stackPressure,
            potOddsCost = potOddsCost,
            raiseCount = min(raiseCount, 6),
            blindTurns = blindTurns,
            recentTargetAction = recentTargetAction,
            lastOwnAction = lastOwnAction,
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

    private fun centeredNoise(scale: Double): Double {
        val u1 = randomSource.nextDouble().coerceIn(1e-6, 1.0 - 1e-6)
        val u2 = randomSource.nextDouble()
        val gaussian = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
        return gaussian.coerceIn(-2.5, 2.5) * scale
    }

    private data class TableSituation(
        val activePlayers: Int,
        val headsUp: Boolean,
        val targetMode: String,
        val anyTargetSeen: Boolean,
        val potRatio: Double,
        val stackPressure: Double,
        val potOddsCost: Double,
        val raiseCount: Int,
        val blindTurns: Int,
        val recentTargetAction: String?,
        val lastOwnAction: String?,
        val sideShowOutcome: String?,
    )

    companion object {
        private val HIGH_CARD_KEEP_RANKS = setOf(14, 13, 12, 11) // A, K, Q, J
        private const val LOW_PAIR_POT_CAP = 0.50
    }
}

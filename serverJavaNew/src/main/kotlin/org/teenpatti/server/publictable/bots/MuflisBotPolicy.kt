package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.bots.muflis.MuflisHandEvaluator
import org.teenpatti.server.publictable.bots.muflis.MuflisLegalActionValidator
import org.teenpatti.server.publictable.bots.muflis.MuflisOpponentAnalyzer
import org.teenpatti.server.publictable.bots.muflis.MuflisProbabilityEngine
import org.teenpatti.server.publictable.bots.muflis.MuflisRandomSelector

/**
 * Muflis (lowball) advanced dynamic anti-predictable bot policy.
 *
 * Orchestrates five separate components:
 * 1. [MuflisHandEvaluator] — Muflis lowball strength & game-state evaluation.
 * 2. [MuflisOpponentAnalyzer] — sliding 10-action window + decayed cross-round stats + verified reveals.
 * 3. [MuflisProbabilityEngine] — dynamic softmax action & side-show EV probabilities.
 * 4. [MuflisRandomSelector] — SecureRandom-backed weighted sampling & Gaussian noise.
 * 5. [MuflisLegalActionValidator] — strict rule & legality guard.
 */
internal class MuflisBotPolicy(
    private val config: GameConfig,
    randomSource: RandomSource,
) : BotVariantPolicy {
    internal val opponentAnalyzer = MuflisOpponentAnalyzer(config)
    private val randomSelector = MuflisRandomSelector(randomSource)
    private val recentBotActions = linkedMapOf<String, ArrayDeque<String>>()
    private val recentSideShowResponses = linkedMapOf<String, ArrayDeque<String>>()

    override fun supports(variantId: String): Boolean = variantId.equals("muflis", ignoreCase = true)

    /** Muflis evaluates heads-up dynamically rather than forcing show-only / never-pack. */
    override fun overridesHeadsUpRule(): Boolean = true

    override fun chooseUnseenTurn(round: RoundState, seat: SeatState, context: BotDecisionContext): Boolean {
        val actorIndex = round.seats.indexOfFirst { it.id == seat.id }.coerceAtLeast(0)
        val legal = MuflisLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Muflis (dynamic blind): no legal actions available."
            return true
        }

        opponentAnalyzer.observeRound(round, seat.id)
        val state = MuflisHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            MuflisProbabilityEngine.computeUnseenProbabilities(
                state = state,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                noise = randomSelector::centeredNoise,
            )
        val picked = MuflisLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Muflis (dynamic blind): '$picked' (blindTurns=${state.blindTurnsByBot}, raises=${state.raiseCount}, pot=${state.potAmount}, oppAgg=${"%.2f".format(opponentProfile.aggressionScore)})."
        recordScores(context, result)
        return true
    }

    override fun chooseSeenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        actorIndex: Int,
    ): Boolean {
        val legal = MuflisLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Muflis (dynamic seen): no legal actions available."
            return true
        }

        opponentAnalyzer.observeRound(round, seat.id)
        val hand = MuflisHandEvaluator.evaluate(config, seat, context)
        val state = MuflisHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            MuflisProbabilityEngine.computeSeenProbabilities(
                hand = hand,
                state = state,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                noise = randomSelector::centeredNoise,
            )
        val picked = MuflisLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = result.effectiveStrength
        context.chosenAction = picked
        context.rationale =
            "Muflis (dynamic seen): ${hand.label} (lowStr=${"%.2f".format(hand.lowballStrength)}, danger=${"%.2f".format(result.danger)}, active=${state.activePlayers}, pot=${state.potAmount}, call=${state.minCallAmount}, oppAgg=${"%.2f".format(opponentProfile.aggressionScore)}) -> '$picked'."
        recordScores(context, result)
        return true
    }

    override fun decideSideShowResponse(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        winProbability: Double,
    ): Boolean {
        val legal = context.legalActions.filter { it == "sideshow_accept" || it == "sideshow_deny" }.distinct()
        if (legal.isEmpty()) {
            return false
        }

        opponentAnalyzer.observeRound(round, seat.id)
        val hand = MuflisHandEvaluator.evaluate(config, seat, context)
        val state = MuflisHandEvaluator.captureGameState(config, round, seat, context)
        val requesterId = round.pendingSideShow?.requesterId
        val requesterProfile = opponentAnalyzer.getProfile(requesterId)
        val blendedWinProb =
            if (winProbability > 0.0) {
                (winProbability * 0.65) + (MuflisHandEvaluator.estimatePairwiseWinProbability(hand.lowballStrength, requesterProfile) * 0.35)
            } else {
                MuflisHandEvaluator.estimatePairwiseWinProbability(hand.lowballStrength, requesterProfile)
            }
        val ownResponses = recentHistory(recentSideShowResponses, seat.id)

        val result =
            MuflisProbabilityEngine.computeSideShowResponseProbabilities(
                winProbability = blendedWinProb,
                hand = hand,
                state = state,
                opponent = requesterProfile,
                legalActions = legal,
                recentResponses = ownResponses,
                noise = randomSelector::centeredNoise,
            )
        val picked = MuflisLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentSideShowResponses, seat.id, picked)

        context.winProbability = blendedWinProb
        context.sideShowWinProbability = blendedWinProb
        context.chosenAction = picked
        context.rationale =
            "Muflis (dynamic sideshow EV): '$picked' (winProb=${"%.2f".format(blendedWinProb)}, lowStr=${"%.2f".format(hand.lowballStrength)}, pot=${state.potAmount}, reqBluff=${"%.2f".format(requesterProfile.bluffEstimate)})."
        recordScores(context, result)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        val hand = MuflisHandEvaluator.fromEvaluated(evaluation)
        val acceptBias = (hand.lowballStrength - 0.50) * 5.0 + randomSelector.centeredNoise(0.55)
        val acceptProb = 1.0 / (1.0 + kotlin.math.exp(-acceptBias))
        return if (randomSelector.selectWeighted(mapOf("sideshow_accept" to acceptProb, "sideshow_deny" to (1.0 - acceptProb)), listOf("sideshow_accept", "sideshow_deny")) == "sideshow_accept") {
            "sideshow_accept"
        } else {
            "sideshow_deny"
        }
    }

    private fun recordScores(context: BotDecisionContext, result: MuflisProbabilityEngine.ProbabilityResult) {
        for ((action, utility) in result.utilities) {
            val prob = result.probabilities[action] ?: 0.0
            BotDecisionSupport.addScore(
                context,
                action,
                utility,
                0.0,
                prob,
                "Muflis dynamic weight ${"%.1f".format(prob * 100.0)}% (T=${"%.2f".format(result.temperature)}).",
            )
        }
    }

    private fun recentHistory(map: MutableMap<String, ArrayDeque<String>>, botId: String): List<String> =
        map[botId]?.toList() ?: emptyList()

    private fun recordHistory(map: MutableMap<String, ArrayDeque<String>>, botId: String, action: String) {
        val queue = map.getOrPut(botId) { ArrayDeque() }
        queue.addLast(action)
        while (queue.size > 6) {
            queue.removeFirst()
        }
    }
}

package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.bots.flipper.FlipperHandEvaluator
import org.teenpatti.server.publictable.bots.flipper.FlipperLegalActionValidator
import org.teenpatti.server.publictable.bots.flipper.FlipperOpponentAnalyzer
import org.teenpatti.server.publictable.bots.flipper.FlipperProbabilityEngine
import org.teenpatti.server.publictable.bots.flipper.FlipperRandomSelector
import kotlin.math.exp

/**
 * Flipper advanced dynamic anti-predictable bot policy.
 *
 * Orchestrates five separate components:
 * 1. [FlipperHandEvaluator] — evaluates 3 normal cards + private Blue Flipper card via [Engine.evaluateFlipperHand].
 * 2. [FlipperOpponentAnalyzer] — sliding 10-action window + decayed cross-round stats + verified reveals.
 * 3. [FlipperProbabilityEngine] — dynamic softmax action & side-show EV probabilities (no fixed cutoffs).
 * 4. [FlipperRandomSelector] — SecureRandom-backed weighted sampling & Gaussian noise.
 * 5. [FlipperLegalActionValidator] — strict rule & legality guard.
 */
internal class FlipperBotPolicy(
    private val config: GameConfig,
    randomSource: RandomSource,
) : BotVariantPolicy {
    internal val opponentAnalyzer = FlipperOpponentAnalyzer(config)
    private val randomSelector = FlipperRandomSelector(randomSource)
    private val recentBotActions = linkedMapOf<String, ArrayDeque<String>>()
    private val recentSideShowResponses = linkedMapOf<String, ArrayDeque<String>>()

    override fun supports(variantId: String): Boolean = variantId.equals("flipper", ignoreCase = true)

    /** Flipper evaluates heads-up dynamically rather than forcing show-only / never-pack. */
    override fun overridesHeadsUpRule(): Boolean = true

    override fun chooseUnseenTurn(round: RoundState, seat: SeatState, context: BotDecisionContext): Boolean {
        val actorIndex = round.seats.indexOfFirst { it.id == seat.id }.coerceAtLeast(0)
        val legal = FlipperLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Flipper (dynamic blind): no legal actions available."
            return true
        }

        opponentAnalyzer.observeRound(round, seat.id)
        val state = FlipperHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            FlipperProbabilityEngine.computeUnseenProbabilities(
                state = state,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                noise = randomSelector::centeredNoise,
            )
        val picked = FlipperLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Flipper (dynamic blind): '$picked' (blindTurns=${state.blindTurnsByBot}, raises=${state.raiseCount}, pot=${state.potAmount}, oppAgg=${"%.2f".format(opponentProfile.aggressionScore)})."
        recordScores(context, result)
        return true
    }

    override fun chooseSeenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        actorIndex: Int,
    ): Boolean {
        val legal = FlipperLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Flipper (dynamic seen): no legal actions available."
            return true
        }

        opponentAnalyzer.observeRound(round, seat.id)
        val hand = FlipperHandEvaluator.evaluate(config, seat)
        val state = FlipperHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            FlipperProbabilityEngine.computeSeenProbabilities(
                hand = hand,
                state = state,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                noise = randomSelector::centeredNoise,
            )
        val picked = FlipperLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = result.effectiveStrength
        context.chosenAction = picked
        context.rationale =
            "Flipper (dynamic seen): ${hand.label} (flipperActive=${hand.flipperActivated}, delta=${"%.2f".format(hand.upgradeDelta)}, str=${"%.2f".format(hand.effectiveStrength)}, danger=${"%.2f".format(result.danger)}, active=${state.activePlayers}, pot=${state.potAmount}, call=${state.minCallAmount}) -> '$picked'."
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
        val hand = FlipperHandEvaluator.evaluate(config, seat)
        val state = FlipperHandEvaluator.captureGameState(config, round, seat, context)
        val requesterId = round.pendingSideShow?.requesterId
        val requesterProfile = opponentAnalyzer.getProfile(requesterId)
        val estimated = FlipperHandEvaluator.estimatePairwiseWinProbability(hand.effectiveStrength, requesterProfile)
        val blendedWinProb = if (winProbability > 0.0) (winProbability * 0.65) + (estimated * 0.35) else estimated
        val ownResponses = recentHistory(recentSideShowResponses, seat.id)

        val result =
            FlipperProbabilityEngine.computeSideShowResponseProbabilities(
                winProbability = blendedWinProb,
                hand = hand,
                state = state,
                opponent = requesterProfile,
                legalActions = legal,
                recentResponses = ownResponses,
                noise = randomSelector::centeredNoise,
            )
        val picked = FlipperLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentSideShowResponses, seat.id, picked)

        context.winProbability = blendedWinProb
        context.sideShowWinProbability = blendedWinProb
        context.chosenAction = picked
        context.rationale =
            "Flipper (dynamic sideshow EV): '$picked' (winProb=${"%.2f".format(blendedWinProb)}, flipperActive=${hand.flipperActivated}, str=${"%.2f".format(hand.effectiveStrength)}, pot=${state.potAmount}, reqBluff=${"%.2f".format(requesterProfile.bluffEstimate)})."
        recordScores(context, result)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        val hand = FlipperHandEvaluator.fromEvaluated(evaluation)
        val acceptBias = (hand.effectiveStrength - 0.44) * 4.8 + randomSelector.centeredNoise(0.5)
        val acceptProb = 1.0 / (1.0 + exp(-acceptBias))
        return randomSelector.selectWeighted(
            mapOf("sideshow_accept" to acceptProb, "sideshow_deny" to (1.0 - acceptProb)),
            listOf("sideshow_accept", "sideshow_deny"),
        )
    }

    private fun recordScores(context: BotDecisionContext, result: FlipperProbabilityEngine.ProbabilityResult) {
        for ((action, utility) in result.utilities) {
            val prob = result.probabilities[action] ?: 0.0
            BotDecisionSupport.addScore(
                context,
                action,
                utility,
                0.0,
                prob,
                "Flipper dynamic weight ${"%.1f".format(prob * 100.0)}% (T=${"%.2f".format(result.temperature)}).",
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

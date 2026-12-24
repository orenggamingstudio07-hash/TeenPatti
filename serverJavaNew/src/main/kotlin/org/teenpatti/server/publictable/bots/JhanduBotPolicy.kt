package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.bots.jhandu.JhanduHandEvaluator
import org.teenpatti.server.publictable.bots.jhandu.JhanduJokerAnalyzer
import org.teenpatti.server.publictable.bots.jhandu.JhanduLegalActionValidator
import org.teenpatti.server.publictable.bots.jhandu.JhanduOpponentAnalyzer
import org.teenpatti.server.publictable.bots.jhandu.JhanduProbabilityEngine
import org.teenpatti.server.publictable.bots.jhandu.JhanduRandomSelector
import kotlin.math.exp

/**
 * Jhandu advanced dynamic anti-predictable bot policy.
 *
 * Orchestrates six separate components:
 * 1. [JhanduJokerAnalyzer] — analyzes only legitimately revealed shared Joker ranks & field inflation.
 * 2. [JhanduHandEvaluator] — evaluates 3 cards dynamically with revealed shared Jokers & live game state.
 * 3. [JhanduOpponentAnalyzer] — sliding 10-action window + decayed cross-round stats + verified reveals.
 * 4. [JhanduProbabilityEngine] — dynamic softmax probabilities across blind/see/chaal/raise/sideshow/show/pack.
 * 5. [JhanduRandomSelector] — SecureRandom-backed weighted sampling & Gaussian noise.
 * 6. [JhanduLegalActionValidator] — strict rule & legality guard respecting Jhandu show/sideshow locks.
 */
internal class JhanduBotPolicy(
    private val config: GameConfig,
    randomSource: RandomSource,
) : BotVariantPolicy {
    internal val opponentAnalyzer = JhanduOpponentAnalyzer(config)
    private val randomSelector = JhanduRandomSelector(randomSource)
    private val recentBotActions = linkedMapOf<String, ArrayDeque<String>>()
    private val recentSideShowResponses = linkedMapOf<String, ArrayDeque<String>>()

    override fun supports(variantId: String): Boolean = variantId.equals("jhandu", ignoreCase = true)

    /** Jhandu evaluates heads-up dynamically rather than forcing show-only / never-pack. */
    override fun overridesHeadsUpRule(): Boolean = true

    override fun chooseUnseenTurn(round: RoundState, seat: SeatState, context: BotDecisionContext): Boolean {
        val actorIndex = round.seats.indexOfFirst { it.id == seat.id }.coerceAtLeast(0)
        val legal = JhanduLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Jhandu (dynamic blind): no legal actions available."
            return true
        }

        val jokerState = JhanduJokerAnalyzer.analyze(config, round, seat, context.visibleState.knownUnavailableCardIds)
        opponentAnalyzer.observeRound(round, seat.id, jokerState.revealedRanks)
        val state = JhanduHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            JhanduProbabilityEngine.computeUnseenProbabilities(
                state = state,
                jokerState = jokerState,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                noise = randomSelector::centeredNoise,
            )
        val picked = JhanduLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = 0.0
        context.chosenAction = picked
        context.rationale =
            "Jhandu (dynamic blind): '$picked' (jokers=${jokerState.revealedCount}/${jokerState.totalSharedSlots}, blindTurns=${state.blindTurnsByBot}, raises=${state.raiseCount}, pot=${state.potAmount}, oppAgg=${"%.2f".format(opponentProfile.aggressionScore)})."
        recordScores(context, result)
        return true
    }

    override fun chooseSeenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        actorIndex: Int,
    ): Boolean {
        val legal = JhanduLegalActionValidator.filterLegalTurnActions(round, seat, actorIndex, context.legalActions)
        if (legal.isEmpty()) {
            context.chosenAction = "pack"
            context.rationale = "Jhandu (dynamic seen): no legal actions available."
            return true
        }

        val jokerState = JhanduJokerAnalyzer.analyze(config, round, seat, context.visibleState.knownUnavailableCardIds)
        opponentAnalyzer.observeRound(round, seat.id, jokerState.revealedRanks)
        val hand = JhanduHandEvaluator.evaluate(config, round, seat, jokerState, context.visibleState.knownUnavailableCardIds)
        val state = JhanduHandEvaluator.captureGameState(config, round, seat, context)
        val opponentIds = Engine.getActiveSeats(round).filter { it.id != seat.id }.map { it.id }
        val opponentProfile = opponentAnalyzer.getAggregateProfile(opponentIds)
        val ownRecent = recentHistory(recentBotActions, seat.id)

        val result =
            JhanduProbabilityEngine.computeSeenProbabilities(
                hand = hand,
                state = state,
                opponent = opponentProfile,
                legalActions = legal,
                recentOwnActions = ownRecent,
                autoAcceptSideshow = config.variant.autoAcceptSideshow,
                noise = randomSelector::centeredNoise,
            )
        val picked = JhanduLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentBotActions, seat.id, picked)

        context.winProbability = result.effectiveStrength
        context.chosenAction = picked
        context.rationale =
            "Jhandu (dynamic seen): ${hand.label} (jokers=${jokerState.revealedCount}, raw=${"%.2f".format(hand.rawStrength)}, adj=${"%.2f".format(hand.adjustedStrength)}, delta=${"%.2f".format(hand.jokerUpgradeDelta)}, danger=${"%.2f".format(result.danger)}, active=${state.activePlayers}, pot=${state.potAmount}, call=${state.minCallAmount}) -> '$picked'."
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
        if (config.variant.autoAcceptSideshow || legal.size == 1) {
            val forced = if (legal.contains("sideshow_accept")) "sideshow_accept" else legal.first()
            context.chosenAction = forced
            context.winProbability = winProbability
            context.sideShowWinProbability = winProbability
            context.rationale = "Jhandu variant rule: side show is auto-accepted."
            return true
        }

        val jokerState = JhanduJokerAnalyzer.analyze(config, round, seat, context.visibleState.knownUnavailableCardIds)
        opponentAnalyzer.observeRound(round, seat.id, jokerState.revealedRanks)
        val hand = JhanduHandEvaluator.evaluate(config, round, seat, jokerState, context.visibleState.knownUnavailableCardIds)
        val state = JhanduHandEvaluator.captureGameState(config, round, seat, context)
        val requesterId = round.pendingSideShow?.requesterId
        val requesterProfile = opponentAnalyzer.getProfile(requesterId)
        val estimated = JhanduHandEvaluator.estimatePairwiseWinProbability(hand.adjustedStrength, requesterProfile)
        val blendedWinProb = if (winProbability > 0.0) (winProbability * 0.65) + (estimated * 0.35) else estimated
        val ownResponses = recentHistory(recentSideShowResponses, seat.id)

        val result =
            JhanduProbabilityEngine.computeSideShowResponseProbabilities(
                winProbability = blendedWinProb,
                hand = hand,
                state = state,
                opponent = requesterProfile,
                legalActions = legal,
                recentResponses = ownResponses,
                noise = randomSelector::centeredNoise,
            )
        val picked = JhanduLegalActionValidator.ensureLegal(randomSelector.selectWeighted(result.probabilities, legal), legal)
        recordHistory(recentSideShowResponses, seat.id, picked)

        context.winProbability = blendedWinProb
        context.sideShowWinProbability = blendedWinProb
        context.chosenAction = picked
        context.rationale =
            "Jhandu (dynamic sideshow EV): '$picked' (winProb=${"%.2f".format(blendedWinProb)}, adj=${"%.2f".format(hand.adjustedStrength)}, pot=${state.potAmount})."
        recordScores(context, result)
        return true
    }

    override fun sideShowTimeoutAction(evaluation: EvaluatedHand): String {
        if (config.variant.autoAcceptSideshow) {
            return "sideshow_accept"
        }
        val hand = JhanduHandEvaluator.fromEvaluated(evaluation)
        val acceptBias = (hand.adjustedStrength - 0.44) * 4.8 + randomSelector.centeredNoise(0.5)
        val acceptProb = 1.0 / (1.0 + exp(-acceptBias))
        return randomSelector.selectWeighted(
            mapOf("sideshow_accept" to acceptProb, "sideshow_deny" to (1.0 - acceptProb)),
            listOf("sideshow_accept", "sideshow_deny"),
        )
    }

    private fun recordScores(context: BotDecisionContext, result: JhanduProbabilityEngine.ProbabilityResult) {
        for ((action, utility) in result.utilities) {
            val prob = result.probabilities[action] ?: 0.0
            BotDecisionSupport.addScore(
                context,
                action,
                utility,
                0.0,
                prob,
                "Jhandu dynamic weight ${"%.1f".format(prob * 100.0)}% (T=${"%.2f".format(result.temperature)}).",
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

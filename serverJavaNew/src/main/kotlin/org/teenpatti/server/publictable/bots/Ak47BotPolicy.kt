package org.teenpatti.server.publictable.bots

import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext

/**
 * AK47 seen-hand policy:
 * - Color / Pair / High Card → show heads-up when legal, otherwise pack
 * - Trail → mix of chaal and raise for natural play
 * - Pure Sequence → mix of chaal, raise, and side show (when legal)
 * - Sequence → chaal only
 *
 * Unseen: always see on first available turn.
 */
internal class Ak47BotPolicy(
    private val config: GameConfig,
    private val randomSource: RandomSource,
) : BotVariantPolicy {
    override fun supports(variantId: String): Boolean = variantId.equals("ak47", ignoreCase = true)

    override fun chooseUnseenTurn(round: RoundState, seat: SeatState, context: BotDecisionContext): Boolean {
        if (!context.legalActions.contains("see")) {
            return false
        }
        context.chosenAction = "see"
        context.rationale = "AK47: the bot always sees cards on its first available turn."
        BotDecisionSupport.addScore(context, "see", 3.0, 0.0, 0.0, context.rationale)
        return true
    }

    override fun chooseSeenTurn(
        round: RoundState,
        seat: SeatState,
        context: BotDecisionContext,
        actorIndex: Int,
    ): Boolean {
        val evaluation = BotDecisionSupport.evaluateOwnSeenHand(config, seat, context.visibleState)
        context.winProbability = 0.0
        val label = evaluation.label.ifBlank { "category-${evaluation.category}" }
        val canSideShow = context.legalActions.contains("sideshow")

        BotDecisionSupport.addScore(context, "pack", 0.0, 0.0, 0.0, "AK47 pack option.")
        BotDecisionSupport.addScore(context, "chaal", 0.0, 0.0, 0.0, "AK47 chaal option.")
        BotDecisionSupport.addScore(context, "raise", 0.0, 0.0, 0.0, "AK47 raise option.")
        BotDecisionSupport.addScore(context, "sideshow", 0.0, 0.0, 0.0, "AK47 sideshow option.")
        BotDecisionSupport.addScore(context, "show", 0.0, 0.0, 0.0, "AK47 show option.")

        when (evaluation.category) {
            6 -> {
                val roll = randomSource.nextDouble()
                context.chosenAction =
                    if (roll < 0.55) {
                        BotDecisionSupport.firstLegal(context, "chaal", "raise", "pack")
                    } else {
                        BotDecisionSupport.firstLegal(context, "raise", "chaal", "pack")
                    }
                context.rationale =
                    when (context.chosenAction) {
                        "raise" -> "AK47: $label mixes in a raise after seeing cards."
                        "chaal" -> "AK47: $label plays chaal to keep the betting natural."
                        else -> "AK47: $label used the strongest legal continue."
                    }
            }

            5 -> {
                val roll = randomSource.nextDouble()
                context.chosenAction =
                    if (canSideShow) {
                        when {
                            roll < 0.40 -> BotDecisionSupport.firstLegal(context, "chaal", "raise", "pack")
                            roll < 0.70 -> BotDecisionSupport.firstLegal(context, "sideshow", "chaal", "raise", "pack")
                            else -> BotDecisionSupport.firstLegal(context, "raise", "chaal", "pack")
                        }
                    } else {
                        if (roll < 0.55) {
                            BotDecisionSupport.firstLegal(context, "chaal", "raise", "pack")
                        } else {
                            BotDecisionSupport.firstLegal(context, "raise", "chaal", "pack")
                        }
                    }
                context.rationale =
                    when (context.chosenAction) {
                        "sideshow" -> "AK47: $label requests a side show."
                        "raise" -> "AK47: $label mixes in a raise after seeing cards."
                        "chaal" -> "AK47: $label plays chaal to keep the betting natural."
                        else -> "AK47: $label used the strongest legal continue."
                    }
            }

            4 -> {
                context.chosenAction = BotDecisionSupport.firstLegal(context, "chaal", "pack")
                context.rationale =
                    if (context.chosenAction == "chaal") {
                        "AK47: Sequence plays chaal only after seeing cards."
                    } else {
                        "AK47: Sequence wanted chaal, so the bot used the strongest legal continue."
                    }
            }

            3, 2, 1 -> {
                context.chosenAction = BotDecisionSupport.firstLegal(context, "show", "pack")
                context.rationale =
                    if (context.chosenAction == "show") {
                        "AK47: $label is weak, but heads-up show is available so the bot shows down."
                    } else {
                        "AK47: $label is too weak to continue, so the bot packs."
                    }
            }

            else -> {
                context.chosenAction = BotDecisionSupport.firstLegal(context, "chaal", "pack")
                context.rationale = "AK47: unrecognized seen hand category, so the bot used the cheapest continue."
            }
        }
        return true
    }
}

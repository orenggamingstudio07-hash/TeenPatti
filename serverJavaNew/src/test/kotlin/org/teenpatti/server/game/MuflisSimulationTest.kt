package org.teenpatti.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.teenpatti.server.common.AppRandomSource
import org.teenpatti.server.game.ActionLogEntry
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.LastAction
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.game.SideShowRequest
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.BotVisibleState
import org.teenpatti.server.publictable.bots.MuflisBotPolicy
import org.teenpatti.server.publictable.bots.muflis.MuflisHandEvaluator
import kotlin.math.max

/**
 * Validates the dynamic anti-predictable Muflis bot across 100,000 simulated hands
 * (20,000 hands against each of 5 opponent archetypes: aggressive, passive, defensive, random, adaptive).
 */
internal class MuflisSimulationTest {
    private enum class OpponentStyle { AGGRESSIVE, PASSIVE, DEFENSIVE, RANDOM, ADAPTIVE }

    @Test
    fun simulates100kMuflisHandsAcrossFiveOpponentArchetypes() {
        val config = testGameConfig("muflis").apply {
            bootAmount = 100
            minStake = 100
            maxStake = 10_000
            maxPotAmount = 10_000
        }
        val rng = AppRandomSource()
        val handsPerArchetype = 20_000
        val totalHands = handsPerArchetype * OpponentStyle.entries.size

        val actionCountsByBand = mutableMapOf<String, MutableMap<String, Int>>()
        val overallActions = mutableMapOf<String, Int>()
        var blindTurns = 0
        var blindToSee = 0
        var blindToBlind = 0
        var blindToRaise = 0
        var blindToPack = 0
        var ssAccept = 0
        var ssDeny = 0
        var repeated3Streaks = 0
        var illegalActions = 0
        var totalDecisionCount = 0L
        var totalLatencyNanos = 0L
        val winByStyle = mutableMapOf<OpponentStyle, Int>()
        val lossByStyle = mutableMapOf<OpponentStyle, Int>()
        val deckTemplate = Engine.createDeck()
        val recentBotSeq = ArrayDeque<String>()

        for (style in OpponentStyle.entries) {
            val policy = MuflisBotPolicy(config, rng)
            var styleWins = 0
            var styleLosses = 0

            repeat(handsPerArchetype) { handIdx ->
                val deck = deckTemplate.toMutableList()
                // Fast Fisher-Yates shuffle
                for (i in deck.lastIndex downTo 1) {
                    val j = rng.nextInt(i + 1)
                    val tmp = deck[i]
                    deck[i] = deck[j]
                    deck[j] = tmp
                }

                val isMultiway = handIdx % 3 != 0
                val bot = SeatState().apply {
                    id = "bot-1"
                    isBot = true
                    active = true
                    balance = 50_000
                    totalContributed = config.bootAmount
                    cards = mutableListOf(deck[0], deck[1], deck[2])
                }
                val opp1 = SeatState().apply {
                    id = "opp-1"
                    isBot = false
                    active = true
                    balance = 50_000
                    totalContributed = config.bootAmount
                    cards = mutableListOf(deck[3], deck[4], deck[5])
                }
                val seats = mutableListOf(bot, opp1)
                if (isMultiway) {
                    seats.add(
                        SeatState().apply {
                            id = "opp-2"
                            isBot = false
                            active = true
                            balance = 50_000
                            totalContributed = config.bootAmount
                            cards = mutableListOf(deck[6], deck[7], deck[8])
                        },
                    )
                }

                val round = RoundState().apply {
                    id = "sim-${style.name}-$handIdx"
                    status = "active"
                    bootAmount = config.bootAmount
                    currentStake = config.bootAmount
                    potAmount = config.bootAmount * seats.size
                    this.seats = seats
                }

                var handEnded = false
                var botWon = false
                var turns = 0

                while (!handEnded && turns < 6) {
                    turns += 1
                    // Opponents act first with their archetype
                    for (opp in seats.filter { !it.isBot && it.active && !it.packed }) {
                        val oppAction = chooseOpponentAction(style, opp, round, config, rng, handIdx)
                        if (oppAction == "see") {
                            opp.seen = true
                            appendLog(round, opp.id, "see", 0)
                        } else if (oppAction == "pack") {
                            opp.packed = true
                            appendLog(round, opp.id, "pack", 0)
                        } else if (oppAction == "raise") {
                            val amt = Engine.getPlayerRaiseStake(round, opp, config)
                            opp.totalContributed += amt
                            round.potAmount += amt
                            round.currentStake = if (opp.seen) amt / 2 else amt
                            appendLog(round, opp.id, "raise", amt)
                        } else if (oppAction == "sideshow" && bot.seen && Engine.getActiveSeats(round).size >= 3) {
                            val req = SideShowRequest().apply {
                                requesterId = opp.id
                                targetId = bot.id
                                status = "pending"
                            }
                            round.pendingSideShow = req
                            val ssCtx = buildContext(round, bot, config, listOf("sideshow_accept", "sideshow_deny"))
                            val t0 = System.nanoTime()
                            policy.decideSideShowResponse(round, bot, ssCtx, 0.0)
                            totalLatencyNanos += (System.nanoTime() - t0)
                            totalDecisionCount += 1
                            if (ssCtx.chosenAction == "sideshow_accept") {
                                ssAccept += 1
                                appendLog(round, bot.id, "sideshow-accepted", 0)
                                val cmp = Engine.compareSeatHands(bot, opp, round, config)
                                if (cmp >= 0) {
                                    opp.packed = true
                                } else {
                                    bot.packed = true
                                    handEnded = true
                                    botWon = false
                                }
                            } else {
                                ssDeny += 1
                                appendLog(round, bot.id, "sideshow-denied", 0)
                            }
                            round.pendingSideShow = null
                        } else {
                            val amt = Engine.getPlayerMinimumStake(round, opp, config)
                            opp.totalContributed += amt
                            round.potAmount += amt
                            appendLog(round, opp.id, if (opp.seen) "chaal" else "blind", amt)
                        }
                    }

                    val activeNow = Engine.getActiveSeats(round)
                    if (handEnded || activeNow.size <= 1) {
                        if (!handEnded && activeNow.size == 1) {
                            botWon = activeNow.first().id == bot.id
                            handEnded = true
                        }
                        break
                    }

                    // Bot acts
                    val legal = legalActionsFor(round, bot, 0, config)
                    val ctx = buildContext(round, bot, config, legal)
                    val t0 = System.nanoTime()
                    if (!bot.seen) {
                        policy.chooseUnseenTurn(round, bot, ctx)
                    } else {
                        policy.chooseSeenTurn(round, bot, ctx, 0)
                    }
                    totalLatencyNanos += (System.nanoTime() - t0)
                    totalDecisionCount += 1

                    val action = ctx.chosenAction
                    if (!legal.contains(action)) {
                        illegalActions += 1
                    }
                    overallActions[action] = (overallActions[action] ?: 0) + 1

                    if (!bot.seen) {
                        blindTurns += 1
                        when (action) {
                            "see" -> {
                                blindToSee += 1
                                bot.seen = true
                            }
                            "blind" -> blindToBlind += 1
                            "raise" -> blindToRaise += 1
                            "pack" -> blindToPack += 1
                        }
                    } else {
                        val band = MuflisHandEvaluator.fromEvaluated(Engine.evaluateSeatHand(bot, round, config)).strengthBand
                        val bandMap = actionCountsByBand.getOrPut(band) { mutableMapOf() }
                        bandMap[action] = (bandMap[action] ?: 0) + 1
                    }

                    recentBotSeq.addLast(action)
                    while (recentBotSeq.size > 3) recentBotSeq.removeFirst()
                    if (recentBotSeq.size == 3 && recentBotSeq.all { it == action }) {
                        repeated3Streaks += 1
                    }

                    when (action) {
                        "see" -> {
                            bot.seen = true
                            appendLog(round, bot.id, "see", 0)
                        }
                        "pack" -> {
                            bot.packed = true
                            bot.lastAction = LastAction("pack", 0, null)
                            appendLog(round, bot.id, "pack", 0)
                            handEnded = true
                            botWon = false
                        }
                        "raise" -> {
                            val amt = Engine.getPlayerRaiseStake(round, bot, config)
                            bot.totalContributed += amt
                            round.potAmount += amt
                            round.currentStake = if (bot.seen) amt / 2 else amt
                            appendLog(round, bot.id, "raise", amt)
                        }
                        "show" -> {
                            val winner = Engine.resolveWinner(activeNow, round, config)
                            botWon = winner.id == bot.id
                            appendLog(round, bot.id, "show", Engine.getPlayerMinimumStake(round, bot, config))
                            handEnded = true
                        }
                        "sideshow" -> {
                            val target = Engine.getPreviousActiveSeat(round, 0)
                            appendLog(round, bot.id, "sideshow-requested", Engine.getPlayerMinimumStake(round, bot, config))
                            if (target != null && rng.nextDouble() < 0.5) {
                                val cmp = Engine.compareSeatHands(bot, target, round, config)
                                if (cmp >= 0) {
                                    target.packed = true
                                } else {
                                    bot.packed = true
                                    handEnded = true
                                    botWon = false
                                }
                            }
                        }
                        else -> {
                            val amt = Engine.getPlayerMinimumStake(round, bot, config)
                            bot.totalContributed += amt
                            round.potAmount += amt
                            appendLog(round, bot.id, if (bot.seen) "chaal" else "blind", amt)
                        }
                    }

                    if (round.potAmount >= config.maxPotAmount && !handEnded) {
                        val remaining = Engine.getActiveSeats(round)
                        botWon = remaining.size == 1 && remaining.first().id == bot.id ||
                            (remaining.size >= 2 && Engine.resolveWinner(remaining, round, config).id == bot.id)
                        handEnded = true
                    }
                }

                if (!handEnded) {
                    val remaining = Engine.getActiveSeats(round)
                    botWon = remaining.any { it.id == bot.id } &&
                        (remaining.size == 1 || Engine.resolveWinner(remaining, round, config).id == bot.id)
                }

                if (botWon) styleWins += 1 else styleLosses += 1
            }

            winByStyle[style] = styleWins
            lossByStyle[style] = styleLosses
        }

        val avgLatencyMicros = (totalLatencyNanos.toDouble() / max(1L, totalDecisionCount)) / 1_000.0
        val totalSs = ssAccept + ssDeny
        val ssAcceptPct = if (totalSs > 0) ssAccept * 100.0 / totalSs else 0.0
        val repeatRatePct = repeated3Streaks * 100.0 / max(1L, totalDecisionCount)

        println("=== MUFLIS 100,000-HAND SIMULATION REPORT ===")
        println("Hands simulated: $totalHands | Decisions: $totalDecisionCount | Illegal: $illegalActions")
        println("Avg decision latency: ${"%.2f".format(avgLatencyMicros)} us")
        println("Overall actions: $overallActions")
        println("Blind transitions (total=$blindTurns): see=$blindToSee, blind=$blindToBlind, raise=$blindToRaise, pack=$blindToPack")
        println("Sideshow responses: accept=$ssAccept (${"%.1f".format(ssAcceptPct)}%), deny=$ssDeny (${"%.1f".format(100.0 - ssAcceptPct)}%)")
        println("3-in-a-row repeat rate: ${"%.2f".format(repeatRatePct)}%")
        println("By hand strength band:")
        actionCountsByBand.forEach { (band, counts) -> println("  $band -> $counts") }
        println("Win rates by opponent archetype:")
        OpponentStyle.entries.forEach { style ->
            val w = winByStyle[style] ?: 0
            val l = lossByStyle[style] ?: 0
            println("  $style -> $w wins / $l losses (${"%.1f".format(w * 100.0 / handsPerArchetype)}%)")
        }

        assertEquals(0, illegalActions, "Bot must never select an illegal action")
        assertTrue(blindToSee > 0 && blindToBlind > 0, "Blind-to-seen transition must be dynamic")
        assertTrue(ssAccept > 0 && ssDeny > 0, "Sideshow responses must be dynamic (both accept and deny)")
        actionCountsByBand.values.forEach { bandCounts ->
            assertTrue(bandCounts.size >= 3, "Each hand strength band must vary across at least 3 actions: $bandCounts")
        }
        assertTrue(avgLatencyMicros < 500.0, "Decision latency should stay sub-millisecond, got $avgLatencyMicros us")
    }

    private fun chooseOpponentAction(
        style: OpponentStyle,
        opp: SeatState,
        round: RoundState,
        config: org.teenpatti.server.config.GameConfig,
        rng: AppRandomSource,
        handIdx: Int,
    ): String {
        if (!opp.seen && rng.nextDouble() < 0.45) return "see"
        val roll = rng.nextDouble()
        val effectiveStyle =
            if (style == OpponentStyle.ADAPTIVE) {
                when ((handIdx / 200) % 3) {
                    0 -> OpponentStyle.AGGRESSIVE
                    1 -> OpponentStyle.DEFENSIVE
                    else -> OpponentStyle.PASSIVE
                }
            } else {
                style
            }
        return when (effectiveStyle) {
            OpponentStyle.AGGRESSIVE -> when {
                roll < 0.42 && Engine.getPlayerRaiseStake(round, opp, config) <= config.maxStake -> "raise"
                roll < 0.56 -> "sideshow"
                roll < 0.66 -> "pack"
                else -> "chaal"
            }
            OpponentStyle.PASSIVE -> when {
                roll < 0.06 -> "raise"
                roll < 0.22 -> "pack"
                roll < 0.34 -> "sideshow"
                else -> "chaal"
            }
            OpponentStyle.DEFENSIVE -> when {
                roll < 0.08 -> "raise"
                roll < 0.48 -> "pack"
                roll < 0.62 -> "sideshow"
                else -> "chaal"
            }
            OpponentStyle.RANDOM, OpponentStyle.ADAPTIVE -> when {
                roll < 0.22 -> "raise"
                roll < 0.44 -> "pack"
                roll < 0.60 -> "sideshow"
                else -> "chaal"
            }
        }
    }

    private fun legalActionsFor(
        round: RoundState,
        seat: SeatState,
        actorIndex: Int,
        config: org.teenpatti.server.config.GameConfig,
    ): List<String> {
        val legal = mutableListOf<String>()
        if (!seat.seen) {
            legal.add("see")
            legal.add("blind")
        } else {
            legal.add("chaal")
        }
        val raiseStake = Engine.getPlayerRaiseStake(round, seat, config)
        if (raiseStake <= config.maxStake * config.blindSeenMultiplier) {
            legal.add("raise")
        }
        legal.add("pack")
        if (seat.seen && Engine.canRequestSideshow(round, seat, actorIndex)) {
            legal.add("sideshow")
        }
        val active = Engine.getActiveSeats(round)
        if (seat.seen && active.size == 2 && active.all { it.seen }) {
            legal.add("show")
        }
        return legal
    }

    private fun buildContext(
        round: RoundState,
        seat: SeatState,
        config: org.teenpatti.server.config.GameConfig,
        legal: List<String>,
    ): BotDecisionContext =
        BotDecisionContext().apply {
            playerId = seat.id
            activePlayerCount = Engine.getActiveSeats(round).size
            potAmount = round.potAmount
            currentStake = round.currentStake
            minCallAmount = Engine.getPlayerMinimumStake(round, seat, config)
            raiseAmount = Engine.getPlayerRaiseStake(round, seat, config)
            legalActions = legal.toMutableList()
            visibleState = BotVisibleState().apply {
                seenOwnCards = seat.seen
                if (seat.seen) {
                    knownSelfCards = seat.cards.toMutableList()
                    knownUnavailableCardIds = seat.cards.map { it.id }.toMutableList()
                }
            }
        }

    private fun appendLog(round: RoundState, playerId: String, actionType: String, amount: Int) {
        round.actionLog.add(
            ActionLogEntry().apply {
                id = "${round.actionLog.size + 1}"
                this.roundId = round.id
                this.playerId = playerId
                this.actionType = actionType
                this.amount = amount
            },
        )
    }
}

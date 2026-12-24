package org.teenpatti.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.ActionLogEntry
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.LastAction
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.RoundVariantState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.game.SideShowResult
import org.teenpatti.server.game.SideShowSeatReveal
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.BotVisibleState
import org.teenpatti.server.publictable.bots.JhanduBotPolicy
import org.teenpatti.server.publictable.bots.jhandu.JhanduHandEvaluator
import org.teenpatti.server.publictable.bots.jhandu.JhanduJokerAnalyzer
import java.util.Random
import kotlin.math.ln
import kotlin.math.max

/**
 * Controlled fair benchmark for JhanduBotPolicy:
 * - 100,000 hands per opponent archetype (500,000 hands total!)
 * - Identical paired card deals & shared jokers across all archetypes
 * - Rotating player positions & turn order each hand
 * - Multiple random seeds & player counts (2, 3, 4)
 * - Progressive shared Joker reveal states (0 -> 1 -> 2 -> 3 across cycles)
 * - Equal starting bankrolls (50,000), exact split-pot ties, auto-accepted sideshows
 */
internal class JhanduControlledBenchmarkTest {
    private enum class Archetype { AGGRESSIVE, PASSIVE, DEFENSIVE, RANDOM, ADAPTIVE }

    private class SeededRandom(seed: Long) : RandomSource {
        private val rng = Random(seed)
        override fun nextDouble(): Double = rng.nextDouble()
        override fun nextInt(bound: Int): Int = rng.nextInt(bound)
    }

    private data class Metrics(
        var hands: Int = 0,
        var winCredits: Double = 0.0,
        var showdowns: Int = 0,
        var showdownWinCredits: Double = 0.0,
        var totalPot: Long = 0,
        var totalInvested: Long = 0,
        var totalNetChips: Long = 0,
        var decisions: Long = 0,
        var totalLatencyNs: Long = 0,
        var illegal: Int = 0,
        var repeatStreaks: Long = 0,
        var repeatWindows: Long = 0,
        val actions: MutableMap<String, Int> = mutableMapOf(),
        val byPlayerCountHands: MutableMap<Int, Int> = mutableMapOf(),
        val byPlayerCountWins: MutableMap<Int, Double> = mutableMapOf(),
    )

    @Test
    fun runJhandu500kControlledFairBenchmark() {
        val config = testGameConfig("jhandu").apply {
            bootAmount = 100
            minStake = 100
            maxStake = 10_000
            maxPotAmount = 10_000
            variant.sharedJokerMode = "progressive_three"
            variant.autoAcceptSideshow = true
            variant.showRequiresAllSeen = true
        }
        val seeds = listOf(101L, 202L, 303L, 404L, 505L)
        val playerCounts = listOf(2, 3, 4)
        // 5 seeds * 3 player counts * 6,667 = 100,005 hands/archetype = 500,025 hands total!
        val handsPerSeedPerCount = 6_667
        val deckTemplate = Engine.createDeck()

        println("=== JHANDU 500,000-HAND CONTROLLED FAIR BENCHMARK (100k per archetype) ===")
        val combinedBands = mutableMapOf<String, MutableMap<String, Int>>()
        val blindByJokerCount = mutableMapOf<Int, MutableMap<String, Int>>()
        var totalDecisions = 0L
        var totalLatencyNs = 0L
        var totalRepeatStreaks = 0L
        var totalRepeatWindows = 0L
        var totalIllegal = 0

        for (arch in Archetype.entries) {
            val metrics = Metrics()
            for (seed in seeds) {
                val dealRng = Random(seed)
                for (playerCount in playerCounts) {
                    val botRng = SeededRandom(seed * 31L + playerCount)
                    val policy = JhanduBotPolicy(config, botRng)
                    val oppRng = SeededRandom(seed * 97L + playerCount)

                    repeat(handsPerSeedPerCount) { handIdx ->
                        val deck = deckTemplate.toMutableList()
                        for (i in deck.lastIndex downTo 1) {
                            val j = dealRng.nextInt(i + 1)
                            val tmp = deck[i]
                            deck[i] = deck[j]
                            deck[j] = tmp
                        }

                        val botSeatIdx = handIdx % playerCount
                        val seats = mutableListOf<SeatState>()
                        for (s in 0 until playerCount) {
                            val cardBase = s * 3
                            seats.add(
                                SeatState().apply {
                                    id = if (s == botSeatIdx) "bot-1" else "opp-$s"
                                    isBot = s == botSeatIdx
                                    active = true
                                    balance = 50_000
                                    totalContributed = config.bootAmount
                                    cards = mutableListOf(deck[cardBase], deck[cardBase + 1], deck[cardBase + 2])
                                },
                            )
                        }
                        val jokerBase = playerCount * 3
                        val sharedJokers = mutableListOf(deck[jokerBase], deck[jokerBase + 1], deck[jokerBase + 2])
                        val bot = seats[botSeatIdx]
                        val round = RoundState().apply {
                            id = "jhandu-bench-${arch.name}-$seed-$playerCount-$handIdx"
                            status = "active"
                            bootAmount = config.bootAmount
                            currentStake = config.bootAmount
                            potAmount = config.bootAmount * seats.size
                            this.seats = seats
                            variantState = RoundVariantState().apply {
                                sharedJokerCards = sharedJokers
                                revealedSharedJokerCount = 0
                                wildcardRanks = mutableListOf()
                                cycleNumber = 1
                                showUnlocked = false
                                forceBlindActive = false
                            }
                        }

                        var turnIdx = (handIdx / playerCount) % playerCount
                        var turns = 0
                        var ended = false
                        var wentToShowdown = false
                        var winCredit = 0.0
                        var potPaidToBot = 0.0
                        val botActionsThisHand = mutableListOf<String>()

                        while (!ended && turns < playerCount * 6) {
                            // Progressive shared Joker reveal across betting cycles (0 -> 1 -> 2 -> 3)
                            val cycle = (turns / playerCount) + 1
                            val vs = round.variantState!!
                            vs.cycleNumber = cycle
                            val revealCount = (cycle - 1).coerceIn(0, 3)
                            if (revealCount > vs.revealedSharedJokerCount) {
                                vs.revealedSharedJokerCount = revealCount
                                vs.wildcardRanks = sharedJokers.take(revealCount).mapNotNull { it.rank }.distinct().toMutableList()
                            }
                            vs.showUnlocked = cycle >= 3

                            turns += 1
                            val active = Engine.getActiveSeats(round)
                            if (active.size <= 1) {
                                ended = true
                                if (active.firstOrNull()?.id == bot.id) {
                                    winCredit = 1.0
                                    potPaidToBot = round.potAmount.toDouble()
                                }
                                break
                            }
                            val actor = seats[turnIdx % playerCount]
                            turnIdx += 1
                            if (!actor.active || actor.packed) continue
                            val actorIndex = seats.indexOf(actor)
                            val legal = legalActionsFor(round, actor, actorIndex, config)

                            val action =
                                if (actor.isBot) {
                                    val ctx = buildContext(round, actor, config, legal)
                                    val t0 = System.nanoTime()
                                    if (!actor.seen) {
                                        policy.chooseUnseenTurn(round, actor, ctx)
                                        val jMap = blindByJokerCount.getOrPut(vs.revealedSharedJokerCount) { mutableMapOf() }
                                        jMap[ctx.chosenAction] = (jMap[ctx.chosenAction] ?: 0) + 1
                                    } else {
                                        policy.chooseSeenTurn(round, actor, ctx, actorIndex)
                                    }
                                    metrics.totalLatencyNs += (System.nanoTime() - t0)
                                    metrics.decisions += 1
                                    if (!legal.contains(ctx.chosenAction)) metrics.illegal += 1
                                    metrics.actions[ctx.chosenAction] = (metrics.actions[ctx.chosenAction] ?: 0) + 1
                                    if (actor.seen) {
                                        val jState = JhanduJokerAnalyzer.analyze(config, round, actor)
                                        val eval = Engine.evaluateHand(actor.cards, config, emptySet(), jState.revealedRanks)
                                        val band = strengthBand(eval.category)
                                        val cbm = combinedBands.getOrPut(band) { mutableMapOf() }
                                        cbm[ctx.chosenAction] = (cbm[ctx.chosenAction] ?: 0) + 1
                                    }
                                    botActionsThisHand.add(ctx.chosenAction)
                                    if (botActionsThisHand.size >= 3) {
                                        val n = botActionsThisHand.size
                                        metrics.repeatWindows += 1
                                        if (botActionsThisHand[n - 1] == botActionsThisHand[n - 2] &&
                                            botActionsThisHand[n - 2] == botActionsThisHand[n - 3]
                                        ) {
                                            metrics.repeatStreaks += 1
                                        }
                                    }
                                    ctx.chosenAction
                                } else {
                                    chooseRealisticOpponentAction(arch, actor, round, config, oppRng, handIdx, legal)
                                }

                            when (action) {
                                "see" -> {
                                    actor.seen = true
                                    appendLog(round, actor.id, "see", 0)
                                }
                                "pack" -> {
                                    actor.packed = true
                                    actor.lastAction = LastAction("pack", 0, null)
                                    appendLog(round, actor.id, "pack", 0)
                                }
                                "raise" -> {
                                    val amt = Engine.getPlayerRaiseStake(round, actor, config)
                                    actor.balance -= amt
                                    actor.totalContributed += amt
                                    round.potAmount += amt
                                    round.currentStake = if (actor.seen) amt / 2 else amt
                                    appendLog(round, actor.id, "raise", amt)
                                }
                                "show" -> {
                                    val amt = Engine.getPlayerMinimumStake(round, actor, config)
                                    actor.balance -= amt
                                    actor.totalContributed += amt
                                    round.potAmount += amt
                                    appendLog(round, actor.id, "show", amt)
                                    ended = true
                                    wentToShowdown = true
                                }
                                "sideshow" -> {
                                    val amt = Engine.getPlayerMinimumStake(round, actor, config)
                                    actor.balance -= amt
                                    actor.totalContributed += amt
                                    round.potAmount += amt
                                    appendLog(round, actor.id, "sideshow-requested", amt)
                                    val target = Engine.getPreviousActiveSeat(round, actorIndex)
                                    if (target != null && target.seen) {
                                        // Jhandu auto-accepts sideshow requests
                                        appendLog(round, target.id, "sideshow-accepted", 0)
                                        val cmp = Engine.compareSeatHands(actor, target, round, config)
                                        val winner = if (cmp > 0) actor else if (cmp < 0) target else if (dealRng.nextBoolean()) actor else target
                                        val loser = if (winner.id == actor.id) target else actor
                                        loser.packed = true
                                        round.recentSideShowResult =
                                            SideShowResult().apply {
                                                requesterId = actor.id
                                                targetId = target.id
                                                winnerId = winner.id
                                                loserId = loser.id
                                                status = "accepted"
                                                visibleToPlayerIds = mutableListOf(actor.id, target.id)
                                                reveals =
                                                    mutableListOf(
                                                        SideShowSeatReveal().apply {
                                                            playerId = actor.id
                                                            cards = actor.cards.toMutableList()
                                                        },
                                                        SideShowSeatReveal().apply {
                                                            playerId = target.id
                                                            cards = target.cards.toMutableList()
                                                        },
                                                    )
                                            }
                                    }
                                }
                                else -> {
                                    val amt = Engine.getPlayerMinimumStake(round, actor, config)
                                    actor.balance -= amt
                                    actor.totalContributed += amt
                                    round.potAmount += amt
                                    appendLog(round, actor.id, if (actor.seen) "chaal" else "blind", amt)
                                }
                            }

                            if (round.potAmount >= config.maxPotAmount && !ended) {
                                ended = true
                                wentToShowdown = Engine.getActiveSeats(round).size >= 2
                            }
                        }

                        val remaining = Engine.getActiveSeats(round)
                        if (remaining.size == 1) {
                            if (remaining.first().id == bot.id) {
                                winCredit = 1.0
                                potPaidToBot = round.potAmount.toDouble()
                            }
                        } else if (remaining.size >= 2) {
                            wentToShowdown = true
                            val winners = findTiedWinners(remaining, round, config)
                            if (winners.any { it.id == bot.id }) {
                                winCredit = 1.0 / winners.size.toDouble()
                                potPaidToBot = round.potAmount.toDouble() / winners.size.toDouble()
                            }
                        }

                        metrics.hands += 1
                        metrics.winCredits += winCredit
                        metrics.byPlayerCountHands[playerCount] = (metrics.byPlayerCountHands[playerCount] ?: 0) + 1
                        metrics.byPlayerCountWins[playerCount] = (metrics.byPlayerCountWins[playerCount] ?: 0.0) + winCredit
                        if (wentToShowdown && !bot.packed) {
                            metrics.showdowns += 1
                            metrics.showdownWinCredits += winCredit
                        }
                        metrics.totalPot += round.potAmount.toLong()
                        metrics.totalInvested += bot.totalContributed.toLong()
                        metrics.totalNetChips += (potPaidToBot - bot.totalContributed).toLong()
                    }
                }
            }

            totalDecisions += metrics.decisions
            totalLatencyNs += metrics.totalLatencyNs
            totalRepeatStreaks += metrics.repeatStreaks
            totalRepeatWindows += metrics.repeatWindows
            totalIllegal += metrics.illegal

            val h = metrics.hands.toDouble()
            val winPct = metrics.winCredits * 100.0 / h
            val sdPct = if (metrics.showdowns > 0) metrics.showdownWinCredits * 100.0 / metrics.showdowns else 0.0
            val avgPot = metrics.totalPot / h
            val avgInv = metrics.totalInvested / h
            val avgNet = metrics.totalNetChips / h
            val d = max(1L, metrics.decisions).toDouble()
            val packPct = (metrics.actions["pack"] ?: 0) * 100.0 / d
            val raisePct = (metrics.actions["raise"] ?: 0) * 100.0 / d
            val chaalPct = (metrics.actions["chaal"] ?: 0) * 100.0 / d
            val showPct = (metrics.actions["show"] ?: 0) * 100.0 / d
            val ssPct = (metrics.actions["sideshow"] ?: 0) * 100.0 / d
            val p2 = (metrics.byPlayerCountWins[2] ?: 0.0) * 100.0 / max(1, metrics.byPlayerCountHands[2] ?: 1)
            val p3 = (metrics.byPlayerCountWins[3] ?: 0.0) * 100.0 / max(1, metrics.byPlayerCountHands[3] ?: 1)
            val p4 = (metrics.byPlayerCountWins[4] ?: 0.0) * 100.0 / max(1, metrics.byPlayerCountHands[4] ?: 1)

            println(
                String.format(
                    "%-10s | n=%6d | win=%5.1f%% | sdWin=%5.1f%% | avgPot=%6.0f | avgInv=%5.0f | net/hand=%+6.0f | pack=%4.1f%% raise=%4.1f%% chaal=%4.1f%% show=%4.1f%% ss=%4.1f%% | 2p/3p/4p=%4.1f/%4.1f/%4.1f%% | illegal=%d",
                    arch.name, metrics.hands, winPct, sdPct, avgPot, avgInv, avgNet, packPct, raisePct, chaalPct, showPct, ssPct, p2, p3, p4, metrics.illegal,
                ),
            )
            assertEquals(0, metrics.illegal)
        }

        val avgLatUs = if (totalDecisions > 0) totalLatencyNs.toDouble() / totalDecisions.toDouble() / 1_000.0 else 0.0
        val repeatRate = if (totalRepeatWindows > 0) totalRepeatStreaks * 100.0 / totalRepeatWindows else 0.0
        println(String.format("Decisions: %d | Illegal: %d | Avg latency: %.2f us | 3-in-a-row repeat rate: %.2f%%", totalDecisions, totalIllegal, avgLatUs, repeatRate))
        println("Blind/See transitions by revealed shared Joker count:")
        for (j in 0..3) {
            println("  jokers=$j -> ${blindByJokerCount[j] ?: emptyMap<String, Int>()}")
        }
        println("By hand strength band (seen) + entropy (predictability):")
        for (band in listOf("high_card", "pair", "strong_made", "monster_made")) {
            val dist = combinedBands[band] ?: emptyMap()
            val entropy = normalizedEntropy(dist)
            println(String.format("  %-12s -> entropy=%.2f | %s", band, entropy, dist))
            assertTrue(dist.size >= 3, "Expected at least 3 distinct actions for band $band, got $dist")
        }
        assertTrue(repeatRate < 5.0, "Expected low 3-in-a-row repeat rate, got $repeatRate%")
    }

    private fun normalizedEntropy(dist: Map<String, Int>): Double {
        val total = dist.values.sum().toDouble()
        if (total <= 0.0 || dist.size <= 1) return 0.0
        val h = -dist.values.filter { it > 0 }.sumOf { c ->
            val p = c / total
            p * ln(p)
        }
        return h / ln(dist.size.toDouble())
    }

    private fun findTiedWinners(active: List<SeatState>, round: RoundState, config: GameConfig): List<SeatState> {
        val evals = active.map { Engine.evaluateSeatHand(it, round, config) }
        var best = evals.first()
        for (e in evals.drop(1)) {
            if (Engine.compareEvaluations(e, best, config) > 0) best = e
        }
        return active.filterIndexed { idx, _ -> Engine.compareEvaluations(evals[idx], best, config) == 0 }
    }

    private fun strengthBand(category: Int): String =
        when (category) {
            6, 5 -> "monster_made"
            4, 3 -> "strong_made"
            2 -> "pair"
            else -> "high_card"
        }

    private fun chooseRealisticOpponentAction(
        arch: Archetype,
        opp: SeatState,
        round: RoundState,
        config: GameConfig,
        rng: SeededRandom,
        handIdx: Int,
        legal: List<String>,
    ): String {
        val style =
            if (arch == Archetype.ADAPTIVE) {
                when ((handIdx / 200) % 3) {
                    0 -> Archetype.AGGRESSIVE
                    1 -> Archetype.DEFENSIVE
                    else -> Archetype.PASSIVE
                }
            } else {
                arch
            }
        val roll = rng.nextDouble()
        if (!opp.seen) {
            return when (style) {
                Archetype.AGGRESSIVE -> when {
                    roll < 0.35 && legal.contains("raise") -> "raise"
                    roll < 0.65 && legal.contains("see") -> "see"
                    else -> if (legal.contains("blind")) "blind" else legal.first()
                }
                Archetype.PASSIVE -> if (roll < 0.40 && legal.contains("see")) "see" else if (legal.contains("blind")) "blind" else legal.first()
                Archetype.DEFENSIVE -> if (roll < 0.65 && legal.contains("see")) "see" else if (legal.contains("blind")) "blind" else legal.first()
                else -> if (roll < 0.50 && legal.contains("see")) "see" else if (legal.contains("blind")) "blind" else legal.first()
            }
        }
        val jState = JhanduJokerAnalyzer.analyze(config, round, opp)
        val strength = JhanduHandEvaluator.evaluate(config, round, opp, jState).adjustedStrength
        val facesRaise = round.actionLog.lastOrNull { it.playerId != "system" && it.playerId != opp.id }?.actionType == "raise"

        return when (style) {
            Archetype.AGGRESSIVE -> when {
                strength >= 0.45 && legal.contains("raise") && roll < 0.60 -> "raise"
                strength < 0.35 && legal.contains("raise") && roll < 0.32 -> "raise"
                strength < 0.16 && facesRaise && legal.contains("pack") && roll < 0.35 -> "pack"
                legal.contains("show") && roll < 0.25 -> "show"
                legal.contains("sideshow") && roll < 0.20 -> "sideshow"
                else -> if (legal.contains("chaal")) "chaal" else legal.first()
            }
            Archetype.PASSIVE -> when {
                strength >= 0.80 && legal.contains("raise") && roll < 0.30 -> "raise"
                strength < 0.20 && facesRaise && legal.contains("pack") && roll < 0.35 -> "pack"
                legal.contains("show") && roll < 0.35 -> "show"
                legal.contains("sideshow") && roll < 0.18 -> "sideshow"
                else -> if (legal.contains("chaal")) "chaal" else legal.first()
            }
            Archetype.DEFENSIVE -> when {
                strength < 0.30 && legal.contains("pack") && roll < (if (facesRaise) 0.72 else 0.42) -> "pack"
                strength >= 0.72 && legal.contains("raise") && roll < 0.42 -> "raise"
                legal.contains("show") && roll < 0.40 -> "show"
                legal.contains("sideshow") && strength in 0.32..0.55 && roll < 0.32 -> "sideshow"
                else -> if (legal.contains("chaal")) "chaal" else legal.first()
            }
            Archetype.RANDOM, Archetype.ADAPTIVE -> legal[rng.nextInt(legal.size)]
        }
    }

    private fun legalActionsFor(round: RoundState, seat: SeatState, actorIndex: Int, config: GameConfig): List<String> {
        val legal = mutableListOf<String>()
        if (!seat.seen) {
            legal.add("see")
            legal.add("blind")
        } else {
            legal.add("chaal")
        }
        val raiseStake = Engine.getPlayerRaiseStake(round, seat, config)
        if (raiseStake <= config.maxStake * config.blindSeenMultiplier && seat.balance >= raiseStake) legal.add("raise")
        legal.add("pack")
        val showUnlocked = round.variantState?.showUnlocked != false
        if (seat.seen && showUnlocked && Engine.canRequestSideshow(round, seat, actorIndex)) legal.add("sideshow")
        val active = Engine.getActiveSeats(round)
        if (seat.seen && showUnlocked && active.size == 2 && active.all { it.seen }) legal.add("show")
        return legal
    }

    private fun buildContext(round: RoundState, seat: SeatState, config: GameConfig, legal: List<String>): BotDecisionContext =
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
                wildcardRanks = (round.variantState?.wildcardRanks ?: emptyList()).toMutableList()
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

package org.teenpatti.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.ActionLogEntry
import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.LastAction
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState
import org.teenpatti.server.publictable.BotDecisionContext
import org.teenpatti.server.publictable.BotVisibleState
import org.teenpatti.server.publictable.bots.ClassicBotPolicy
import java.util.Random
import kotlin.math.max

/**
 * Controlled, fair 150,000-hand benchmark for ClassicBotPolicy (with production heads-up rule):
 * 1. Identical paired card deals across all archetypes.
 * 2. Rotating player positions & turn order each hand.
 * 3. Multiple random seeds (5 seeds).
 * 4. Multiple player counts (2, 3, and 4 players).
 * 5. Equal starting bankrolls (50,000) & betting conditions.
 * 6. Exact tie-splitting (no seat-0 tie bias).
 */
internal class ClassicControlledBenchmarkTest {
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
        var ssAccept: Int = 0,
        var ssDeny: Int = 0,
        val actions: MutableMap<String, Int> = mutableMapOf(),
        val byPlayerCountHands: MutableMap<Int, Int> = mutableMapOf(),
        val byPlayerCountWins: MutableMap<Int, Double> = mutableMapOf(),
        val byBand: MutableMap<String, MutableMap<String, Int>> = mutableMapOf(),
    )

    @Test
    fun runClassicControlledFairBenchmark() {
        val config = testGameConfig("classic").apply {
            bootAmount = 100
            minStake = 100
            maxStake = 10_000
            maxPotAmount = 10_000
        }
        val seeds = listOf(101L, 202L, 303L, 404L, 505L)
        val playerCounts = listOf(2, 3, 4)
        val handsPerSeedPerCount = 2_000 // 5 * 3 * 2,000 = 30,000 hands/archetype = 150,000 hands total
        val deckTemplate = Engine.createDeck()

        println("=== CLASSIC CONTROLLED FAIR BENCHMARK (150,000 hands total) ===")
        val combinedBands = mutableMapOf<String, MutableMap<String, Int>>()
        var totalDecisions = 0L
        var totalLatencyNs = 0L
        var totalRepeatStreaks = 0L
        var totalRepeatWindows = 0L
        var totalSsAccept = 0
        var totalSsDeny = 0

        for (arch in Archetype.entries) {
            val metrics = Metrics()
            for (seed in seeds) {
                val dealRng = Random(seed)
                for (playerCount in playerCounts) {
                    val botRng = SeededRandom(seed * 31L + playerCount)
                    val policy = ClassicBotPolicy(config, botRng)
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
                        val bot = seats[botSeatIdx]
                        val round = RoundState().apply {
                            id = "classic-bench-${arch.name}-$seed-$playerCount-$handIdx"
                            status = "active"
                            bootAmount = config.bootAmount
                            currentStake = config.bootAmount
                            potAmount = config.bootAmount * seats.size
                            this.seats = seats
                        }

                        var turnIdx = (handIdx / playerCount) % playerCount
                        var turns = 0
                        var ended = false
                        var wentToShowdown = false
                        var winCredit = 0.0
                        var potPaidToBot = 0.0
                        val botActionsThisHand = mutableListOf<String>()

                        while (!ended && turns < playerCount * 6) {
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
                                    } else {
                                        policy.chooseSeenTurn(round, actor, ctx, actorIndex)
                                    }
                                    applyProductionHeadsUpRule(ctx, actor.seen)
                                    metrics.totalLatencyNs += (System.nanoTime() - t0)
                                    metrics.decisions += 1
                                    if (!legal.contains(ctx.chosenAction)) metrics.illegal += 1
                                    metrics.actions[ctx.chosenAction] = (metrics.actions[ctx.chosenAction] ?: 0) + 1
                                    if (actor.seen) {
                                        val eval = Engine.evaluateSeatHand(actor, round, config)
                                        val band = strengthBand(eval)
                                        val bm = metrics.byBand.getOrPut(band) { mutableMapOf() }
                                        bm[ctx.chosenAction] = (bm[ctx.chosenAction] ?: 0) + 1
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
                                        val accepted =
                                            if (target.isBot) {
                                                val eval = Engine.evaluateSeatHand(target, round, config)
                                                val resp = policy.sideShowTimeoutAction(eval)
                                                if (resp == "sideshow_accept") {
                                                    metrics.ssAccept += 1
                                                    true
                                                } else {
                                                    metrics.ssDeny += 1
                                                    false
                                                }
                                            } else {
                                                opponentAcceptsSideShow(arch, target, round, config, oppRng)
                                            }
                                        if (accepted) {
                                            appendLog(round, target.id, "sideshow-accepted", 0)
                                            val cmp = Engine.compareSeatHands(actor, target, round, config)
                                            if (cmp > 0) target.packed = true
                                            else if (cmp < 0) actor.packed = true
                                            else {
                                                if (dealRng.nextBoolean()) target.packed = true else actor.packed = true
                                            }
                                        } else {
                                            appendLog(round, target.id, "sideshow-denied", 0)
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
            totalSsAccept += metrics.ssAccept
            totalSsDeny += metrics.ssDeny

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
                    "%-10s | win=%5.1f%% | sdWin=%5.1f%% | avgPot=%6.0f | avgInv=%5.0f | net/hand=%+6.0f | pack=%4.1f%% raise=%4.1f%% chaal=%4.1f%% show=%4.1f%% ss=%4.1f%% | 2p/3p/4p=%4.1f/%4.1f/%4.1f%% | illegal=%d",
                    arch.name, winPct, sdPct, avgPot, avgInv, avgNet, packPct, raisePct, chaalPct, showPct, ssPct, p2, p3, p4, metrics.illegal,
                ),
            )
            assertEquals(0, metrics.illegal)
        }

        val avgLatUs = if (totalDecisions > 0) totalLatencyNs.toDouble() / totalDecisions.toDouble() / 1_000.0 else 0.0
        val repeatRate = if (totalRepeatWindows > 0) totalRepeatStreaks * 100.0 / totalRepeatWindows else 0.0
        val ssTotal = max(1, totalSsAccept + totalSsDeny)
        println(String.format("Decisions: %d | Avg latency: %.2f us | 3-in-a-row repeat rate: %.2f%%", totalDecisions, avgLatUs, repeatRate))
        println(String.format("Sideshow responses: accept=%d (%.1f%%), deny=%d (%.1f%%)", totalSsAccept, totalSsAccept * 100.0 / ssTotal, totalSsDeny, totalSsDeny * 100.0 / ssTotal))
        println("By hand strength band (seen):")
        for (band in listOf("high_card", "pair", "strong_made", "monster_made")) {
            println("  $band -> ${combinedBands[band] ?: emptyMap<String, Int>()}")
        }
    }

    /** Matches PublicBotDecisionEngine.enforceHeadsUpNoPackShowRule for Classic. */
    private fun applyProductionHeadsUpRule(context: BotDecisionContext, seatSeen: Boolean) {
        if (context.activePlayerCount != 2) return
        if (seatSeen && context.legalActions.contains("show")) {
            context.chosenAction = "show"
        } else if (context.chosenAction == "pack") {
            val candidates = if (seatSeen) listOf("chaal", "raise") else listOf("blind", "see")
            val fallback = candidates.firstOrNull { context.legalActions.contains(it) }
            if (fallback != null) context.chosenAction = fallback
        }
    }

    private fun findTiedWinners(active: List<SeatState>, round: RoundState, config: GameConfig): List<SeatState> {
        val evals = active.map { Engine.evaluateSeatHand(it, round, config) }
        var best = evals.first()
        for (e in evals.drop(1)) {
            if (Engine.compareEvaluations(e, best, config) > 0) best = e
        }
        return active.filterIndexed { idx, _ -> Engine.compareEvaluations(evals[idx], best, config) == 0 }
    }

    private fun classicStrength(eval: EvaluatedHand): Double {
        val highRank = (eval.ranks.firstOrNull() ?: 8).coerceIn(2, 14)
        val secondRank = (eval.ranks.getOrNull(1) ?: 7).coerceIn(2, 14)
        val rankFrac = ((highRank - 2) / 12.0).coerceIn(0.0, 1.0)
        val kickerFrac = ((secondRank - 2) / 12.0).coerceIn(0.0, 1.0)
        return when (eval.category) {
            6 -> 0.90 + (rankFrac * 0.10)
            5 -> 0.80 + (rankFrac * 0.10)
            4 -> 0.68 + (rankFrac * 0.11)
            3 -> 0.58 + (rankFrac * 0.09) + (kickerFrac * 0.02)
            2 -> 0.38 + (rankFrac * 0.17) + (kickerFrac * 0.03)
            else -> {
                val base = 0.05 + (rankFrac * 0.20) + (kickerFrac * 0.06)
                if (highRank == 14) (base + 0.02 + (kickerFrac * 0.04)).coerceAtMost(0.36) else base
            }
        }.coerceIn(0.0, 1.0)
    }

    private fun strengthBand(eval: EvaluatedHand): String =
        when (eval.category) {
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
        val strength = classicStrength(Engine.evaluateSeatHand(opp, round, config))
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

    private fun opponentAcceptsSideShow(
        arch: Archetype,
        opp: SeatState,
        round: RoundState,
        config: GameConfig,
        rng: SeededRandom,
    ): Boolean {
        val str = classicStrength(Engine.evaluateSeatHand(opp, round, config))
        return when (arch) {
            Archetype.AGGRESSIVE -> str >= 0.30 || rng.nextDouble() < 0.45
            Archetype.PASSIVE -> str >= 0.40 || rng.nextDouble() < 0.30
            Archetype.DEFENSIVE -> str >= 0.50
            else -> rng.nextDouble() < 0.50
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
        if (seat.seen && raiseStake <= config.maxStake * config.blindSeenMultiplier && seat.balance >= raiseStake) legal.add("raise")
        legal.add("pack")
        if (seat.seen && Engine.canRequestSideshow(round, seat, actorIndex)) legal.add("sideshow")
        val active = Engine.getActiveSeats(round)
        if (seat.seen && active.size == 2 && active.all { it.seen }) legal.add("show")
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

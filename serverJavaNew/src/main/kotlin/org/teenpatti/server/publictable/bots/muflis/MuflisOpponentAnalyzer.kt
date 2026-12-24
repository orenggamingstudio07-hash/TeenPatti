package org.teenpatti.server.publictable.bots.muflis

import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.ActionLogEntry
import org.teenpatti.server.game.EvaluatedHand
import org.teenpatti.server.game.RoundState
import kotlin.math.abs
import kotlin.math.min

/**
 * Bayesian-smoothed public behaviour profile for a single opponent.
 * Strictly derived from publicly visible table actions & revealed hands — never peeks at hidden cards.
 */
internal data class MuflisOpponentProfile(
    val playerId: String,
    val totalObservations: Int,
    /** 0.0 (no data) .. 1.0 (high confidence). Prevents over-reacting to small samples. */
    val confidence: Double,
    val chaalRate: Double,
    val raiseRate: Double,
    val packRate: Double,
    val showRate: Double,
    val sideshowRate: Double,
    val blindRate: Double,
    val seenRate: Double,
    val sideshowAcceptRate: Double,
    val pressureFoldRate: Double,
    val largePotPackRate: Double,
    /** Verified revealed bluff rate (raises with weak Muflis hand). */
    val bluffEstimate: Double,
    val aggressionScore: Double,
    val passivityScore: Double,
    val defensivenessScore: Double,
    val unpredictabilityScore: Double,
    val tightnessScore: Double,
    /** Magnitude of recent style shift relative to older history [0.0, 1.0]. */
    val behaviourShift: Double,
) {
    companion object {
        fun neutral(playerId: String = "unknown"): MuflisOpponentProfile =
            MuflisOpponentProfile(
                playerId = playerId,
                totalObservations = 0,
                confidence = 0.0,
                chaalRate = 0.40,
                raiseRate = 0.16,
                packRate = 0.24,
                showRate = 0.10,
                sideshowRate = 0.10,
                blindRate = 0.20,
                seenRate = 0.80,
                sideshowAcceptRate = 0.50,
                pressureFoldRate = 0.35,
                largePotPackRate = 0.30,
                bluffEstimate = 0.15,
                aggressionScore = 0.50,
                passivityScore = 0.50,
                defensivenessScore = 0.50,
                unpredictabilityScore = 0.50,
                tightnessScore = 0.50,
                behaviourShift = 0.0,
            )
    }
}

/**
 * Tracks each opponent's last 10 actions plus exponentially weighted cross-round history
 * and verified revealed showdown/side-show outcomes.
 */
internal class MuflisOpponentAnalyzer(
    private val config: GameConfig,
) {
    private val windowSize = 10
    private val priorStrength = 6.0
    private val decayFactor = 0.96
    private val trackers = linkedMapOf<String, PlayerTracker>()
    private val processedActionKeys = linkedSetOf<String>()
    private val processedReveals = linkedSetOf<String>()

    @Synchronized
    fun observeRound(round: RoundState, botId: String) {
        val roundId = round.id.ifBlank { "round" }
        var runningPot = round.bootAmount * round.seats.size
        var prevActionType: String? = null
        val raisedThisRound = linkedSetOf<String>()

        for ((index, entry) in round.actionLog.withIndex()) {
            val actionKey = "$roundId:${entry.id.ifBlank { index.toString() }}:${entry.playerId}:${entry.actionType}"
            val isRaise = entry.actionType == "raise"
            val isLargePot =
                runningPot >= maxOf(config.bootAmount * 6, config.maxPotAmount / 4)
            val facingRaise = prevActionType == "raise"

            if (entry.playerId != "system" && entry.playerId != botId) {
                if (isRaise) {
                    raisedThisRound.add(entry.playerId)
                }
                if (processedActionKeys.add(actionKey)) {
                    recordAction(entry, isLargePot, facingRaise)
                }
            }
            if (entry.amount > 0 && entry.actionType != "dealer_tip" && entry.actionType != "boot") {
                runningPot += entry.amount
            }
            if (entry.playerId != "system" && entry.actionType != "see") {
                prevActionType = entry.actionType
            }
        }

        // Learn bluff/value tendencies ONLY from legitimately revealed side-show results visible to the bot.
        val ss = round.recentSideShowResult
        if (ss != null && ss.visibleToPlayerIds.contains(botId)) {
            ss.reveals.forEach { reveal ->
                if (reveal.playerId == botId || reveal.cards.isEmpty()) return@forEach
                val key = "$roundId:ss:${ss.resolvedAt ?: ""}:${reveal.playerId}"
                if (processedReveals.add(key)) {
                    val eval =
                        org.teenpatti.server.game.Engine.evaluateHand(
                            reveal.cards,
                            config,
                            emptySet(),
                            round.variantState?.wildcardRanks?.toSet() ?: emptySet(),
                        )
                    recordRevealedHand(reveal.playerId, eval, raisedThisRound.contains(reveal.playerId))
                }
            }
        }

        // Trim dedupe sets on very long-running tables so memory stays bounded.
        if (processedActionKeys.size > 4_000) {
            val toDrop = processedActionKeys.take(2_000)
            processedActionKeys.removeAll(toDrop.toSet())
        }
        if (processedReveals.size > 1_000) {
            val toDrop = processedReveals.take(500)
            processedReveals.removeAll(toDrop.toSet())
        }
    }

    @Synchronized
    fun recordRevealedHand(playerId: String, evaluated: EvaluatedHand, raisedInRound: Boolean) {
        val tracker = trackers.getOrPut(playerId) { PlayerTracker() }
        val strength = MuflisHandEvaluator.computeLowballStrength(evaluated)
        if (raisedInRound) {
            tracker.revealedRaiseCount += 1.0
            if (strength < 0.42) {
                tracker.revealedBluffCount += 1.0
            } else if (strength >= 0.72) {
                tracker.revealedValueRaiseCount += 1.0
            }
        }
    }

    @Synchronized
    fun getProfile(playerId: String?): MuflisOpponentProfile {
        if (playerId.isNullOrBlank()) {
            return MuflisOpponentProfile.neutral()
        }
        val tracker = trackers[playerId] ?: return MuflisOpponentProfile.neutral(playerId)
        val n = tracker.totalActions
        val confidence = (n / (n + priorStrength)).coerceIn(0.0, 1.0)
        val recent = tracker.recentWindow
        val recentWeight = 0.60
        val histWeight = 0.40

        fun blendedRate(action: String, histCount: Double, prior: Double): Double {
            val histDenom = tracker.weightedTotal.coerceAtLeast(1e-6)
            val histRate = (histCount + prior * priorStrength) / (histDenom + priorStrength)
            val recentRate =
                if (recent.isEmpty()) {
                    prior
                } else {
                    (recent.count { it == action }.toDouble() + prior * 2.0) / (recent.size + 2.0)
                }
            return (recentRate * recentWeight + histRate * histWeight).coerceIn(0.0, 1.0)
        }

        val chaalRate = blendedRate("chaal", tracker.chaal, 0.40)
        val raiseRate = blendedRate("raise", tracker.raise, 0.16)
        val packRate = blendedRate("pack", tracker.pack, 0.24)
        val showRate = blendedRate("show", tracker.show, 0.10)
        val sideshowRate = blendedRate("sideshow-requested", tracker.sideshow, 0.10)

        val blindSeenTotal = (tracker.blind + tracker.seen).coerceAtLeast(1e-6)
        val blindRate = ((tracker.blind + 0.20 * priorStrength) / (blindSeenTotal + priorStrength)).coerceIn(0.0, 1.0)
        val seenRate = (1.0 - blindRate).coerceIn(0.0, 1.0)

        val ssTotal = tracker.sideshowAccept + tracker.sideshowDeny
        val ssAcceptRate = ((tracker.sideshowAccept + 0.50 * 3.0) / (ssTotal + 3.0)).coerceIn(0.0, 1.0)

        val pressureFoldRate =
            ((tracker.pressurePacks + 0.35 * 3.0) / (tracker.pressureSpots + 3.0)).coerceIn(0.0, 1.0)
        val largePotPackRate =
            ((tracker.largePotPacks + 0.30 * 3.0) / (tracker.largePotSpots + 3.0)).coerceIn(0.0, 1.0)

        val bluffEstimate =
            ((tracker.revealedBluffCount + 0.15 * 3.0) / (tracker.revealedRaiseCount + 3.0)).coerceIn(0.0, 1.0)

        val aggression = (raiseRate * 2.4 + sideshowRate * 0.9 + (1.0 - packRate) * 0.25).coerceIn(0.0, 1.0)
        val passivity = (chaalRate * 1.1 + blindRate * 0.35 - raiseRate * 0.8).coerceIn(0.0, 1.0)
        val defensiveness = (packRate * 1.4 + pressureFoldRate * 0.6 + largePotPackRate * 0.4).coerceIn(0.0, 1.0)
        val tightness = ((packRate * 0.55) + (pressureFoldRate * 0.45) - (bluffEstimate * 0.25)).coerceIn(0.0, 1.0)

        // Behaviour shift: compares recent 5-action raise/pack mix against older historical rates.
        val shift =
            if (recent.size >= 4 && tracker.weightedTotal >= 4.0) {
                val rRaise = recent.takeLast(5).count { it == "raise" } / min(5, recent.size).toDouble()
                val rPack = recent.takeLast(5).count { it == "pack" } / min(5, recent.size).toDouble()
                val hRaise = tracker.raise / tracker.weightedTotal.coerceAtLeast(1e-6)
                val hPack = tracker.pack / tracker.weightedTotal.coerceAtLeast(1e-6)
                ((abs(rRaise - hRaise) + abs(rPack - hPack)) / 1.4).coerceIn(0.0, 1.0)
            } else {
                0.0
            }

        // Unpredictability rises when action distribution is well-spread (high Shannon entropy proxy).
        val mix = listOf(chaalRate, raiseRate, packRate, showRate, sideshowRate).filter { it > 0.01 }
        val entropy =
            -mix.sumOf { p ->
                val norm = p / mix.sum()
                norm * kotlin.math.ln(norm.coerceAtLeast(1e-6))
            }
        val unpredictability = ((entropy / kotlin.math.ln(5.0)) * 0.85 + shift * 0.25).coerceIn(0.0, 1.0)

        return MuflisOpponentProfile(
            playerId = playerId,
            totalObservations = n,
            confidence = confidence,
            chaalRate = chaalRate,
            raiseRate = raiseRate,
            packRate = packRate,
            showRate = showRate,
            sideshowRate = sideshowRate,
            blindRate = blindRate,
            seenRate = seenRate,
            sideshowAcceptRate = ssAcceptRate,
            pressureFoldRate = pressureFoldRate,
            largePotPackRate = largePotPackRate,
            bluffEstimate = bluffEstimate,
            aggressionScore = aggression,
            passivityScore = passivity,
            defensivenessScore = defensiveness,
            unpredictabilityScore = unpredictability,
            tightnessScore = tightness,
            behaviourShift = shift,
        )
    }

    @Synchronized
    fun getAggregateProfile(opponentIds: List<String>): MuflisOpponentProfile {
        if (opponentIds.isEmpty()) {
            return MuflisOpponentProfile.neutral("table")
        }
        val profiles = opponentIds.map(::getProfile)
        val count = profiles.size.toDouble()
        return MuflisOpponentProfile(
            playerId = "table",
            totalObservations = profiles.sumOf { it.totalObservations },
            confidence = profiles.sumOf { it.confidence } / count,
            chaalRate = profiles.sumOf { it.chaalRate } / count,
            raiseRate = profiles.sumOf { it.raiseRate } / count,
            packRate = profiles.sumOf { it.packRate } / count,
            showRate = profiles.sumOf { it.showRate } / count,
            sideshowRate = profiles.sumOf { it.sideshowRate } / count,
            blindRate = profiles.sumOf { it.blindRate } / count,
            seenRate = profiles.sumOf { it.seenRate } / count,
            sideshowAcceptRate = profiles.sumOf { it.sideshowAcceptRate } / count,
            pressureFoldRate = profiles.sumOf { it.pressureFoldRate } / count,
            largePotPackRate = profiles.sumOf { it.largePotPackRate } / count,
            bluffEstimate = profiles.sumOf { it.bluffEstimate } / count,
            aggressionScore = profiles.sumOf { it.aggressionScore } / count,
            passivityScore = profiles.sumOf { it.passivityScore } / count,
            defensivenessScore = profiles.sumOf { it.defensivenessScore } / count,
            unpredictabilityScore = profiles.sumOf { it.unpredictabilityScore } / count,
            tightnessScore = profiles.sumOf { it.tightnessScore } / count,
            behaviourShift = profiles.sumOf { it.behaviourShift } / count,
        )
    }

    private fun recordAction(entry: ActionLogEntry, isLargePot: Boolean, facingRaise: Boolean) {
        val tracker = trackers.getOrPut(entry.playerId) { PlayerTracker() }
        // Exponentially decay older history so recent rounds weigh more.
        tracker.weightedTotal = tracker.weightedTotal * decayFactor + 1.0
        tracker.chaal *= decayFactor
        tracker.raise *= decayFactor
        tracker.pack *= decayFactor
        tracker.show *= decayFactor
        tracker.sideshow *= decayFactor
        tracker.blind *= decayFactor
        tracker.seen *= decayFactor
        tracker.totalActions += 1

        val type = entry.actionType
        when (type) {
            "chaal" -> tracker.chaal += 1.0
            "raise" -> tracker.raise += 1.0
            "pack" -> tracker.pack += 1.0
            "show" -> tracker.show += 1.0
            "sideshow-requested" -> tracker.sideshow += 1.0
            "blind" -> tracker.blind += 1.0
            "see" -> tracker.seen += 1.0
            "sideshow-accepted" -> tracker.sideshowAccept += 1.0
            "sideshow-denied" -> tracker.sideshowDeny += 1.0
        }

        if (type == "chaal" || type == "raise" || type == "pack" || type == "show" || type == "sideshow-requested" || type == "blind") {
            tracker.recentWindow.addLast(type)
            while (tracker.recentWindow.size > windowSize) {
                tracker.recentWindow.removeFirst()
            }
        }
        if (facingRaise && (type == "pack" || type == "chaal" || type == "raise" || type == "sideshow-requested" || type == "show")) {
            tracker.pressureSpots += 1.0
            if (type == "pack") tracker.pressurePacks += 1.0
        }
        if (isLargePot && (type == "pack" || type == "chaal" || type == "raise" || type == "sideshow-requested" || type == "show")) {
            tracker.largePotSpots += 1.0
            if (type == "pack") tracker.largePotPacks += 1.0
        }
    }

    private class PlayerTracker {
        var totalActions: Int = 0
        var weightedTotal: Double = 0.0
        var chaal: Double = 0.0
        var raise: Double = 0.0
        var pack: Double = 0.0
        var show: Double = 0.0
        var sideshow: Double = 0.0
        var blind: Double = 0.0
        var seen: Double = 0.0
        var sideshowAccept: Double = 0.0
        var sideshowDeny: Double = 0.0
        var pressureSpots: Double = 0.0
        var pressurePacks: Double = 0.0
        var largePotSpots: Double = 0.0
        var largePotPacks: Double = 0.0
        var revealedRaiseCount: Double = 0.0
        var revealedBluffCount: Double = 0.0
        var revealedValueRaiseCount: Double = 0.0
        val recentWindow: ArrayDeque<String> = ArrayDeque()
    }
}

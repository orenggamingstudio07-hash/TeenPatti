package org.teenpatti.server.game

import org.teenpatti.server.common.TokenSupport
import org.teenpatti.server.config.GameConfig

import java.nio.ByteBuffer

internal object ProvablyFairSupport {
    private const val VERSION = "pf_v1"
    private const val ALGORITHM = "HMAC_SHA256_FISHER_YATES"
    private const val ACTION_DECK_ALGORITHM = "HMAC_SHA256_ACTION_DECK"
    private const val WEIGHTED_DECK_ALGORITHM = "HMAC_SHA256_WEIGHTED_DECK"
    private const val WEIGHTED_ACTION_DECK_ALGORITHM = "HMAC_SHA256_WEIGHTED_ACTION_DECK"
    private const val MAX_WEIGHTED_DEAL_ATTEMPTS = 16
    private const val UINT32_MODULUS = 1L shl 32

    @JvmStatic
    fun newServerSeed(): String = TokenSupport.newSecureRandomHex(32)

    @JvmStatic
    fun createRoundDeal(
        config: GameConfig,
        participants: List<RoundParticipant>,
        roundId: String,
        serverSeed: String,
        playerSeedInputs: List<ProvablyFairPlayerSeedInput>,
        openingPlayerIndex: Int? = null,
    ): CreatedDeal {
        require(participants.size >= 2) { "At least two participants are required." }
        require(serverSeed.isNotBlank()) { "Server seed is required." }

        val canonicalInput = canonicalRoundInput(config, participants, roundId, playerSeedInputs)
        val masterSeed = TokenSupport.hmacSha256(serverSeed.toByteArray(Charsets.UTF_8), canonicalInput)
        val random = DeterministicRandom(masterSeed)

        val resolvedOpeningPlayerIndex =
            openingPlayerIndex?.coerceIn(0, participants.size - 1)
                ?: random.nextInt(participants.size)

        val humanIndices = participants.indices.filter { !participants[it].isBot }
        val botIndices = participants.indices.filter { participants[it].isBot }
        val useWeightedSide =
            config.botWinRatePercent in 1..99 &&
                humanIndices.isNotEmpty() &&
                botIndices.isNotEmpty()
        val targetWinnerIsBot =
            if (useWeightedSide) random.nextInt(100) < config.botWinRatePercent else null

        var deck = mutableListOf<Card>()
        var result = CreatedDeal()
        val maxAttempts = if (useWeightedSide) MAX_WEIGHTED_DEAL_ATTEMPTS else 1
        for (attempt in 0 until maxAttempts) {
            deck = Engine.createDeck().toMutableList()
            shuffleDeck(deck, random)
            val remainingDeck = deck.toMutableList()
            result = CreatedDeal()
            result.openingPlayerIndex = resolvedOpeningPlayerIndex
            repeat(participants.size) {
                result.hands.add(mutableListOf())
            }

            dealSingleAttempt(result, remainingDeck, participants, config, random)

            if (!useWeightedSide || targetWinnerIsBot == null) {
                break
            }
            val targetIndices = if (targetWinnerIsBot) botIndices else humanIndices
            if (alignWinningHandToSide(result, participants, config, targetIndices, random)) {
                break
            }
        }

        val state = ProvablyFairState()
        state.version = VERSION
        state.algorithm =
            when {
                useWeightedSide && config.actionHandsEnabled -> WEIGHTED_ACTION_DECK_ALGORITHM
                useWeightedSide -> WEIGHTED_DECK_ALGORITHM
                config.actionHandsEnabled -> ACTION_DECK_ALGORITHM
                else -> ALGORITHM
            }
        state.roundId = roundId
        state.serverSeedHash = TokenSupport.sha256Hex(serverSeed)
        state.serverSeed = serverSeed
        state.deckHash = TokenSupport.sha256Hex(deck.joinToString(",") { it.id })
        state.openingPlayerIndex = resolvedOpeningPlayerIndex
        for (item in playerSeedInputs) {
            val copy = ProvablyFairPlayerSeedInput()
            copy.playerId = item.playerId
            copy.clientSeed = item.clientSeed
            state.playerSeedInputs.add(copy)
        }
        result.provablyFair = state
        return result
    }

    private fun dealSingleAttempt(
        result: CreatedDeal,
        remainingDeck: MutableList<Card>,
        participants: List<RoundParticipant>,
        config: GameConfig,
        random: DeterministicRandom,
    ) {
        // Deal first 3 normal cards to each participant
        val initialCards = Math.min(3, config.variant.cardsPerSeat)
        if (config.actionHandsEnabled && initialCards == 3) {
            dealActionHands(result.hands, remainingDeck, participants.size, config, random)
        } else {
            repeat(initialCards) {
                for (player in participants.indices) {
                    result.hands[player].add(remainingDeck.removeAt(0))
                }
            }
        }

        // For flipper_blue_card mode: weighted random selection of active flipper counts per round
        if (config.variant.publicCardMode == "flipper_blue_card" && config.variant.cardsPerSeat >= 4) {
            val playerCount = participants.size
            val roll = random.nextInt(100)
            val activeTargetCount = when {
                roll < 40 -> if (playerCount == 4) 3 else Math.round(playerCount * 3.0 / 4.0).toInt()
                roll < 70 -> if (playerCount == 4) 2 else Math.round(playerCount * 2.0 / 4.0).toInt()
                roll < 85 -> if (playerCount == 4) 1 else Math.round(playerCount * 1.0 / 4.0).toInt()
                roll < 95 -> playerCount
                else -> 0
            }.coerceIn(0, playerCount)

            val playerIndices = participants.indices.toMutableList()
            for (i in playerIndices.indices.reversed()) {
                val j = random.nextInt(i + 1)
                val temp = playerIndices[i]
                playerIndices[i] = playerIndices[j]
                playerIndices[j] = temp
            }

            val activePlayerSet = playerIndices.take(activeTargetCount).toSet()

            for (player in participants.indices) {
                val normalCards = result.hands[player]
                val normalRanks = normalCards.mapNotNull { it.rank }.toSet()

                if (activePlayerSet.contains(player)) {
                    val matchingIndices = remainingDeck.indices.filter { idx ->
                        normalRanks.contains(remainingDeck[idx].rank)
                    }
                    if (matchingIndices.isNotEmpty()) {
                        val chosenDeckIdx = matchingIndices[random.nextInt(matchingIndices.size)]
                        result.hands[player].add(remainingDeck.removeAt(chosenDeckIdx))
                    } else {
                        result.hands[player].add(remainingDeck.removeAt(0))
                    }
                } else {
                    val nonMatchingIndices = remainingDeck.indices.filter { idx ->
                        !normalRanks.contains(remainingDeck[idx].rank)
                    }
                    if (nonMatchingIndices.isNotEmpty()) {
                        val chosenDeckIdx = nonMatchingIndices[random.nextInt(nonMatchingIndices.size)]
                        result.hands[player].add(remainingDeck.removeAt(chosenDeckIdx))
                    } else {
                        result.hands[player].add(remainingDeck.removeAt(0))
                    }
                }
            }
        } else {
            val remainingPerSeat = config.variant.cardsPerSeat - initialCards
            if (remainingPerSeat > 0) {
                repeat(remainingPerSeat) {
                    for (player in participants.indices) {
                        result.hands[player].add(remainingDeck.removeAt(0))
                    }
                }
            }
        }

        if (config.variant.sharedJokerMode == "progressive_three") {
            repeat(3) {
                result.sharedCards.add(remainingDeck.removeAt(0))
            }
        }
    }

    /**
     * Evaluates the dealt hands under the exact variant rules (Classic, AK47, Muflis, Flipper, Jhandu)
     * and swaps complete hands so the strongest hand(s) sit on [targetIndices] (bots combined or humans combined).
     * Swapping whole hands preserves Flipper blue-card pairing and Jhandu 3rd-card shared wildcard ranks.
     */
    private fun alignWinningHandToSide(
        deal: CreatedDeal,
        participants: List<RoundParticipant>,
        config: GameConfig,
        targetIndices: List<Int>,
        random: DeterministicRandom,
    ): Boolean {
        val tempRound = RoundState()
        val variantState = RoundVariantState()
        variantState.variantId = config.variant.id
        if (config.variant.sharedJokerMode == "progressive_three") {
            variantState.sharedJokerCards = deal.sharedCards.toMutableList()
            variantState.revealedSharedJokerCount = deal.sharedCards.size
        }
        if (config.variant.publicCardMode == "third_card_rank_joker") {
            deal.hands.forEach { hand ->
                if (hand.size >= 3) {
                    variantState.sharedJokerCards.add(hand[2])
                }
            }
        }
        val wildcardRanks = linkedSetOf<String>()
        wildcardRanks.addAll(config.variant.wildcardRanks)
        variantState.sharedJokerCards.forEach { card -> card.rank?.let(wildcardRanks::add) }
        variantState.wildcardRanks = wildcardRanks.toMutableList()
        tempRound.variantState = variantState

        participants.indices.forEach { index ->
            val seat = SeatState()
            seat.id = participants[index].id
            seat.isBot = participants[index].isBot
            seat.active = true
            val hand = deal.hands[index]
            if (config.variant.publicCardMode == "flipper_blue_card") {
                seat.cards = hand.take(3).toMutableList()
                seat.reserveCards = hand.drop(3).take(1).toMutableList()
            } else {
                seat.cards = hand.take(3).toMutableList()
                seat.reserveCards = hand.drop(3).toMutableList()
            }
            tempRound.seats.add(seat)
        }

        val evaluations = tempRound.seats.map { Engine.evaluateSeatHand(it, tempRound, config) }
        var bestEval = evaluations.first()
        for (eval in evaluations.drop(1)) {
            if (Engine.compareEvaluations(eval, bestEval, config) > 0) {
                bestEval = eval
            }
        }
        val bestIndices = evaluations.indices.filter { Engine.compareEvaluations(evaluations[it], bestEval, config) == 0 }
        if (bestIndices.size > targetIndices.size) {
            return false
        }

        val targetSet = targetIndices.toSet()
        val winnersOutsideTarget = bestIndices.filterNot { targetSet.contains(it) }
        if (winnersOutsideTarget.isEmpty()) {
            return true
        }
        val availableTargetSlots =
            targetIndices
                .filterNot { bestIndices.contains(it) }
                .toMutableList()
        if (availableTargetSlots.size < winnersOutsideTarget.size) {
            return false
        }
        for (winnerIdx in winnersOutsideTarget) {
            val pickPos = random.nextInt(availableTargetSlots.size)
            val targetIdx = availableTargetSlots.removeAt(pickPos)
            val tmp = deal.hands[winnerIdx]
            deal.hands[winnerIdx] = deal.hands[targetIdx]
            deal.hands[targetIdx] = tmp
        }
        return true
    }

    private fun canonicalRoundInput(
        config: GameConfig,
        participants: List<RoundParticipant>,
        roundId: String,
        playerSeedInputs: List<ProvablyFairPlayerSeedInput>,
    ): String {
        val builder = StringBuilder()
        appendField(builder, "variant", config.variant.id)
        appendField(builder, "table", config.tableId)
        appendField(builder, "round", roundId)
        appendField(builder, "players", participants.size.toString())
        for (input in playerSeedInputs) {
            appendField(builder, "playerId", input.playerId)
            appendField(builder, "clientSeed", input.clientSeed)
        }
        return builder.toString()
    }

    private fun appendField(builder: StringBuilder, label: String, value: String) {
        builder.append(label)
            .append(':')
            .append(value.length)
            .append(':')
            .append(value)
            .append('|')
    }

    private fun shuffleDeck(deck: MutableList<Card>, random: DeterministicRandom) {
        for (index in deck.lastIndex downTo 1) {
            val otherIndex = random.nextInt(index + 1)
            val current = deck[index]
            deck[index] = deck[otherIndex]
            deck[otherIndex] = current
        }
    }

    /**
     * Symmetric action-hands dealer used only when ACTION_HANDS_ENABLED=true.
     * Treats every seat identically (bots and humans alike) in a randomly shuffled seat order
     * and never duplicates cards.
     */
    private fun dealActionHands(
        hands: MutableList<MutableList<Card>>,
        remainingDeck: MutableList<Card>,
        playerCount: Int,
        config: GameConfig,
        random: DeterministicRandom,
    ) {
        val seatOrder = (0 until playerCount).toMutableList()
        for (i in seatOrder.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = seatOrder[i]
            seatOrder[i] = seatOrder[j]
            seatOrder[j] = tmp
        }
        val isMuflis =
            config.variant.id.equals("muflis", ignoreCase = true) ||
                config.variant.evaluationMode.equals("lowball", ignoreCase = true)
        val validRuns = buildValidSequenceRuns(config)
        for (seatIndex in seatOrder) {
            val drawn =
                if (isMuflis) {
                    drawLowHighCardHand(remainingDeck, validRuns, random)
                } else {
                    drawStrongStandardHand(remainingDeck, validRuns, random)
                }
            if (drawn.size == 3) {
                hands[seatIndex].addAll(drawn)
            } else {
                repeat(3) {
                    hands[seatIndex].add(remainingDeck.removeAt(0))
                }
            }
        }
    }

    private fun buildValidSequenceRuns(config: GameConfig): List<List<Int>> {
        val runs = mutableListOf<List<Int>>()
        if (config.allowA23Sequence) {
            runs.add(listOf(14, 2, 3))
        }
        for (start in 2..11) {
            runs.add(listOf(start, start + 1, start + 2))
        }
        if (config.allowAkqSequence) {
            runs.add(listOf(12, 13, 14))
        }
        return runs
    }

    private fun isSequenceValues(values: List<Int>, validRuns: List<List<Int>>): Boolean {
        val sorted = values.sorted()
        return validRuns.any { run -> run.sorted() == sorted }
    }

    private fun removeCards(deck: MutableList<Card>, chosen: List<Card>): List<Card> {
        chosen.forEach { card -> deck.remove(card) }
        return chosen
    }

    private fun drawStrongStandardHand(
        deck: MutableList<Card>,
        validRuns: List<List<Int>>,
        random: DeterministicRandom,
    ): List<Card> {
        val roll = random.nextInt(100)
        val preferredOrder =
            when {
                roll < 35 -> listOf("pair", "color", "sequence", "pure_sequence", "trail")
                roll < 57 -> listOf("color", "pair", "sequence", "pure_sequence", "trail")
                roll < 77 -> listOf("sequence", "color", "pair", "pure_sequence", "trail")
                roll < 90 -> listOf("pure_sequence", "sequence", "color", "trail", "pair")
                else -> listOf("trail", "pure_sequence", "sequence", "color", "pair")
            }
        for (kind in preferredOrder) {
            val drawn =
                when (kind) {
                    "trail" -> tryDrawTrail(deck, random)
                    "pure_sequence" -> tryDrawPureSequence(deck, validRuns, random)
                    "sequence" -> tryDrawSequence(deck, validRuns, random)
                    "color" -> tryDrawColor(deck, random)
                    "pair" -> tryDrawPair(deck, random)
                    else -> null
                }
            if (drawn != null) {
                return removeCards(deck, drawn)
            }
        }
        return emptyList()
    }

    private fun tryDrawTrail(deck: MutableList<Card>, random: DeterministicRandom): List<Card>? {
        val byValue = deck.groupBy { it.value }.filter { it.key != null && it.value.size >= 3 }
        if (byValue.isEmpty()) return null
        val keys = byValue.keys.toList()
        val chosen = byValue.getValue(keys[random.nextInt(keys.size)]).toMutableList()
        val result = mutableListOf<Card>()
        repeat(3) {
            result.add(chosen.removeAt(random.nextInt(chosen.size)))
        }
        return result
    }

    private fun tryDrawPureSequence(
        deck: MutableList<Card>,
        validRuns: List<List<Int>>,
        random: DeterministicRandom,
    ): List<Card>? {
        val candidates = mutableListOf<List<Card>>()
        val bySuit = deck.groupBy { it.suit }.filter { it.key != null }
        for ((_, suitCards) in bySuit) {
            val byValue = suitCards.associateBy { it.value }
            for (run in validRuns) {
                val c1 = byValue[run[0]] ?: continue
                val c2 = byValue[run[1]] ?: continue
                val c3 = byValue[run[2]] ?: continue
                candidates.add(listOf(c1, c2, c3))
            }
        }
        if (candidates.isEmpty()) return null
        return candidates[random.nextInt(candidates.size)]
    }

    private fun tryDrawSequence(
        deck: MutableList<Card>,
        validRuns: List<List<Int>>,
        random: DeterministicRandom,
    ): List<Card>? {
        val byValue = deck.groupBy { it.value }.filter { it.key != null }
        val availableRuns = validRuns.filter { run -> run.all { value -> byValue[value]?.isNotEmpty() == true } }
        if (availableRuns.isEmpty()) return null
        val run = availableRuns[random.nextInt(availableRuns.size)]
        val chosen = run.map { value ->
            val pool = byValue.getValue(value)
            pool[random.nextInt(pool.size)]
        }
        return chosen
    }

    private fun tryDrawColor(deck: MutableList<Card>, random: DeterministicRandom): List<Card>? {
        val bySuit = deck.groupBy { it.suit }.filter { it.key != null && it.value.size >= 3 }
        if (bySuit.isEmpty()) return null
        val keys = bySuit.keys.toList()
        val suitCards = bySuit.getValue(keys[random.nextInt(keys.size)]).toMutableList()
        val result = mutableListOf<Card>()
        repeat(3) {
            result.add(suitCards.removeAt(random.nextInt(suitCards.size)))
        }
        return result
    }

    private fun tryDrawPair(deck: MutableList<Card>, random: DeterministicRandom): List<Card>? {
        val byValue = deck.groupBy { it.value }.filter { it.key != null && it.value.size >= 2 }
        if (byValue.isEmpty()) return null
        val pairKeys = byValue.keys.toList()
        val pairValue = pairKeys[random.nextInt(pairKeys.size)]
        val kickers = deck.filter { it.value != pairValue }
        if (kickers.isEmpty()) return null
        val pairPool = byValue.getValue(pairValue).toMutableList()
        val first = pairPool.removeAt(random.nextInt(pairPool.size))
        val second = pairPool.removeAt(random.nextInt(pairPool.size))
        val kicker = kickers[random.nextInt(kickers.size)]
        return listOf(first, second, kicker)
    }

    private fun drawLowHighCardHand(
        deck: MutableList<Card>,
        validRuns: List<List<Int>>,
        random: DeterministicRandom,
    ): List<Card> {
        val lowPool = deck.filter { (it.value ?: 14) <= 10 }
        val pools = if (lowPool.size >= 6) listOf(lowPool, deck) else listOf(deck)
        for (pool in pools) {
            repeat(40) {
                val available = pool.toMutableList()
                val c1 = available.removeAt(random.nextInt(available.size))
                val c2 = available.removeAt(random.nextInt(available.size))
                val c3 = available.removeAt(random.nextInt(available.size))
                val values = listOfNotNull(c1.value, c2.value, c3.value)
                val suits = setOf(c1.suit, c2.suit, c3.suit)
                if (values.size == 3 && values.toSet().size == 3 && suits.size >= 2 && !isSequenceValues(values, validRuns)) {
                    return removeCards(deck, listOf(c1, c2, c3))
                }
            }
        }
        return emptyList()
    }

    private class DeterministicRandom(
        private val key: ByteArray,
    ) {
        private var counter = 0L

        fun nextInt(bound: Int): Int {
            require(bound > 0) { "bound must be positive." }
            val threshold = UINT32_MODULUS - (UINT32_MODULUS % bound)
            while (true) {
                val block = TokenSupport.hmacSha256(key, "pf:${counter++}")
                val value = Integer.toUnsignedLong(ByteBuffer.wrap(block, 0, Int.SIZE_BYTES).int)
                if (value < threshold) {
                    return (value % bound).toInt()
                }
            }
        }
    }
}

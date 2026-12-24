package org.teenpatti.server


import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.time.Instant


import org.teenpatti.server.common.*
import org.teenpatti.server.config.*
import org.teenpatti.server.game.*
import org.teenpatti.server.infrastructure.persistence.*
import org.teenpatti.server.privateroom.*
import org.teenpatti.server.publictable.*
internal class GameSmokeTest {
    @Test
    fun unseenBotDecisionIgnoresHiddenOpponentCards() {
        var service = roundService()

        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        var botSeat = seat(service, "public-bot-1")
        var playerSeat = seat(service, "player-1")
        setSeatCards(botSeat, card("2", "spades"), card("6", "hearts"), card("9", "clubs"))
        setSeatCards(playerSeat, card("A", "spades"), card("A", "hearts"), card("A", "diamonds"))

        val firstAction = invokeDecideBotAction(service, botSeat)

        service = roundService()
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        botSeat = seat(service, "public-bot-1")
        playerSeat = seat(service, "player-1")
        setSeatCards(botSeat, card("2", "spades"), card("6", "hearts"), card("9", "clubs"))
        setSeatCards(playerSeat, card("4", "spades"), card("7", "hearts"), card("J", "diamonds"))

        assertEquals(firstAction, invokeDecideBotAction(service, botSeat))
        assertEquals("blind", firstAction)
    }

    @Test
    fun seenBotWildcardDecisionIgnoresHiddenOpponentCards() {
        val firstConfig = testGameConfig("ak47").apply { botMaxDecisionTimeMs = 5_000 }
        val firstService = roundService(config = firstConfig)
        firstService.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        firstService.state.round!!.status = "active"
        setActivePlayer(firstService, "public-bot-1")
        val firstBot = seat(firstService, "public-bot-1")
        val firstPlayer = seat(firstService, "player-1")
        firstBot.seen = true
        setSeatCards(firstBot, card("A", "spades"), card("9", "hearts"), card("9", "clubs"))
        setSeatCards(firstPlayer, card("9", "spades"), card("9", "diamonds"), card("4", "hearts"))
        val firstDecision = invokeDecideBotDecision(firstService, firstBot)

        val secondConfig = testGameConfig("ak47").apply { botMaxDecisionTimeMs = 5_000 }
        val secondService = roundService(config = secondConfig)
        secondService.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        secondService.state.round!!.status = "active"
        setActivePlayer(secondService, "public-bot-1")
        val secondBot = seat(secondService, "public-bot-1")
        val secondPlayer = seat(secondService, "player-1")
        secondBot.seen = true
        setSeatCards(secondBot, card("A", "spades"), card("9", "hearts"), card("9", "clubs"))
        setSeatCards(secondPlayer, card("Q", "spades"), card("J", "diamonds"), card("8", "clubs"))
        val secondDecision = invokeDecideBotDecision(secondService, secondBot)

        assertEquals(firstDecision.chosenAction, secondDecision.chosenAction)
        assertEquals(firstDecision.winProbability, secondDecision.winProbability, 0.05)
    }

    @Test
    fun ak47UnseenBotSeesOnFirstTurn() {
        val service = roundService(config = testGameConfig("ak47"))
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        assertFalse(bot.seen)

        val decision = invokeDecideBotDecision(service, bot)

        assertEquals("see", decision.chosenAction)
    }

    @Test
    fun ak47SeenBotPacksColorPairOrHighCardInMultiwayPot() {
        listOf(
            Triple(listOf(card("2", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "pack"),
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")), "Pair", "pack"),
            Triple(listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")), "Color", "pack"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("ak47"))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("8", "spades"), card("J", "diamonds"), card("Q", "clubs"))
            setSeatCards(seat(service, "player-2"), card("3", "spades"), card("4", "diamonds"), card("5", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun ak47SeenBotShowsWeakHandHeadsUpInsteadOfPacking() {
        listOf(
            Triple(listOf(card("2", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "show"),
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")), "Pair", "show"),
            Triple(listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")), "Color", "show"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("ak47"))
            service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("8", "spades"), card("J", "diamonds"), card("Q", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun ak47SeenBotMixesTrailPureSequenceAndSequenceNaturally() {
        val trailCards = listOf(card("9", "hearts"), card("9", "clubs"), card("9", "diamonds"))
        val pureSeqCards = listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts"))
        val seqCards = listOf(card("8", "hearts"), card("9", "clubs"), card("10", "diamonds"))

        // Trail: mixes chaal (roll < 0.55) and raise (roll >= 0.55)
        listOf(0.2 to "chaal", 0.8 to "raise").forEach { (roll, expectedAction) ->
            val service = roundService(config = testGameConfig("ak47"), randomSource = SequenceRandomSource(roll))
            service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            setSeatCards(bot, *trailCards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("2", "spades"), card("6", "diamonds"), card("J", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
            assertEquals("Trail", evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }

        // Pure Sequence (multiway, previous active player seen -> sideshow legal): mixes chaal, sideshow, raise
        listOf(0.2 to "chaal", 0.5 to "sideshow", 0.85 to "raise").forEach { (roll, expectedAction) ->
            val service = roundService(config = testGameConfig("ak47"), randomSource = SequenceRandomSource(roll))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                    participant("player-2", "Bravo"),
                ),
            )
            service.state.round!!.status = "active"
            seat(service, "player-1").seen = true
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            setSeatCards(bot, *pureSeqCards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("2", "spades"), card("6", "diamonds"), card("J", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
            assertEquals("Pure Sequence", evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }

        // Pure Sequence (heads-up -> no sideshow): mixes chaal and raise
        listOf(0.2 to "chaal", 0.8 to "raise").forEach { (roll, expectedAction) ->
            val service = roundService(config = testGameConfig("ak47"), randomSource = SequenceRandomSource(roll))
            service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            setSeatCards(bot, *pureSeqCards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("2", "spades"), card("6", "diamonds"), card("J", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
            assertEquals("Pure Sequence", evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }

        // Sequence: still plays chaal only
        val service = roundService(config = testGameConfig("ak47"), randomSource = SequenceRandomSource(0.9))
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        setSeatCards(bot, *seqCards.toTypedArray())
        setSeatCards(seat(service, "player-1"), card("2", "spades"), card("6", "diamonds"), card("J", "clubs"))

        val decision = invokeDecideBotDecision(service, bot)
        val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("ak47"))
        assertEquals("Sequence", evaluation.label)
        assertEquals("chaal", decision.chosenAction)
    }

    @Test
    fun muflisSeenBotPacksWeakLowballHandsMultiway() {
        listOf(
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("9", "diamonds")), "Trail", "pack"),
            Triple(listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")), "Pure Sequence", "pack"),
            Triple(listOf(card("8", "hearts"), card("9", "clubs"), card("10", "diamonds")), "Sequence", "pack"),
            Triple(listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")), "Color", "pack"),
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")), "Pair", "pack"),
            Triple(listOf(card("A", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "pack"),
            Triple(listOf(card("K", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "pack"),
            Triple(listOf(card("Q", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "pack"),
            Triple(listOf(card("J", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "pack"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("muflis"))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
            setSeatCards(seat(service, "player-2"), card("4", "spades"), card("8", "diamonds"), card("2", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("muflis"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun muflisSeenBotShowsWeakHandHeadsUpInsteadOfPacking() {
        listOf(
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")), "Pair", "show"),
            Triple(listOf(card("A", "spades"), card("6", "hearts"), card("9", "clubs")), "High Card", "show"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("muflis"))
            service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("muflis"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun muflisSeenBotRequestsSideshowWithLowHighCard() {
        val service = roundService(config = testGameConfig("muflis"))
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        // Bot acts after Bravo (previous active seat) so sideshow target is Bravo.
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(bot, card("9", "spades"), card("6", "hearts"), card("2", "clubs"))
        setSeatCards(seat(service, "player-1"), card("A", "hearts"), card("K", "diamonds"), card("Q", "clubs"))
        setSeatCards(seat(service, "player-2"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))

        val decision = invokeDecideBotDecision(service, bot)
        val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("muflis"))
        assertEquals("High Card", evaluation.label)
        assertEquals("sideshow", decision.chosenAction)
    }

    @Test
    fun muflisSeenBotRaisesAfterWinningSideshowAndChaalsAfterDeny() {
        val service = roundService(config = testGameConfig("muflis"))
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(bot, card("8", "spades"), card("5", "hearts"), card("3", "clubs"))
        setSeatCards(seat(service, "player-1"), card("A", "hearts"), card("K", "diamonds"), card("Q", "clubs"))
        setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("9", "clubs"))

        val wonResult = org.teenpatti.server.game.SideShowResult()
        wonResult.winnerId = bot.id
        wonResult.loserId = "player-2"
        wonResult.requesterId = bot.id
        wonResult.targetId = "player-2"
        wonResult.status = "accepted"
        service.state.round!!.recentSideShowResult = wonResult

        val raiseDecision = invokeDecideBotDecision(service, bot)
        assertEquals("raise", raiseDecision.chosenAction)

        service.state.round!!.recentSideShowResult = null
        bot.lastAction = org.teenpatti.server.game.LastAction("sideshow-denied", 0, "2026-01-01T00:00:00Z")
        val chaalDecision = invokeDecideBotDecision(service, bot)
        assertEquals("chaal", chaalDecision.chosenAction)
    }

    @Test
    fun botSeesAfterOpponentRaise() {
        val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        appendAction(service.state.round!!, "player-1", "raise")

        val actions = (1..120).map { invokeDecideBotAction(service, seat(service, "public-bot-1")) }
        assertTrue(actions.count { it == "see" } >= 60, "Expected bot facing raise to see most of the time, got ${actions.groupingBy { it }.eachCount()}")
    }

    @Test
    fun botSeesBySecondBlindAction() {
        val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        appendAction(service.state.round!!, "public-bot-1", "blind")

        val actions = (1..120).map { invokeDecideBotAction(service, seat(service, "public-bot-1")) }
        assertTrue(actions.count { it == "see" } >= 50, "Expected bot after blind turn to frequently see, got ${actions.groupingBy { it }.eachCount()}")
    }

    @Test
    fun strongSeenBotRaisesWithPairOrBetter() {
        val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
                participant("player-2", "Bravo"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val botSeat = seat(service, "public-bot-1")
        botSeat.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(botSeat, card("A", "spades"), card("A", "hearts"), card("A", "diamonds"))

        val actions = (1..100).map { invokeDecideBotAction(service, botSeat) }.toSet()
        assertTrue(actions.contains("raise"), "Expected dynamic Classic bot with AAA to raise sometimes, got $actions")
        assertTrue(actions.contains("chaal"), "Expected dynamic Classic bot with AAA to mix in chaal/trap plays, got $actions")
        assertFalse(actions.contains("show"))
    }

    @Test
    fun weakSeenBotPacksUnderPressure() {
        val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        service.state.round!!.currentStake = 4_000
        service.state.round!!.potAmount = 8_000
        setActivePlayer(service, "public-bot-1")
        val botSeat = seat(service, "public-bot-1")
        botSeat.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(botSeat, card("2", "spades"), card("5", "hearts"), card("7", "clubs"))
        appendAction(service.state.round!!, "player-1", "see")
        appendAction(service.state.round!!, "player-1", "raise")

        val actions = (1..100).map { invokeDecideBotAction(service, botSeat) }
        val packCount = actions.count { it == "pack" }
        assertTrue(packCount >= 60, "Expected weak High Card under pressure to mostly pack, got $packCount/100 ($actions)")
    }

    @Test
    fun classicDynamicPolicyVariesActionsAcrossSameHandCategoriesAndRespectsLegality() {
        val multiwayHands = listOf(
            listOf(card("K", "spades"), card("6", "hearts"), card("9", "clubs")) to "High Card",
            listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")) to "Pair",
            listOf(card("8", "hearts"), card("9", "clubs"), card("10", "diamonds")) to "Sequence",
            listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")) to "Color",
            listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")) to "Pure Sequence",
            listOf(card("9", "hearts"), card("9", "clubs"), card("9", "diamonds")) to "Trail",
        )
        multiwayHands.forEach { (cards, label) ->
            val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())

            val seenActions = mutableSetOf<String>()
            repeat(120) {
                val decision = invokeDecideBotDecision(service, bot)
                assertTrue(
                    decision.legalActions.contains(decision.chosenAction),
                    "Illegal action ${decision.chosenAction} chosen for $label (legal=${decision.legalActions})",
                )
                assertNotEquals("show", decision.chosenAction, "Multiway Classic bot must never call show")
                seenActions.add(decision.chosenAction)
            }
            assertTrue(
                seenActions.size >= 2,
                "Expected varied non-fixed decisions for Classic $label, got only $seenActions",
            )
        }

        // Unseen (blind) turns should also vary dynamically instead of always following a single fixed turn count.
        val blindService = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        blindService.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        blindService.state.round!!.status = "active"
        setActivePlayer(blindService, "public-bot-1")
        val blindBot = seat(blindService, "public-bot-1")
        val blindActions = (1..120).map { invokeDecideBotDecision(blindService, blindBot).chosenAction }.toSet()
        assertTrue(blindActions.size >= 2, "Expected varied blind decisions for Classic bot, got $blindActions")
    }

    @Test
    fun classicDynamicPolicyAdaptsToHeadsUpAndOpponentAggression() {
        val calm = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        calm.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        calm.state.round!!.status = "active"
        setActivePlayer(calm, "public-bot-1")
        val calmBot = seat(calm, "public-bot-1")
        calmBot.seen = true
        seat(calm, "player-1").seen = true
        seat(calm, "player-2").seen = true
        setSeatCards(calmBot, card("8", "spades"), card("8", "hearts"), card("4", "clubs"))

        val calmActions = (1..150).map { invokeDecideBotDecision(calm, calmBot) }
        assertTrue(calmActions.all { it.legalActions.contains(it.chosenAction) })
        val calmPackRate = calmActions.count { it.chosenAction == "pack" } / 150.0

        val pressured = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        pressured.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        pressured.state.round!!.status = "active"
        pressured.state.round!!.currentStake = 4_000
        pressured.state.round!!.potAmount = 16_000
        setActivePlayer(pressured, "public-bot-1")
        val pressuredBot = seat(pressured, "public-bot-1")
        pressuredBot.seen = true
        pressuredBot.balance = 8_000
        seat(pressured, "player-1").seen = true
        seat(pressured, "player-2").seen = true
        setSeatCards(pressuredBot, card("8", "spades"), card("8", "hearts"), card("4", "clubs"))
        appendAction(pressured.state.round!!, "player-1", "raise")
        appendAction(pressured.state.round!!, "player-2", "raise")
        appendAction(pressured.state.round!!, "player-1", "raise")

        val pressuredActions = (1..150).map { invokeDecideBotDecision(pressured, pressuredBot) }
        assertTrue(pressuredActions.all { it.legalActions.contains(it.chosenAction) })
        val pressuredPackRate = pressuredActions.count { it.chosenAction == "pack" } / 150.0
        assertTrue(
            pressuredPackRate > calmPackRate,
            "Expected higher pressure/raises to raise fold rate (calm=${"%.2f".format(calmPackRate)}, pressured=${"%.2f".format(pressuredPackRate)})",
        )

        // Heads-up rule across all variants: never pack; when both players are seen, always call show.
        listOf("classic", "ak47", "muflis", "flipper").forEach { variantId ->
            val headsUp = roundService(config = testGameConfig(variantId), randomSource = org.teenpatti.server.common.AppRandomSource())
            headsUp.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            headsUp.state.round!!.status = "active"
            setActivePlayer(headsUp, "public-bot-1")
            val bot = seat(headsUp, "public-bot-1")
            bot.seen = true
            seat(headsUp, "player-1").seen = true
            setSeatCards(bot, card("2", "spades"), card("5", "hearts"), card("7", "clubs"))
            repeat(20) {
                assertEquals("show", invokeDecideBotDecision(headsUp, bot).chosenAction, "Expected heads-up bot in $variantId to always show")
            }

            // While opponent is still blind, show is locked and bot must still never pack.
            seat(headsUp, "player-1").seen = false
            repeat(20) {
                val action = invokeDecideBotDecision(headsUp, bot).chosenAction
                assertNotEquals("pack", action, "Heads-up bot in $variantId must never pack while opponent is blind")
                assertNotEquals("show", action, "Heads-up bot in $variantId must not show while opponent is blind")
            }
        }
    }

    @Test
    fun flipperSeenBotPacksHighCardMultiwayAndShowsHeadsUp() {
        listOf(
            listOf(card("K", "spades"), card("6", "hearts"), card("9", "clubs")) to card("Q", "diamonds"),
            listOf(card("A", "spades"), card("6", "hearts"), card("9", "clubs")) to card("Q", "diamonds"),
        ).forEach { (cards, flipperCard) ->
            val multiway = roundService(config = testGameConfig("flipper"))
            multiway.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            multiway.state.round!!.status = "active"
            setActivePlayer(multiway, "public-bot-1")
            val multiwayBot = seat(multiway, "public-bot-1")
            multiwayBot.seen = true
            seat(multiway, "player-1").seen = true
            seat(multiway, "player-2").seen = true
            setSeatCards(multiwayBot, *cards.toTypedArray())
            multiwayBot.reserveCards = mutableListOf(flipperCard)

            assertEquals("pack", invokeDecideBotDecision(multiway, multiwayBot).chosenAction)

            val headsUp = roundService(config = testGameConfig("flipper"))
            headsUp.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            headsUp.state.round!!.status = "active"
            setActivePlayer(headsUp, "public-bot-1")
            val headsUpBot = seat(headsUp, "public-bot-1")
            headsUpBot.seen = true
            seat(headsUp, "player-1").seen = true
            setSeatCards(headsUpBot, *cards.toTypedArray())
            headsUpBot.reserveCards = mutableListOf(flipperCard)

            assertEquals("show", invokeDecideBotDecision(headsUp, headsUpBot).chosenAction)
        }
    }

    @Test
    fun flipperSeenBotUsesActivatedFlipperCombination() {
        val service = roundService(config = testGameConfig("flipper"))
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(bot, card("2", "diamonds"), card("7", "hearts"), card("Q", "hearts"))
        bot.reserveCards = mutableListOf(card("Q", "spades"))
        setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
        setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("8", "clubs"))

        val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("flipper"))
        assertEquals("Pair", evaluation.label)
        assertEquals("sideshow", invokeDecideBotDecision(service, bot).chosenAction)
    }

    @Test
    fun flipperSeenBotPairAndMadeHandPolicies() {
        listOf(
            Triple(
                listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")),
                card("4", "diamonds"),
                "Pair" to "sideshow",
            ),
            Triple(
                listOf(card("8", "hearts"), card("9", "clubs"), card("10", "diamonds")),
                card("3", "spades"),
                "Sequence" to "chaal",
            ),
            Triple(
                listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")),
                card("4", "clubs"),
                "Color" to "chaal",
            ),
            Triple(
                listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")),
                card("3", "clubs"),
                "Pure Sequence" to "chaal",
            ),
            Triple(
                listOf(card("A", "spades"), card("A", "hearts"), card("7", "clubs")),
                card("A", "diamonds"),
                "Trail" to "chaal",
            ),
        ).forEach { (cards, flipperCard, expected) ->
            val (expectedLabel, expectedAction) = expected
            val service = roundService(config = testGameConfig("flipper"), randomSource = SequenceRandomSource(0.2))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            bot.reserveCards = mutableListOf(flipperCard)
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
            setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("8", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("flipper"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
        listOf(
            Triple(
                listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")),
                card("3", "clubs"),
                "Pure Sequence" to "raise",
            ),
            Triple(
                listOf(card("A", "spades"), card("A", "hearts"), card("7", "clubs")),
                card("A", "diamonds"),
                "Trail" to "raise",
            ),
        ).forEach { (cards, flipperCard, expected) ->
            val (expectedLabel, expectedAction) = expected
            val service = roundService(config = testGameConfig("flipper"), randomSource = SequenceRandomSource(0.8))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            bot.reserveCards = mutableListOf(flipperCard)
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
            setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("8", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("flipper"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun flipperSeenBotRetriesSideShowAfterDenyAndChaalsAfterWin() {
        val service = roundService(config = testGameConfig("flipper"))
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(bot, card("9", "hearts"), card("9", "clubs"), card("2", "spades"))
        bot.reserveCards = mutableListOf(card("4", "diamonds"))

        bot.lastAction = org.teenpatti.server.game.LastAction("sideshow-denied", 100, "2026-01-01T00:00:00Z")
        assertEquals("sideshow", invokeDecideBotDecision(service, bot).chosenAction)

        val wonResult = org.teenpatti.server.game.SideShowResult()
        wonResult.winnerId = bot.id
        wonResult.loserId = "player-2"
        wonResult.requesterId = bot.id
        wonResult.targetId = "player-2"
        wonResult.status = "accepted"
        service.state.round!!.recentSideShowResult = wonResult
        bot.lastAction = org.teenpatti.server.game.LastAction("sideshow-requested", 100, "2026-01-01T00:00:01Z")

        assertEquals("chaal", invokeDecideBotDecision(service, bot).chosenAction)

        bot.lastAction = org.teenpatti.server.game.LastAction("chaal", 100, "2026-01-01T00:00:02Z")
        assertEquals("sideshow", invokeDecideBotDecision(service, bot).chosenAction)
    }

    @Test
    fun flipperSideShowRevealsBlueCardToParticipants() {
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        val requester = seat(service, "player-1")
        val target = seat(service, "player-2")
        requester.seen = true
        target.seen = true
        setSeatCards(requester, card("2", "diamonds"), card("7", "hearts"), card("Q", "hearts"))
        requester.reserveCards = mutableListOf(card("Q", "spades"))
        setSeatCards(target, card("A", "spades"), card("K", "hearts"), card("9", "clubs"))
        target.reserveCards = mutableListOf(card("4", "diamonds"))

        round.pendingSideShow = sideShow(requester.id, requester.name, target.id, target.name)
        service.performAction(target.id, "sideshow_accept", emptyMap())

        val result = round.recentSideShowResult!!
        val requesterReveal = result.reveals.first { it.playerId == requester.id }
        val targetReveal = result.reveals.first { it.playerId == target.id }
        assertNotNull(requesterReveal.flipperCard)
        assertEquals("Q", requesterReveal.flipperCard!!.rank)
        assertNotNull(targetReveal.flipperCard)
        assertEquals("4", targetReveal.flipperCard!!.rank)

        @Suppress("UNCHECKED_CAST")
        val requesterView = service.getTableState(requester.id)["round"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val requesterSeats = requesterView["seats"] as List<Map<String, Any?>>
        @Suppress("UNCHECKED_CAST")
        val targetSeatPayload = requesterSeats.first { it["id"] == target.id }
        @Suppress("UNCHECKED_CAST")
        val targetFlipper = targetSeatPayload["flipperCard"] as Map<String, Any?>
        assertEquals(false, targetFlipper["hidden"])
        assertEquals("4", targetFlipper["rank"])

        @Suppress("UNCHECKED_CAST")
        val targetView = service.getTableState(target.id)["round"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val targetSeats = targetView["seats"] as List<Map<String, Any?>>
        @Suppress("UNCHECKED_CAST")
        val requesterSeatPayload = targetSeats.first { it["id"] == requester.id }
        @Suppress("UNCHECKED_CAST")
        val requesterFlipper = requesterSeatPayload["flipperCard"] as Map<String, Any?>
        assertEquals(false, requesterFlipper["hidden"])
        assertEquals("Q", requesterFlipper["rank"])
    }

    @Test
    fun headsUpSeenBotChoosesShowWhenRaiseIsNotAffordable() {
        val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val botSeat = seat(service, "public-bot-1")
        botSeat.seen = true
        seat(service, "player-1").seen = true
        botSeat.balance = 2_500
        service.state.round!!.potAmount = 4_000
        setSeatCards(botSeat, card("A", "spades"), card("A", "hearts"), card("K", "clubs"))

        val actions = (1..100).map { invokeDecideBotDecision(service, botSeat) }
        assertTrue(actions.all { it.legalActions.contains(it.chosenAction) })
        assertTrue(actions.none { it.chosenAction == "raise" })
        assertTrue(actions.any { it.chosenAction == "show" })
    }

    @Test
    fun classicAceHighStaysInMoreOftenThanLowHighCardAndRespectsKicker() {
        fun packRate(cards: List<org.teenpatti.server.game.Card>): Double {
            val service = roundService(randomSource = org.teenpatti.server.common.AppRandomSource())
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            val samples = 200
            return (1..samples).count { invokeDecideBotDecision(service, bot).chosenAction == "pack" }.toDouble() / samples
        }

        val lowPackRate = packRate(listOf(card("7", "spades"), card("5", "hearts"), card("2", "clubs")))
        val aqPackRate = packRate(listOf(card("A", "spades"), card("Q", "hearts"), card("7", "clubs")))
        assertTrue(
            aqPackRate < lowPackRate,
            "Expected A-Q-7 (pack=${"%.2f".format(aqPackRate)}) to stay in more often than 7-5-2 (pack=${"%.2f".format(lowPackRate)})",
        )
    }

    @Test
    fun strongSeenBotAcceptsSideShow() {
        val service = roundService()
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
                participant("player-2", "Bravo"),
            ),
        )
        service.state.round!!.status = "active"
        val botSeat = seat(service, "public-bot-1")
        botSeat.seen = true
        setSeatCards(botSeat, card("A", "spades"), card("A", "hearts"), card("A", "diamonds"))
        appendAction(service.state.round!!, "player-1", "see")
        appendAction(service.state.round!!, "player-1", "chaal")
        service.state.round!!.pendingSideShow = sideShow("player-1", "Alpha", "public-bot-1", "Guest_100001")

        assertEquals("sideshow_accept", invokeDecideBotPendingSideShowDecision(service, botSeat).chosenAction)
    }

    @Test
    fun weakSeenBotDeniesSideShowAgainstStrongRange() {
        val service = roundService()
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
                participant("player-2", "Bravo"),
            ),
        )
        service.state.round!!.status = "active"
        val botSeat = seat(service, "public-bot-1")
        botSeat.seen = true
        setSeatCards(botSeat, card("2", "spades"), card("5", "hearts"), card("7", "clubs"))
        appendAction(service.state.round!!, "player-1", "see")
        appendAction(service.state.round!!, "player-1", "raise")
        service.state.round!!.pendingSideShow = sideShow("player-1", "Alpha", "public-bot-1", "Guest_100001")

        assertEquals("sideshow_deny", invokeDecideBotPendingSideShowDecision(service, botSeat).chosenAction)
    }

    @Test
    fun settlementTracksBootWinCommissionAndDealerTip() {
        val settlement = Engine.calculateSettlement(10_000, 2_000, 5, 10, 500)

        assertEquals(2_000, settlement.bootContributionTotal)
        assertEquals(0, settlement.bootCommission)
        assertEquals(1_000, settlement.winCommission)
        assertEquals(9_000, settlement.winnerReceivableBeforeTip)
        assertEquals(500, settlement.dealerTip)
        assertEquals(1_500, settlement.casinoCommissionTotal)
        assertEquals(8_500, settlement.payout)
    }

    @Test
    fun openingStakeFollowsBootAmountWhenBootIsBelowConfiguredMinStake() {
        val config =
            testGameConfig("classic").apply {
                bootAmount = 100
                minStake = 1000
            }
        val service = roundService(config = config)

        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "player-1")

        assertEquals(100, service.state.round!!.currentStake)
        service.performAction("player-1", "blind", emptyMap())
        assertEquals(200, seat(service, "player-1").totalContributed)
        assertEquals(300, service.state.round!!.potAmount)
    }

    @Test
    fun classicSequenceRankingPrefersAkqThenA23ThenKqj() {
        val config = testGameConfig("classic")

        val akq =
            Engine.evaluateHand(
                listOf(card("A", "spades"), card("K", "hearts"), card("Q", "clubs")),
                config,
                emptySet(),
            )
        val a23 =
            Engine.evaluateHand(
                listOf(card("A", "spades"), card("2", "hearts"), card("3", "clubs")),
                config,
                emptySet(),
            )
        val kqj =
            Engine.evaluateHand(
                listOf(card("K", "spades"), card("Q", "hearts"), card("J", "clubs")),
                config,
                emptySet(),
            )

        assertEquals("Sequence", akq.label)
        assertEquals("Sequence", a23.label)
        assertEquals("Sequence", kqj.label)
        assertTrue(Engine.compareEvaluations(akq, a23, config) > 0)
        assertTrue(Engine.compareEvaluations(a23, kqj, config) > 0)
    }

    @Test
    fun ak47WildcardsResolveToBestPossibleHand() {
        val config = testGameConfig("ak47")

        val evaluation =
            Engine.evaluateHand(
                listOf(card("A", "spades"), card("9", "hearts"), card("9", "clubs")),
                config,
                emptySet(),
            )

        assertEquals("Trail", evaluation.label)
        assertEquals(listOf(9), evaluation.ranks)
    }

    @Test
    fun humanWinnerSettlesImmediatelyWithoutDealerTipPrompt() {
        val service = roundService(tableType = "private_room")
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"
        service.state.round!!.activePlayerIndex = 0

        service.performAction("player-1", "pack", emptyMap())

        assertEquals("player-2", service.state.round!!.result!!.winnerId)
        assertEquals(1_800, service.state.round!!.result!!.payout)
        assertEquals(0, service.state.round!!.result!!.dealerTip)
        assertNull(service.state.round!!.dealerTipState)
        assertNotNull(service.state.round!!.settledAt)
    }

    @Test
    fun midGameDealerTipDeductsFromPlayerBalance() {
        val service = roundService(tableType = "private_room")
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"
        service.state.round!!.activePlayerIndex = 0

        val balanceBefore = service.state.round!!.seats[0].balance
        assertEquals(100, service.quoteDebitForAction("player-1", "dealer_tip", mapOf("amount" to 100)))
        service.performAction("player-1", "dealer_tip", mapOf("amount" to 100))

        assertEquals(balanceBefore - 100, service.state.round!!.seats[0].balance)
    }

    @Test
    fun dealerTipQuoteReturnsZeroForSkippedTip() {
        val service = roundService(tableType = "private_room")
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))

        assertEquals(0, service.quoteDebitForAction("player-1", "dealer_tip", mapOf("amount" to 0)))
    }

    @Test
    fun provablyFairDealIsDeterministicAndSensitiveToInputs() {
        val config = testGameConfig("classic")
        val participants =
            listOf(
                participant("p-1", "Alpha"),
                botParticipant("bot-1", "Bot", "raj"),
                participant("p-2", "Bravo"),
            )
        val seeds = listOf(playerSeed("p-1", clientSeed("Alpha")), playerSeed("p-2", clientSeed("Bravo")))

        val first = Engine.createRoundDeal(config, participants, "round-1", "server-seed-1", seeds)
        val second = Engine.createRoundDeal(config, participants, "round-1", "server-seed-1", seeds)
        val changed = Engine.createRoundDeal(config, participants, "round-2", "server-seed-1", seeds)

        assertEquals(first.provablyFair!!.deckHash, second.provablyFair!!.deckHash)
        assertEquals(first.openingPlayerIndex, second.openingPlayerIndex)
        assertEquals(handIds(first), handIds(second))
        assertNotEquals(first.provablyFair!!.deckHash, changed.provablyFair!!.deckHash)
        assertEquals(52, Engine.createDeck().map { it.id }.distinct().count())
    }

    @Test
    fun openingPlayerRotatesClockwiseEachRound() {
        val config = testGameConfig("classic")
        val service = roundService(config = config)
        val participants =
            listOf(
                participant("player-a", "A"),
                participant("player-b", "B"),
                participant("player-c", "C"),
                participant("player-d", "D"),
            )
        val expectedOpeners = listOf("player-a", "player-b", "player-c", "player-d", "player-a")

        expectedOpeners.forEachIndexed { roundNumber, expectedOpenerId ->
            service.startRound(participants, "round-$roundNumber")
            val round = service.state.round!!
            val opener = round.seats[round.activePlayerIndex]
            assertEquals(expectedOpenerId, opener.id, "Round ${roundNumber + 1} opener")
            round.status = "complete"
        }
    }

    @Test
    fun createRoundDealUsesExplicitOpeningPlayerIndex() {
        val config = testGameConfig("classic")
        val participants =
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("bot-1", "Bot One", "raj"),
                botParticipant("bot-2", "Bot Two", "captain"),
            )
        val seeds = listOf(playerSeed("player-1", clientSeed("Alpha")))

        val deal = Engine.createRoundDeal(config, participants, "round-1", "server-seed-1", seeds, 2)
        assertEquals(2, deal.openingPlayerIndex)
        assertEquals("bot-2", participants[deal.openingPlayerIndex].id)
    }

    @Test
    fun publicRoundProvablyFairStateHidesServerSeedUntilCompletion() {
        val config = testGameConfig("classic")
        val manager = publicManager(config = config)

        val joined = joinPublic(manager, "Alpha")
        val table = managedTable(manager, joined["tableId"] as String)

        val inProgress = table.service.getTableState(joined["playerId"] as String)
        @Suppress("UNCHECKED_CAST")
        val round = inProgress["round"] as Map<String, Any?>
        val provablyFair = round["provablyFair"] as ProvablyFairState

        assertNotNull(provablyFair.serverSeedHash)
        assertNull(provablyFair.serverSeed)

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.result = RoundResult()

        val completed = table.service.getTableState(joined["playerId"] as String)
        @Suppress("UNCHECKED_CAST")
        val completedRound = completed["round"] as Map<String, Any?>
        val completedProvablyFair = completedRound["provablyFair"] as ProvablyFairState

        assertEquals(table.service.state.round!!.provablyFair!!.serverSeed, completedProvablyFair.serverSeed)
    }

    @Test
    fun muflisReversesNormalHandRanking() {
        val config = testGameConfig("muflis")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        val lowHand = seat(service, "player-1")
        val highHand = seat(service, "player-2")
        setSeatCards(lowHand, card("2", "spades"), card("4", "hearts"), card("7", "clubs"))
        setSeatCards(highHand, card("A", "spades"), card("A", "hearts"), card("A", "diamonds"))

        assertTrue(Engine.compareSeatHands(lowHand, highHand, service.state.round!!, config) > 0)
    }

    @Test
    fun muflisReversesTieBreaksWithinTheSameCategory() {
        val config = testGameConfig("muflis")

        val lowerPair =
            Engine.evaluateHand(
                listOf(card("2", "spades"), card("2", "hearts"), card("3", "clubs")),
                config,
                emptySet(),
            )
        val higherPair =
            Engine.evaluateHand(
                listOf(card("A", "spades"), card("A", "hearts"), card("K", "clubs")),
                config,
                emptySet(),
            )

        assertEquals("Pair", lowerPair.label)
        assertEquals("Pair", higherPair.label)
        assertTrue(Engine.compareEvaluations(lowerPair, higherPair, config) > 0)
    }

    @Test
    fun flipperDealsThreeNormalCardsAndOnePrivateBlueCard() {
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))

        val round = service.state.round!!
        // Blue card is NOT a global wildcard — sharedJokerCards and wildcardRanks must be empty
        assertEquals(0, round.variantState!!.sharedJokerCards.size)
        assertEquals(0, round.variantState!!.wildcardRanks.size)
        round.seats.forEach { seat ->
            assertEquals(3, seat.cards.size)
            // Blue card is kept private (not in publicCards at deal time)
            assertEquals(0, seat.publicCards.size)
            assertEquals(1, seat.reserveCards.size)
        }
    }

    @Test
    fun flipperPackRevealsBluecardPubliclyButDoesNotAddSharedWildcard() {
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "player-1")

        val round = service.state.round!!
        val actor = seat(service, "player-1")
        actor.reserveCards = mutableListOf(card("9", "spades"))
        val wildcardCountBefore = round.variantState!!.wildcardRanks.size

        service.performAction("player-1", "pack", emptyMap())

        // Blue card is revealed publicly for transparency
        assertTrue(actor.publicCards.any { it.rank == "9" })
        // But it must NOT become a shared wildcard
        assertEquals(wildcardCountBefore, round.variantState!!.wildcardRanks.size)
        assertFalse(round.variantState!!.wildcardRanks.contains("9"))
    }

    // --- Flipper activation rule tests (examples from the spec) ---

    @Test
    fun flipperBlueCardInactiveWhenNoRankMatch() {
        // Spec example: A♠ K♥ 7♣ + Blue Q♦  →  Flipper inactive  →  High Card (A K 7)
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        val p1 = seat(service, "player-1")
        setSeatCards(p1, card("A", "spades"), card("K", "hearts"), card("7", "clubs"))
        p1.reserveCards = mutableListOf(card("Q", "diamonds"))

        val hand = Engine.evaluateSeatHand(p1, service.state.round!!, config)
        assertEquals("High Card", hand.label)
    }

    @Test
    fun flipperBlueCardActivatesWhenRankMatchesPair() {
        // Spec example: A♠ K♥ K♣ + Blue K♦  →  Flipper active  →  Trail (KKK) beats Pair
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        val p1 = seat(service, "player-1")
        setSeatCards(p1, card("A", "spades"), card("K", "hearts"), card("K", "clubs"))
        p1.reserveCards = mutableListOf(card("K", "diamonds"))

        val hand = Engine.evaluateSeatHand(p1, service.state.round!!, config)
        assertEquals("Trail", hand.label)
    }

    @Test
    fun flipperBlueCardActivatesTrailFromExistingPair() {
        // Spec example: A♠ A♥ 7♣ + Blue A♦  →  Flipper active  →  Trail (AAA)
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        val p1 = seat(service, "player-1")
        setSeatCards(p1, card("A", "spades"), card("A", "hearts"), card("7", "clubs"))
        p1.reserveCards = mutableListOf(card("A", "diamonds"))

        val hand = Engine.evaluateSeatHand(p1, service.state.round!!, config)
        assertEquals("Trail", hand.label)
    }

    @Test
    fun flipperBlueCardActivatesPairUpgradeKeepsBestThree() {
        // Spec example: 2♦ 7♥ Q♥ + Blue Q♠  →  Flipper active  →  Pair (QQ7)
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        val p1 = seat(service, "player-1")
        setSeatCards(p1, card("2", "diamonds"), card("7", "hearts"), card("Q", "hearts"))
        p1.reserveCards = mutableListOf(card("Q", "spades"))

        val hand = Engine.evaluateSeatHand(p1, service.state.round!!, config)
        assertEquals("Pair", hand.label)
        // The pair rank should be Q (12)
        assertEquals(12, hand.ranks[0])
    }

    @Test
    fun flipperWinnerResolvesCorrectlyAcrossAllPlayers() {
        // Round from the spec example table:
        // Player A: A♠ A♥ 7♣ + Blue A♦  → Trail AAA
        // Player B: K♠ K♦ 5♣ + Blue K♥  → Trail KKK
        // Player C: Q♠ 9♥ 9♣ + Blue 9♦  → Trail 999
        // Player D: A♠ K♥ 7♣ + Blue Q♦  → High Card (flipper inactive)
        // Winner: Player A (Trail AAA > KKK > 999 > High Card)
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-a", "PlayerA"),
                participant("player-b", "PlayerB"),
                participant("player-c", "PlayerC"),
                participant("player-d", "PlayerD"),
            ),
        )
        service.state.round!!.status = "active"

        val a = seat(service, "player-a")
        val b = seat(service, "player-b")
        val c = seat(service, "player-c")
        val d = seat(service, "player-d")

        setSeatCards(a, card("A", "spades"), card("A", "hearts"), card("7", "clubs"))
        a.reserveCards = mutableListOf(card("A", "diamonds"))

        setSeatCards(b, card("K", "spades"), card("K", "diamonds"), card("5", "clubs"))
        b.reserveCards = mutableListOf(card("K", "hearts"))

        setSeatCards(c, card("Q", "spades"), card("9", "hearts"), card("9", "clubs"))
        c.reserveCards = mutableListOf(card("9", "diamonds"))

        setSeatCards(d, card("A", "clubs"), card("K", "clubs"), card("7", "hearts"))
        d.reserveCards = mutableListOf(card("Q", "clubs"))

        val round = service.state.round!!
        val handA = Engine.evaluateSeatHand(a, round, config)
        val handB = Engine.evaluateSeatHand(b, round, config)
        val handC = Engine.evaluateSeatHand(c, round, config)
        val handD = Engine.evaluateSeatHand(d, round, config)

        assertEquals("Trail", handA.label)
        assertEquals("Trail", handB.label)
        assertEquals("Trail", handC.label)
        assertEquals("High Card", handD.label)

        // A (AAA=14) beats B (KKK=13) beats C (999=9) beats D
        assertTrue(Engine.compareEvaluations(handA, handB, config) > 0)
        assertTrue(Engine.compareEvaluations(handB, handC, config) > 0)
        assertTrue(Engine.compareEvaluations(handC, handD, config) > 0)

        val winner = Engine.resolveWinner(listOf(a, b, c, d), round, config)
        assertEquals("player-a", winner.id)
    }

    @Test
    fun flipperActiveCardEvaluatesWildcardCombinations() {
        val config = testGameConfig("flipper")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"

        // Suited connector cards A♠ K♠ Q♣ + Flipper Q♠ matching Q:
        // C(4,3) subset includes A♠ K♠ Q♠ forming Pure Sequence (A K Q in spades)
        val p1 = seat(service, "player-1")
        setSeatCards(p1, card("A", "spades"), card("K", "spades"), card("Q", "clubs"))
        p1.reserveCards = mutableListOf(card("Q", "spades"))

        val hand = Engine.evaluateSeatHand(p1, service.state.round!!, config)
        assertEquals("Pure Sequence", hand.label)
    }

    @Test
    fun jhanduBotStaysBlindUntilThreeJokersAreRevealedThenSees() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        assertFalse(bot.seen)

        service.state.round!!.variantState!!.revealedSharedJokerCount = 0
        assertEquals("blind", invokeDecideBotDecision(service, bot).chosenAction)

        service.state.round!!.variantState!!.revealedSharedJokerCount = 1
        assertEquals("blind", invokeDecideBotDecision(service, bot).chosenAction)

        service.state.round!!.variantState!!.revealedSharedJokerCount = 2
        assertEquals("blind", invokeDecideBotDecision(service, bot).chosenAction)

        service.state.round!!.variantState!!.revealedSharedJokerCount = 3
        assertEquals("see", invokeDecideBotDecision(service, bot).chosenAction)
    }

    @Test
    fun jhanduSeenBotPacksHighCardAfterThreeJokers() {
        val multiway = roundService(config = testGameConfig("jhandu"))
        multiway.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        multiway.state.round!!.status = "active"
        multiway.state.round!!.variantState!!.cycleNumber = 4
        multiway.state.round!!.variantState!!.showUnlocked = true
        multiway.state.round!!.variantState!!.revealedSharedJokerCount = 3
        multiway.state.round!!.variantState!!.forceBlindActive = false
        setActivePlayer(multiway, "public-bot-1")
        val multiwayBot = seat(multiway, "public-bot-1")
        multiwayBot.seen = true
        seat(multiway, "player-1").seen = true
        seat(multiway, "player-2").seen = true
        setSeatCards(multiwayBot, card("K", "spades"), card("6", "hearts"), card("9", "clubs"))

        assertEquals("pack", invokeDecideBotDecision(multiway, multiwayBot).chosenAction)

        val headsUp = roundService(config = testGameConfig("jhandu"))
        headsUp.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        headsUp.state.round!!.status = "active"
        headsUp.state.round!!.variantState!!.cycleNumber = 4
        headsUp.state.round!!.variantState!!.showUnlocked = true
        headsUp.state.round!!.variantState!!.revealedSharedJokerCount = 3
        headsUp.state.round!!.variantState!!.forceBlindActive = false
        setActivePlayer(headsUp, "public-bot-1")
        val headsUpBot = seat(headsUp, "public-bot-1")
        headsUpBot.seen = true
        seat(headsUp, "player-1").seen = true
        setSeatCards(headsUpBot, card("K", "spades"), card("6", "hearts"), card("9", "clubs"))

        assertEquals("show", invokeDecideBotDecision(headsUp, headsUpBot).chosenAction)
    }

    @Test
    fun jhanduSeenBotPairColorSequenceSideShowAndStrongHandsRaise() {
        listOf(
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("2", "spades")), "Pair", "sideshow"),
            Triple(listOf(card("2", "hearts"), card("6", "hearts"), card("9", "hearts")), "Color", "sideshow"),
            Triple(listOf(card("8", "hearts"), card("9", "clubs"), card("10", "diamonds")), "Sequence", "sideshow"),
            Triple(listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")), "Pure Sequence", "chaal"),
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("9", "diamonds")), "Trail", "chaal"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("jhandu"), randomSource = SequenceRandomSource(0.2))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            service.state.round!!.variantState!!.cycleNumber = 4
            service.state.round!!.variantState!!.showUnlocked = true
            service.state.round!!.variantState!!.revealedSharedJokerCount = 3
            service.state.round!!.variantState!!.forceBlindActive = false
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
            setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("8", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("jhandu"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
        listOf(
            Triple(listOf(card("8", "hearts"), card("9", "hearts"), card("10", "hearts")), "Pure Sequence", "raise"),
            Triple(listOf(card("9", "hearts"), card("9", "clubs"), card("9", "diamonds")), "Trail", "raise"),
        ).forEach { (cards, expectedLabel, expectedAction) ->
            val service = roundService(config = testGameConfig("jhandu"), randomSource = SequenceRandomSource(0.8))
            service.startRound(
                listOf(
                    participant("player-1", "Alpha"),
                    participant("player-2", "Bravo"),
                    botParticipant("public-bot-1", "Guest_100001", "raj"),
                ),
            )
            service.state.round!!.status = "active"
            service.state.round!!.variantState!!.cycleNumber = 4
            service.state.round!!.variantState!!.showUnlocked = true
            service.state.round!!.variantState!!.revealedSharedJokerCount = 3
            service.state.round!!.variantState!!.forceBlindActive = false
            setActivePlayer(service, "public-bot-1")
            val bot = seat(service, "public-bot-1")
            bot.seen = true
            seat(service, "player-1").seen = true
            seat(service, "player-2").seen = true
            setSeatCards(bot, *cards.toTypedArray())
            setSeatCards(seat(service, "player-1"), card("3", "spades"), card("5", "diamonds"), card("7", "clubs"))
            setSeatCards(seat(service, "player-2"), card("4", "spades"), card("6", "diamonds"), card("8", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            val evaluation = org.teenpatti.server.game.Engine.evaluateSeatHand(bot, service.state.round!!, testGameConfig("jhandu"))
            assertEquals(expectedLabel, evaluation.label)
            assertEquals(expectedAction, decision.chosenAction)
        }
    }

    @Test
    fun jhanduSeenBotRetriesSideShowAfterWinThenShowsHeadsUp() {
        val service = roundService(config = testGameConfig("jhandu"))
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
            ),
        )
        service.state.round!!.status = "active"
        service.state.round!!.variantState!!.cycleNumber = 4
        service.state.round!!.variantState!!.showUnlocked = true
        service.state.round!!.variantState!!.revealedSharedJokerCount = 3
        service.state.round!!.variantState!!.forceBlindActive = false
        setActivePlayer(service, "public-bot-1")
        val bot = seat(service, "public-bot-1")
        bot.seen = true
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        setSeatCards(bot, card("9", "hearts"), card("9", "clubs"), card("2", "spades"))

        val wonResult = org.teenpatti.server.game.SideShowResult()
        wonResult.winnerId = bot.id
        wonResult.loserId = "player-2"
        wonResult.requesterId = bot.id
        wonResult.targetId = "player-2"
        wonResult.status = "accepted"
        service.state.round!!.recentSideShowResult = wonResult

        assertEquals("sideshow", invokeDecideBotDecision(service, bot).chosenAction)

        val headsUp = roundService(config = testGameConfig("jhandu"))
        headsUp.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        headsUp.state.round!!.status = "active"
        headsUp.state.round!!.variantState!!.cycleNumber = 4
        headsUp.state.round!!.variantState!!.showUnlocked = true
        headsUp.state.round!!.variantState!!.revealedSharedJokerCount = 3
        headsUp.state.round!!.variantState!!.forceBlindActive = false
        setActivePlayer(headsUp, "public-bot-1")
        val headsUpBot = seat(headsUp, "public-bot-1")
        headsUpBot.seen = true
        seat(headsUp, "player-1").seen = true
        setSeatCards(headsUpBot, card("9", "hearts"), card("9", "clubs"), card("2", "spades"))

        assertEquals("show", invokeDecideBotDecision(headsUp, headsUpBot).chosenAction)
    }

    @Test
    fun jhanduAllowsSeeDuringFirstCycleAndRevealsFirstSharedJoker() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        setActivePlayer(service, "player-1")

        service.performAction("player-1", "see", emptyMap())
        assertTrue(seat(service, "player-1").seen)
        assertTrue(service.state.round!!.variantState!!.forceBlindActive)

        service.performAction("player-1", "chaal", emptyMap())
        service.performAction("player-2", "blind", emptyMap())
        service.performAction("player-3", "blind", emptyMap())

        assertEquals(1, service.state.round!!.variantState!!.cycleNumber)
        assertEquals(1, service.state.round!!.variantState!!.revealedSharedJokerCount)
        assertFalse(service.state.round!!.variantState!!.forceBlindActive)
    }

    @Test
    fun jhanduRevealsSharedJokersAcrossThreeCycles() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        service.state.round!!.variantState!!.sharedJokerCards = mutableListOf(
            card("7", "spades"),
            card("8", "hearts"),
            card("9", "diamonds"),
        )
        setActivePlayer(service, "player-1")

        repeat(3) {
            service.performAction("player-1", "blind", emptyMap())
            service.performAction("player-2", "blind", emptyMap())
            service.performAction("player-3", "blind", emptyMap())
        }

        val variantState = service.state.round!!.variantState!!
        assertEquals(3, variantState.cycleNumber)
        assertEquals(3, variantState.revealedSharedJokerCount)
        assertEquals(3, variantState.wildcardRanks.size)
    }

    @Test
    fun jhanduKeepsShowLockedUntilAllActivePlayersAreSeen() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        service.state.round!!.status = "active"
        val round = service.state.round!!
        round.variantState!!.cycleNumber = 4
        round.variantState!!.showUnlocked = true
        round.variantState!!.forceBlindActive = false

        val first = seat(service, "player-1")
        val second = seat(service, "player-2")
        first.seen = true
        second.seen = false
        setActivePlayer(service, first.id)

        val error = assertThrows(IllegalStateException::class.java) {
            service.performAction(first.id, "show", emptyMap())
        }

        assertEquals("Show is only allowed when two players remain.", error.message)
    }

    @Test
    fun jhanduLastUnseenPlayerCanStillChooseSee() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        round.variantState!!.cycleNumber = 4
        round.variantState!!.showUnlocked = true
        round.variantState!!.forceBlindActive = false

        val third = seat(service, "player-3")
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        third.seen = false
        setActivePlayer(service, third.id)

        service.performAction(third.id, "see", emptyMap())

        assertTrue(third.seen)
    }

    @Test
    fun jhanduAllowsSideshowWhenPreviousPlayerHasSeen() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        round.variantState!!.cycleNumber = 4
        round.variantState!!.showUnlocked = true
        round.variantState!!.forceBlindActive = false

        val first = seat(service, "player-1")
        val second = seat(service, "player-2")
        val third = seat(service, "player-3")
        first.seen = false
        second.seen = true
        third.seen = true
        setSeatCards(first, card("2", "spades"), card("3", "hearts"), card("5", "clubs"))
        setSeatCards(second, card("9", "hearts"), card("9", "clubs"), card("2", "diamonds"))
        setSeatCards(third, card("A", "spades"), card("A", "hearts"), card("K", "clubs"))
        setActivePlayer(service, third.id)

        @Suppress("UNCHECKED_CAST")
        val roundView = service.getTableState(third.id)["round"] as Map<String, Any?>
        assertTrue((roundView["viewerLegalActions"] as List<*>).contains("sideshow"))

        service.performAction(third.id, "sideshow", emptyMap())

        assertTrue(first.packed || second.packed || third.packed)
        assertNotNull(round.recentSideShowResult)
        assertNull(round.pendingSideShow)
    }

    @Test
    fun jhanduAutoSeesLastBlindPlayerAfterExtraTurn() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        round.variantState!!.cycleNumber = 4
        round.variantState!!.showUnlocked = true
        round.variantState!!.forceBlindActive = false

        val third = seat(service, "player-3")
        seat(service, "player-1").seen = true
        seat(service, "player-2").seen = true
        third.seen = false
        setActivePlayer(service, third.id)

        service.performAction(third.id, "blind", emptyMap())

        assertTrue(third.seen)
        assertNull(round.variantState!!.pendingAutoSeePlayerId)
    }

    @Test
    fun jhanduAutoAcceptsSideShow() {
        val config = testGameConfig("jhandu")
        val service = roundService(config = config)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        round.variantState!!.cycleNumber = 4
        round.variantState!!.showUnlocked = true
        round.variantState!!.forceBlindActive = false

        val first = seat(service, "player-1")
        val second = seat(service, "player-2")
        first.seen = true
        second.seen = true

        round.pendingSideShow = sideShow(first.id, first.name, second.id, second.name)
        val denyError = assertThrows(IllegalStateException::class.java) {
            service.performAction(second.id, "sideshow_deny", emptyMap())
        }
        assertEquals("This variant requires the side show to be accepted.", denyError.message)

        setSeatCards(first, card("2", "spades"), card("3", "hearts"), card("5", "clubs"))
        setSeatCards(second, card("A", "spades"), card("A", "hearts"), card("K", "clubs"))
        service.performAction(second.id, "sideshow_accept", emptyMap())

        assertTrue(first.packed || second.packed)
        assertNotNull(round.recentSideShowResult)
    }

    @Test
    fun acceptedSideShowShowsShowdownOnlyToParticipantsAndPausesNextTurn() {
        val clock = FixedClock()
        val scheduler = ManualScheduler()
        val service = roundService(clock = clock, scheduler = scheduler)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        val requester = seat(service, "player-1")
        val target = seat(service, "player-2")
        val observer = seat(service, "player-3")
        requester.seen = true
        target.seen = true
        setSeatCards(requester, card("A", "spades"), card("A", "hearts"), card("A", "clubs"))
        setSeatCards(target, card("K", "spades"), card("Q", "hearts"), card("9", "clubs"))

        round.pendingSideShow = sideShow(requester.id, requester.name, target.id, target.name)
        val acceptedAtMs = clock.now().toEpochMilli()
        service.performAction(target.id, "sideshow_accept", emptyMap())

        @Suppress("UNCHECKED_CAST")
        val observerRound = service.getTableState(observer.id)["round"] as Map<String, Any?>
        assertNull(observerRound["sideShowResult"])
        assertNull(observerRound["sideShowOutcome"])

        @Suppress("UNCHECKED_CAST")
        val requesterRound = service.getTableState(requester.id)["round"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val sideShowPayload = requesterRound["sideShowResult"] as Map<String, Any?>
        assertEquals(requester.id, sideShowPayload["winnerId"])
        assertEquals(target.id, sideShowPayload["loserId"])
        assertEquals(true, sideShowPayload["viewerIsParticipant"])
        assertNotNull(sideShowPayload["showdownEndsAt"])
        val showdownDurationMs = (sideShowPayload["showdownDurationMs"] as Number).toLong()
        assertTrue(showdownDurationMs > 0L)

        @Suppress("UNCHECKED_CAST")
        val targetRound = service.getTableState(target.id)["round"] as Map<String, Any?>
        assertNotNull(targetRound["sideShowResult"])

        @Suppress("UNCHECKED_CAST")
        val reveals = sideShowPayload["reveals"] as List<Map<String, Any?>>
        assertEquals(2, reveals.size)
        val requesterReveal = reveals.first { it["playerId"] == requester.id }
        val targetReveal = reveals.first { it["playerId"] == target.id }
        assertEquals("Trail", requesterReveal["handLabel"])
        assertEquals("High Card", targetReveal["handLabel"])
        assertEquals(3, (requesterReveal["cards"] as List<*>).size)
        assertEquals(3, (targetReveal["cards"] as List<*>).size)

        val turnStartedMs = Instant.parse(round.turnStartedAt!!).toEpochMilli()
        assertEquals(acceptedAtMs + showdownDurationMs, turnStartedMs)
    }

    @Test
    fun sideShowPauseFreezesObserversUntilWindowClosesAndResumesAfter() {
        val clock = MutableClock()
        val scheduler = CapturingScheduler()
        val service = roundService(clock = clock, scheduler = scheduler)
        val emittedEvents = mutableListOf<String>()
        service.registerListener { emittedEvents.add(it.type) }
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        val requester = seat(service, "player-1")
        val target = seat(service, "player-2")
        val observer = seat(service, "player-3")
        requester.seen = true
        target.seen = true
        setSeatCards(requester, card("A", "spades"), card("A", "hearts"), card("A", "clubs"))
        setSeatCards(target, card("K", "spades"), card("Q", "hearts"), card("9", "clubs"))

        round.pendingSideShow = sideShow(requester.id, requester.name, target.id, target.name)
        service.performAction(target.id, "sideshow_accept", emptyMap())

        // During the 10s showdown window, observer sees a stale paused table without leaking the outcome.
        @Suppress("UNCHECKED_CAST")
        val observerRound = service.getTableState(observer.id)["round"] as Map<String, Any?>
        assertNull(observerRound["sideShowResult"])
        assertNull(observerRound["sideShowOutcome"])
        assertEquals("active", observerRound["status"])
        assertNull(observerRound["activePlayerId"])
        assertNull(observerRound["turnStartedAt"])
        assertNull(observerRound["turnDeadlineAt"])
        assertEquals(emptyList<String>(), observerRound["viewerLegalActions"])
        @Suppress("UNCHECKED_CAST")
        val observerPause = observerRound["sideShowPause"] as Map<String, Any?>
        assertEquals(true, observerPause["active"])
        assertEquals(false, observerPause["viewerIsParticipant"])
        assertNull(observerPause["winnerId"])
        assertNull(observerPause["loserId"])
        assertNull(observerPause["cards"])
        assertEquals("Alpha and Bravo are comparing cards.", observerRound["message"])

        @Suppress("UNCHECKED_CAST")
        val observerSeats = observerRound["seats"] as List<Map<String, Any?>>
        val observerViewOfTarget = observerSeats.first { it["id"] == target.id }
        assertEquals(false, observerViewOfTarget["packed"])
        assertEquals(false, observerViewOfTarget["eliminatedBySideshow"])
        assertTrue(observerSeats.all { it["isTurn"] == false })
        @Suppress("UNCHECKED_CAST")
        val remainingDuringPause = observerRound["remainingPlayers"] as List<String>
        assertTrue(remainingDuringPause.contains(target.id))

        // Gameplay actions are rejected while the side show window is open.
        val pauseError = assertThrows(IllegalStateException::class.java) {
            service.performAction(observer.id, "blind", emptyMap())
        }
        assertEquals("Side show in progress. Please wait.", pauseError.message)

        // Participants also see sideShowPause.active == true and cannot act early.
        @Suppress("UNCHECKED_CAST")
        val requesterRound = service.getTableState(requester.id)["round"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val requesterPause = requesterRound["sideShowPause"] as Map<String, Any?>
        assertEquals(true, requesterPause["active"])
        assertEquals(true, requesterPause["viewerIsParticipant"])
        assertEquals(emptyList<String>(), requesterRound["viewerLegalActions"])

        // Advance clock past the 10s showdown window and run scheduled resume event.
        val showdownDurationMs = (requesterPause["durationMs"] as Number).toLong()
        clock.advanceMillis(showdownDurationMs)
        scheduler.runLast()

        assertTrue(emittedEvents.contains("sideshow_resumed"))

        // Observer now sees the unmasked outcome and resumed game.
        @Suppress("UNCHECKED_CAST")
        val resumedObserverRound = service.getTableState(observer.id)["round"] as Map<String, Any?>
        assertNull(resumedObserverRound["sideShowPause"])
        assertNull(resumedObserverRound["sideShowResult"])
        @Suppress("UNCHECKED_CAST")
        val sideShowOutcome = resumedObserverRound["sideShowOutcome"] as Map<String, Any?>
        assertEquals(requester.id, sideShowOutcome["winnerId"])
        assertEquals("Alpha", sideShowOutcome["winnerName"])
        assertEquals(target.id, sideShowOutcome["loserId"])
        assertEquals("Bravo", sideShowOutcome["loserName"])
        assertNull(sideShowOutcome["cards"])
        @Suppress("UNCHECKED_CAST")
        val resumedObserverSeats = resumedObserverRound["seats"] as List<Map<String, Any?>>
        val resumedTargetSeat = resumedObserverSeats.first { it["id"] == target.id }
        assertEquals(true, resumedTargetSeat["packed"])
        assertEquals(true, resumedTargetSeat["eliminatedBySideshow"])
        assertTrue(resumedObserverSeats.any { it["isTurn"] == true })
        assertNotNull(resumedObserverRound["activePlayerId"])
        assertNotNull(resumedObserverRound["turnDeadlineAt"])
    }

    @Test
    fun sideShowEndingRoundStaysPausedForObserversUntilWindowCloses() {
        val clock = MutableClock()
        val scheduler = CapturingScheduler()
        val service = roundService(clock = clock, scheduler = scheduler)
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                participant("player-3", "Charlie"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        val requester = seat(service, "player-1")
        val target = seat(service, "player-2")
        val observer = seat(service, "player-3")
        observer.packed = true
        requester.seen = true
        target.seen = true
        setSeatCards(requester, card("A", "spades"), card("A", "hearts"), card("A", "clubs"))
        setSeatCards(target, card("K", "spades"), card("Q", "hearts"), card("9", "clubs"))

        round.pendingSideShow = sideShow(requester.id, requester.name, target.id, target.name)
        service.performAction(target.id, "sideshow_accept", emptyMap())

        // Internal round is complete, but observer still sees stale active paused table.
        assertEquals("complete", round.status)
        @Suppress("UNCHECKED_CAST")
        val observerRound = service.getTableState(observer.id)["round"] as Map<String, Any?>
        assertEquals("active", observerRound["status"])
        assertNull(observerRound["winnerId"])
        assertNull(observerRound["result"])
        @Suppress("UNCHECKED_CAST")
        val observerPause = observerRound["sideShowPause"] as Map<String, Any?>
        assertEquals(true, observerPause["active"])
        @Suppress("UNCHECKED_CAST")
        val observerSeats = observerRound["seats"] as List<Map<String, Any?>>
        val observerViewOfRequester = observerSeats.first { it["id"] == requester.id }
        @Suppress("UNCHECKED_CAST")
        val reqCards = observerViewOfRequester["cards"] as List<*>
        assertTrue(reqCards.isNotEmpty())

        // Once the window expires, observer transitions to complete and sees the result.
        val showdownDurationMs = (observerPause["durationMs"] as Number).toLong()
        clock.advanceMillis(showdownDurationMs)
        scheduler.runLast()

        @Suppress("UNCHECKED_CAST")
        val afterObserverRound = service.getTableState(observer.id)["round"] as Map<String, Any?>
        assertNull(afterObserverRound["sideShowPause"])
        assertEquals("complete", afterObserverRound["status"])
        assertEquals(requester.id, afterObserverRound["winnerId"])
        assertNotNull(afterObserverRound["result"])
    }

    @Test
    fun humanPackDoesNotEndRoundEarlyWhenMoreThanTwoBotsRemainAndBotsShowAtTwo() {
        val clock = MutableClock()
        val scheduler = CapturingScheduler()
        val service = roundService(clock = clock, scheduler = scheduler)
        service.startRound(
            listOf(
                participant("player-1", "Human"),
                botParticipant("bot-1", "Bot One", "raj"),
                botParticipant("bot-2", "Bot Two", "captain"),
                botParticipant("bot-3", "Bot Three", "maya"),
            ),
        )
        val round = service.state.round!!
        round.status = "active"
        round.activePlayerIndex = 0
        setSeatCards(seat(service, "bot-1"), card("A", "spades"), card("A", "hearts"), card("K", "clubs"))
        setSeatCards(seat(service, "bot-2"), card("Q", "spades"), card("J", "hearts"), card("9", "clubs"))
        setSeatCards(seat(service, "bot-3"), card("2", "spades"), card("5", "hearts"), card("7", "clubs"))

        // Human packs with 3 bots still active -> game must stay active (no premature showdown).
        service.performAction("player-1", "pack", emptyMap())
        assertEquals("active", round.status)
        assertNull(round.result)
        assertEquals(3, Engine.getActiveSeats(round).size)

        // Running bot-1's turn with 3 bots left must NOT trigger finishBotsOnlyShowdown.
        scheduler.runLast()
        assertEquals("active", round.status)

        // Pack bot-3 so only 2 bots remain active; pack itself must not synchronously end the round.
        round.activePlayerIndex = 3
        service.performAction("bot-3", "pack", emptyMap())
        assertEquals("active", round.status)
        assertEquals(2, Engine.getActiveSeats(round).size)

        // While either remaining bot is still unseen, auto-show must NOT fire.
        seat(service, "bot-1").seen = true
        seat(service, "bot-2").seen = false
        scheduler.runLast()
        assertEquals("active", round.status)

        // Both bots are seen, but pot is below the rolled target threshold -> bots keep playing naturally.
        seat(service, "bot-1").seen = true
        seat(service, "bot-2").seen = true
        round.botsOnlyShowdownPotPercent = 70
        val belowTargetPot = (service.state.config.maxPotAmount * 60) / 100
        seat(service, "bot-1").totalContributed += belowTargetPot - round.potAmount
        round.potAmount = belowTargetPot
        scheduler.runLast()
        assertEquals("active", round.status)

        // Once pot reaches the target percent (70%) and both bots are seen, the next bot's turn performs a Show.
        val atTargetPot = (service.state.config.maxPotAmount * 70) / 100
        seat(service, "bot-1").totalContributed += atTargetPot - round.potAmount
        round.potAmount = atTargetPot
        scheduler.runLast()
        assertEquals("complete", round.status)
        assertNotNull(round.result)
        assertEquals("bot-1", round.result!!.winnerId)
    }

    @Test
    fun humanPackWithTwoBotsRemainingDefersShowUntilBotTurn() {
        val clock = MutableClock()
        val scheduler = CapturingScheduler()
        val service = roundService(clock = clock, scheduler = scheduler)
        service.startRound(
            listOf(
                participant("player-1", "Human"),
                botParticipant("bot-1", "Bot One", "raj"),
                botParticipant("bot-2", "Bot Two", "captain"),
            ),
        )
        val round = service.state.round!!
        round.status = "active"
        round.activePlayerIndex = 0
        setSeatCards(seat(service, "bot-1"), card("A", "spades"), card("K", "spades"), card("Q", "spades"))
        setSeatCards(seat(service, "bot-2"), card("4", "clubs"), card("8", "diamonds"), card("9", "hearts"))

        service.performAction("player-1", "pack", emptyMap())
        assertEquals("active", round.status)
        assertNull(round.result)
        assertEquals(2, Engine.getActiveSeats(round).size)

        // Neither bot has seen yet -> show must NOT trigger yet.
        seat(service, "bot-1").seen = true
        seat(service, "bot-2").seen = false
        scheduler.runLast()
        assertEquals("active", round.status)

        // Both bots are seen, but pot hasn't reached the rolled threshold (80%) yet -> keep playing.
        seat(service, "bot-1").seen = true
        seat(service, "bot-2").seen = true
        round.botsOnlyShowdownPotPercent = 80
        val belowTargetPot = (service.state.config.maxPotAmount * 50) / 100
        seat(service, "bot-1").totalContributed += belowTargetPot - round.potAmount
        round.potAmount = belowTargetPot
        scheduler.runLast()
        assertEquals("active", round.status)

        // Once pot reaches 80% of maxPotAmount and both bots are seen, the next bot turn triggers the 2-player Show.
        val atTargetPot = (service.state.config.maxPotAmount * 80) / 100
        seat(service, "bot-1").totalContributed += atTargetPot - round.potAmount
        round.potAmount = atTargetPot
        scheduler.runLast()
        assertEquals("complete", round.status)
        assertEquals("bot-1", round.result!!.winnerId)
        assertEquals("show", round.lastAction?.actionType)
    }

    @Test
    fun packingOneHumanDoesNotAutoShowdownWhileAnotherHumanRemainsActive() {
        val service = roundService()
        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                participant("player-2", "Bravo"),
                botParticipant("bot-1", "BotOne", "raj"),
                botParticipant("bot-2", "BotTwo", "maya"),
            ),
        )
        service.state.round!!.status = "active"
        val round = service.state.round!!
        setActivePlayer(service, "player-1")

        service.performAction("player-1", "pack", emptyMap())

        assertEquals("active", round.status)
        assertNull(round.result)
    }

    @Test
    fun headsUpShowIsLockedWhileOpponentIsStillBlindAcrossStandardVariants() {
        listOf("classic", "ak47", "muflis", "flipper").forEach { variantId ->
            val service = roundService(config = testGameConfig(variantId))
            service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
            val round = service.state.round!!
            round.status = "active"
            val first = seat(service, "player-1")
            val second = seat(service, "player-2")
            first.seen = true
            second.seen = false
            setActivePlayer(service, first.id)

            @Suppress("UNCHECKED_CAST")
            val blindOpponentRound = service.getTableState(first.id)["round"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val legalWhileBlind = blindOpponentRound["viewerLegalActions"] as List<String>
            assertFalse(legalWhileBlind.contains("show"), "Expected show to be locked while opponent is blind in $variantId")

            assertThrows(IllegalStateException::class.java) {
                service.performAction(first.id, "show", emptyMap())
            }

            // Once opponent sees their cards, show unlocks for the seen player.
            second.seen = true
            @Suppress("UNCHECKED_CAST")
            val seenOpponentRound = service.getTableState(first.id)["round"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val legalAfterSeen = seenOpponentRound["viewerLegalActions"] as List<String>
            assertTrue(legalAfterSeen.contains("show"), "Expected show to unlock once opponent is seen in $variantId")
        }
    }

    @Test
    fun headsUpBotNeverChoosesShowWhileHumanIsStillBlind() {
        listOf("classic", "ak47", "muflis", "flipper", "jhandu").forEach { variantId ->
            val service = roundService(config = testGameConfig(variantId))
            service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
            val round = service.state.round!!
            round.status = "active"
            if (variantId == "jhandu") {
                round.variantState!!.cycleNumber = 4
                round.variantState!!.showUnlocked = true
                round.variantState!!.revealedSharedJokerCount = 3
                round.variantState!!.forceBlindActive = false
            }
            val human = seat(service, "player-1")
            val bot = seat(service, "public-bot-1")
            human.seen = false
            bot.seen = true
            setActivePlayer(service, bot.id)
            setSeatCards(bot, card("2", "spades"), card("6", "hearts"), card("9", "clubs"))

            val decision = invokeDecideBotDecision(service, bot)
            assertNotEquals("show", decision.chosenAction, "Bot must not choose show while human is blind in $variantId")
        }
    }

    @Test
    fun betNearMaxPotDebitsFullAmountInsteadOfClampingToRemainingPotRoom() {
        val config = testGameConfig("classic").apply {
            bootAmount = 100
            minStake = 100
            maxStake = 10_000
            maxPotAmount = 10_000
        }
        val service = roundService(config = config)
        service.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        val round = service.state.round!!
        round.status = "active"
        round.currentStake = 800
        val player = seat(service, "player-1")
        val opponent = seat(service, "player-2")
        player.seen = true
        opponent.seen = true
        val initialBalance = 20_000
        player.balance = initialBalance
        // Raise stake when seen is currentStake * blindSeenMultiplier (2) * 2 = 3,200.
        player.totalContributed += 8_800
        round.potAmount = 9_000
        setSeatCards(player, card("2", "spades"), card("5", "hearts"), card("7", "clubs"))
        setSeatCards(opponent, card("A", "spades"), card("A", "hearts"), card("A", "diamonds"))
        setActivePlayer(service, player.id)

        val quotedDebit = service.quoteDebitForAction(player.id, "raise")
        assertEquals(3_200, quotedDebit)

        service.performAction(player.id, "raise", emptyMap())

        assertEquals(initialBalance - 3_200, player.balance)
        assertEquals(12_200, round.potAmount)
        assertEquals(3_200, player.lastAction?.amount)
        assertEquals("complete", round.status)
        assertEquals(true, round.result?.potLimitReached)
    }

    @Test
    fun actionHandsModeDealsStrongUniqueHandsToAllSeatsEqually() {
        val participants =
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("bot-1", "BotOne", "raj"),
                botParticipant("bot-2", "BotTwo", "maya"),
                botParticipant("bot-3", "BotThree", "ace"),
                botParticipant("bot-4", "BotFour", "captain"),
            )
        val config = testGameConfig("classic").apply { actionHandsEnabled = true }
        val service = roundService(config = config)

        repeat(10) { idx ->
            service.startRound(participants, "action-round-$idx")
            val round = service.state.round!!
            assertEquals("HMAC_SHA256_ACTION_DECK", round.provablyFair?.algorithm)
            val allCardIds = round.seats.flatMap { seat -> seat.cards.map { it.id } }
            assertEquals(15, allCardIds.size)
            assertEquals(15, allCardIds.toSet().size)
            round.seats.forEach { seat ->
                val eval = Engine.evaluateSeatHand(seat, round, config)
                assertTrue(eval.category >= 2, "Expected Pair or better for ${seat.id}, got ${eval.label}")
            }
            round.status = "complete"
        }

        val muflisConfig = testGameConfig("muflis").apply { actionHandsEnabled = true }
        val muflisService = roundService(config = muflisConfig)
        muflisService.startRound(participants, "action-muflis-0")
        val muflisRound = muflisService.state.round!!
        val muflisIds = muflisRound.seats.flatMap { seat -> seat.cards.map { it.id } }
        assertEquals(15, muflisIds.toSet().size)
        muflisRound.seats.forEach { seat ->
            val eval = Engine.evaluateSeatHand(seat, muflisRound, muflisConfig)
            assertEquals("High Card", eval.label, "Expected competitive High Card for Muflis seat ${seat.id}")
        }
    }

    @Test
    fun botWinRatePercentTargets60BotsAnd40HumanAcrossAllVariantsAndBotCounts() {
        val variants = listOf("classic", "ak47", "muflis", "flipper", "jhandu")
        val roundsPerCombo = 200
        variants.forEach { variantId ->
            listOf(1, 2, 3, 4).forEach { botCount ->
                val config = testGameConfig(variantId).apply {
                    actionHandsEnabled = true
                    botWinRatePercent = 60
                }
                val participants =
                    listOf(participant("player-1", "Alpha")) +
                        (1..botCount).map { idx -> botParticipant("bot-$idx", "Bot$idx", "raj") }
                val service = roundService(config = config)
                var humanWins = 0
                repeat(roundsPerCombo) { roundIdx ->
                    service.startRound(participants, "weighted-$variantId-$botCount-$roundIdx")
                    val round = service.state.round!!
                    assertEquals("HMAC_SHA256_WEIGHTED_ACTION_DECK", round.provablyFair?.algorithm)
                    if (variantId == "jhandu" && round.variantState != null) {
                        round.variantState!!.revealedSharedJokerCount = round.variantState!!.sharedJokerCards.size
                    }
                    val winner = Engine.resolveWinner(round.seats, round, config)
                    if (!winner.isBot) {
                        humanWins += 1
                    }
                    round.status = "complete"
                }
                val humanWinPct = (humanWins * 100.0) / roundsPerCombo
                assertTrue(
                    humanWinPct in 28.0..52.0,
                    "Expected ~40% human wins for $variantId with $botCount bots, got ${"%.1f".format(humanWinPct)}% ($humanWins/$roundsPerCombo)",
                )
            }
        }
    }
}

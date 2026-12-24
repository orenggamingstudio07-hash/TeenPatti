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
internal class PublicTableSmokeTest {
    @Test
    fun publicSessionReconnectKeepsTableAssignment() {
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val manager = publicManager(tableRepository = tableRepository, sessionRepository = sessionRepository)

        val joined = joinPublic(manager, "Alpha")
        val playerId = joined["playerId"] as String
        val playerToken = joined["playerToken"] as String
        val tableId = joined["tableId"] as String

        manager.disconnect(playerId, playerToken)
        val reconnected = manager.connect(playerId, playerToken)

        assertEquals(tableId, reconnected["tableId"])
        assertEquals("active_at_table", reconnected["playerStatus"])
        assertNotNull(reconnected["table"])
    }

    @Test
    fun publicJoinCreatesFirstTableAndSeatsImmediately() {
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val manager = publicManager(tableRepository = tableRepository, sessionRepository = sessionRepository)

        val joined = joinPublic(manager, "Alpha")

        assertEquals("active_at_table", joined["playerStatus"])
        assertEquals(1, tableRepository.state.size)
        assertNotNull(joined["tableId"])
        assertNotNull(joined["table"])
    }

    @Test
    fun publicJoinWaitsBeforeStartingInitialRound() {
        val scheduler = CapturingScheduler()
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val config = testGameConfig("classic").apply { publicTableMaxBots = 2 }
        val manager =
            publicManager(
                config = config,
                tableRepository = tableRepository,
                sessionRepository = sessionRepository,
                scheduler = scheduler,
            )

        val alpha = manager.joinPublicTable("Alpha", clientSeed("Alpha"))
        val table = managedTable(manager, alpha["tableId"] as String)
        val alphaTable = alpha["table"] as Map<*, *>

        assertEquals("active_at_table", alpha["playerStatus"])
        assertNotNull(alphaTable["publicJoinWaitStartedAt"])
        assertNotNull(alphaTable["publicJoinWaitEndsAt"])
        assertNull(table.service.state.round)

        val bravo = manager.joinPublicTable("Bravo", clientSeed("Bravo"))
        val bravoTable = bravo["table"] as Map<*, *>

        assertEquals(alpha["tableId"], bravo["tableId"])
        assertEquals(alphaTable["publicJoinWaitEndsAt"], bravoTable["publicJoinWaitEndsAt"])
        assertNull(table.service.state.round)

        scheduler.runLast()

        val round = table.service.state.round
        assertNotNull(round)
        assertEquals(2L, round!!.seats.count { !it.isBot }.toLong())
    }

    @Test
    fun publicJoinPrefersExistingPlayableTableBeforeQueueing() {
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val manager = publicManager(tableRepository = tableRepository, sessionRepository = sessionRepository)

        val firstJoined = joinPublic(manager, "Alpha")
        val activeTableId = firstJoined["tableId"] as String
        val playableTable = invokeCreateTable(manager)

        val joined = joinPublic(manager, "Bravo")

        assertEquals("active_at_table", joined["playerStatus"])
        assertEquals(playableTable.tableId, joined["tableId"])
        assertNotEquals(activeTableId, joined["tableId"])
        assertEquals(2, tableRepository.state.size)
    }

    @Test
    fun secondPlayerGetsOwnActiveTableAndSnapshotRefreshKeepsSessionAlive() {
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(tableRepository = tableRepository, sessionRepository = sessionRepository, clock = clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val secondJoined = joinPublic(manager, "Bravo")
        val secondPlayerId = secondJoined["playerId"] as String
        val secondPlayerToken = secondJoined["playerToken"] as String
        val firstTableId = firstJoined["tableId"] as String
        val secondTableId = secondJoined["tableId"] as String

        assertEquals("active_at_table", secondJoined["playerStatus"])
        assertNotEquals(firstTableId, secondTableId)

        clock.advanceMillis(10_000L)
        manager.getSessionSnapshot(secondPlayerId, secondPlayerToken)
        clock.advanceMillis(10_000L)

        val secondTable = managedTable(manager, secondTableId)
        secondTable.service.state.round!!.status = "complete"
        secondTable.service.state.round!!.settledAt = clock.nowIso()
        markPublicSessionReady(manager, secondPlayerId)

        invokeMaybeStartNextRound(manager, secondTable)

        val refreshedPlayer = sessionRepository.loadSession(secondPlayerId)!!
        assertEquals("active_at_table", refreshedPlayer.status)
        assertTrue(secondTable.service.state.round!!.seats.any { it.id == secondPlayerId })
    }

    @Test
    fun publicTableUsesConfiguredBotCapForSingleHumanRound() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val manager = publicManager(config = config)

        val joined = joinPublic(manager, "Alpha")
        val table = managedTable(manager, joined["tableId"] as String)

        assertEquals(2, table.service.state.round!!.seats.size)
        assertEquals(1L, table.service.state.round!!.seats.count { !it.isBot }.toLong())
        assertEquals(1L, table.service.state.round!!.seats.count { it.isBot }.toLong())
    }

    @Test
    fun publicSnapshotReconcilesWaitingStatusWhenPlayerIsAlreadySeated() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val sessionRepository = InMemoryPublicSessionRepository()
        val manager = publicManager(config = config, sessionRepository = sessionRepository)

        val joined = joinPublic(manager, "Alpha")
        val playerId = joined["playerId"] as String
        val playerToken = joined["playerToken"] as String
        val session = sessionRepository.loadSession(playerId)!!
        session.status = "waiting_for_next_round"
        sessionRepository.saveSession(session)

        val snapshot = manager.getSessionSnapshot(playerId, playerToken)

        @Suppress("UNCHECKED_CAST")
        val table = snapshot["table"] as Map<String, Any?>
        assertEquals("active_at_table", snapshot["playerStatus"])
        assertEquals("active_at_table", table["viewerPlayerStatus"])
        assertEquals("active_at_table", sessionRepository.loadSession(playerId)!!.status)
    }

    @Test
    fun publicActionReconcilesWaitingStatusWhenPlayerIsAlreadySeated() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val sessionRepository = InMemoryPublicSessionRepository()
        val manager = publicManager(config = config, sessionRepository = sessionRepository)

        val joined = joinPublic(manager, "Alpha")
        val playerId = joined["playerId"] as String
        val playerToken = joined["playerToken"] as String
        val table = managedTable(manager, joined["tableId"] as String)
        table.service.state.round!!.status = "active"
        setActivePlayer(table.service, playerId)
        val session = sessionRepository.loadSession(playerId)!!
        session.status = "waiting_for_next_round"
        sessionRepository.saveSession(session)

        manager.performAction(playerId, playerToken, "pack", emptyMap())

        assertEquals("active_at_table", sessionRepository.loadSession(playerId)!!.status)
    }

    @Test
    fun secondRealPlayerGetsNewTableInsteadOfWaitingWhileFirstTableIsActive() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 4 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val secondJoined = joinPublic(manager, "Bravo")
        val firstTable = managedTable(manager, firstJoined["tableId"] as String)
        val secondTable = managedTable(manager, secondJoined["tableId"] as String)

        assertEquals("active_at_table", firstJoined["playerStatus"])
        assertEquals("active_at_table", secondJoined["playerStatus"])
        assertNotEquals(firstTable.tableId, secondTable.tableId)
        assertEquals(2, tableRepository.state.size)
        assertEquals(5, firstTable.service.state.round!!.seats.size)
        assertEquals(1L, firstTable.service.state.round!!.seats.count { !it.isBot }.toLong())
        assertEquals(4L, firstTable.service.state.round!!.seats.count { it.isBot }.toLong())
        assertEquals(5, secondTable.service.state.round!!.seats.size)
        assertEquals(1L, secondTable.service.state.round!!.seats.count { !it.isBot }.toLong())
        assertEquals(4L, secondTable.service.state.round!!.seats.count { it.isBot }.toLong())
    }

    @Test
    fun publicTableDoesNotRetainSeatedPlayerWhoMissesNextRoundDecision() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val alphaId = firstJoined["playerId"] as String
        val table = managedTable(manager, firstJoined["tableId"] as String)

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()
        invokeMaybeStartNextRound(manager, table)

        val alpha = sessionRepository.loadSession(alphaId)!!
        assertEquals("left", alpha.status)
        assertFalse(alpha.connected)
    }

    @Test
    fun publicTableCanUseLargerBotCapWithoutFillingEverySeat() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 3 }
        val manager = publicManager(config = config)

        val joined = joinPublic(manager, "Alpha")
        val table = managedTable(manager, joined["tableId"] as String)

        assertEquals(4, table.service.state.round!!.seats.size)
        assertEquals(1L, table.service.state.round!!.seats.count { !it.isBot }.toLong())
        assertEquals(3L, table.service.state.round!!.seats.count { it.isBot }.toLong())
    }

    @Test
    fun publicTableKeepsFixedBotSeatsAndCapsRealPlayersToRemainingSeats() {
        val config = testGameConfig("classic").apply {
            playerCount = 5
            publicTableMaxBots = 2
        }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val targetBotCountMethod =
            PublicTableManager::class.java.getDeclaredMethod("targetBotCount", Int::class.javaPrimitiveType)
        targetBotCountMethod.isAccessible = true
        val maxHumanPlayersMethod =
            PublicTableManager::class.java.getDeclaredMethod("maxHumanPlayers")
        maxHumanPlayersMethod.isAccessible = true

        assertEquals(3, maxHumanPlayersMethod.invoke(manager))
        assertEquals(0, targetBotCountMethod.invoke(manager, 0))
        assertEquals(2, targetBotCountMethod.invoke(manager, 1))
        assertEquals(2, targetBotCountMethod.invoke(manager, 2))
        assertEquals(2, targetBotCountMethod.invoke(manager, 3))

        // End-to-end: 3 real players share one table with the SAME 2 permanent bots; 4th gets a NEW table.
        val alpha = manager.joinPublicTable("Alpha", clientSeed("Alpha"))
        val tableId = alpha["tableId"] as String
        val bravo = manager.joinPublicTable("Bravo", clientSeed("Bravo"))
        val charlie = manager.joinPublicTable("Charlie", clientSeed("Charlie"))
        val delta = manager.joinPublicTable("Delta", clientSeed("Delta"))

        assertEquals(tableId, bravo["tableId"])
        assertEquals(tableId, charlie["tableId"])
        assertNotEquals(tableId, delta["tableId"])

        val table = managedTable(manager, tableId)
        invokeMaybeStartNextRound(manager, table)
        val round1Seats = table.service.state.round!!.seats
        val round1BotIds = round1Seats.filter { it.isBot }.map { it.id }.toSet()
        assertEquals(5, round1Seats.size)
        assertEquals(3, round1Seats.count { !it.isBot })
        assertEquals(2, round1BotIds.size)

        // Next round: same 2 reserved bot seats remain intact (no removal, no duplication).
        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()
        listOf(alpha, bravo, charlie).forEach {
            val s = sessionRepository.loadSession(it["playerId"] as String)!!
            s.nextRoundReady = true
            sessionRepository.saveSession(s)
        }
        invokeMaybeStartNextRound(manager, table)
        val round2Seats = table.service.state.round!!.seats
        val round2BotIds = round2Seats.filter { it.isBot }.map { it.id }.toSet()
        assertEquals(5, round2Seats.size)
        assertEquals(3, round2Seats.count { !it.isBot })
        assertEquals(round1BotIds, round2BotIds)

        // Corrupt/remove a reserved bot slot and confirm lifecycle manager restores it without duplicates.
        table.service.state.publicSeating!!.botSlots.removeAt(0)
        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()
        listOf(alpha, bravo, charlie).forEach {
            val s = sessionRepository.loadSession(it["playerId"] as String)!!
            s.nextRoundReady = true
            sessionRepository.saveSession(s)
        }
        invokeMaybeStartNextRound(manager, table)
        val round3Seats = table.service.state.round!!.seats
        assertEquals(5, round3Seats.size)
        assertEquals(3, round3Seats.count { !it.isBot })
        assertEquals(2, round3Seats.count { it.isBot })
        assertEquals(2, round3Seats.filter { it.isBot }.map { it.id }.toSet().size)

        val fullBotConfig = testGameConfig("classic").apply {
            playerCount = 5
            publicTableMaxBots = 4
        }
        val fullBotManager = publicManager(config = fullBotConfig)
        assertEquals(1, maxHumanPlayersMethod.invoke(fullBotManager))
        assertEquals(4, targetBotCountMethod.invoke(fullBotManager, 1))

        val oneBotConfig = testGameConfig("classic").apply {
            playerCount = 5
            publicTableMaxBots = 1
        }
        val oneBotManager = publicManager(config = oneBotConfig)
        assertEquals(4, maxHumanPlayersMethod.invoke(oneBotManager))
        assertEquals(1, targetBotCountMethod.invoke(oneBotManager, 1))
        assertEquals(1, targetBotCountMethod.invoke(oneBotManager, 4))
    }

    @Test
    fun publicManagerSupportsJoiningAllConfiguredVariants() {
        listOf("ak47", "muflis", "flipper", "jhandu").forEach { variantId ->
            val config = testGameConfig(variantId)
            val manager = publicManager(config = config)

            val joined = joinPublic(manager, variantId.uppercase())
            @Suppress("UNCHECKED_CAST")
            val table = joined["table"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val tableConfig = table["config"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val variant = tableConfig["variant"] as Map<String, Any?>

            assertEquals(variantId, variant["id"])
            assertNotNull(joined["table"])
            assertNotNull(tableConfig)
        }
    }

    @Test
    fun multipleRealPlayersJoiningActiveTablesEachReceiveImmediateTableWithoutSpectating() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 3 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val secondJoined = joinPublic(manager, "Bravo")
        val thirdJoined = joinPublic(manager, "Charlie")

        assertEquals("active_at_table", firstJoined["playerStatus"])
        assertEquals("active_at_table", secondJoined["playerStatus"])
        assertEquals("active_at_table", thirdJoined["playerStatus"])
        assertEquals(3, setOf(firstJoined["tableId"], secondJoined["tableId"], thirdJoined["tableId"]).size)
        assertEquals(3, tableRepository.state.size)
    }

    @Test
    fun publicTableDoesNotStartNextRoundWithoutLiveHumans() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val joined = joinPublic(manager, "Alpha")
        val playerId = joined["playerId"] as String
        val table = managedTable(manager, joined["tableId"] as String)

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()

        val session = sessionRepository.loadSession(playerId)!!
        session.status = "left"
        session.connected = false
        sessionRepository.saveSession(session)
        table.service.state.publicSeating!!.seatedPlayerIds.clear()

        invokeMaybeStartNextRound(manager, table)

        assertEquals("complete", table.service.state.round!!.status)
        assertTrue(table.service.state.publicSeating!!.seatedPlayerIds.isEmpty())
    }

    @Test
    fun publicTableBotKeepsIdentityAcrossRounds() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val manager = publicManager(config = config, clock = MutableClock())

        val joined = joinPublic(manager, "Alpha")
        val table = managedTable(manager, joined["tableId"] as String)
        val firstBotSeat = table.service.state.round!!.seats.first { it.isBot }

        val botId = firstBotSeat.id
        val botName = firstBotSeat.name
        val botAvatar = firstBotSeat.avatar

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = "2026-01-01T00:00:10Z"
        markPublicSessionReady(manager, joined["playerId"] as String)
        invokeMaybeStartNextRound(manager, table)

        val secondBotSeat = table.service.state.round!!.seats.first { it.isBot }
        assertEquals(botId, secondBotSeat.id)
        assertEquals(botName, secondBotSeat.name)
        assertEquals(botAvatar, secondBotSeat.avatar)
    }

    @Test
    fun publicTableBotKeepsBankrollAcrossRounds() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val manager = publicManager(config = config, clock = MutableClock())

        val joined = joinPublic(manager, "Alpha")
        val table = managedTable(manager, joined["tableId"] as String)
        val firstBotSeat = table.service.state.round!!.seats.first { it.isBot }

        val carriedBalance = 87_500
        for (bankroll in table.service.state.playerBankrolls) {
            if (bankroll.id == firstBotSeat.id) {
                bankroll.balance = carriedBalance
            }
        }
        firstBotSeat.balance = carriedBalance
        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = "2026-01-01T00:00:10Z"
        markPublicSessionReady(manager, joined["playerId"] as String)
        invokeMaybeStartNextRound(manager, table)

        val nextBotSeat = table.service.state.round!!.seats.first { it.isBot }
        assertEquals(firstBotSeat.id, nextBotSeat.id)
        assertEquals(carriedBalance - config.bootAmount, nextBotSeat.balance)
    }

    @Test
    fun publicTableKeepsStoredBotSlotsAcrossRoundsWhileLateJoinersGetNewTables() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val lateJoins = listOf("Bravo", "Charlie", "Delta", "Echo").map { joinPublic(manager, it) }
        val table = managedTable(manager, firstJoined["tableId"] as String)
        val firstBotId = table.service.state.round!!.seats.first { it.isBot }.id

        lateJoins.forEach { joined ->
            assertEquals("active_at_table", joined["playerStatus"])
            assertNotEquals(table.tableId, joined["tableId"])
        }

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()
        markPublicSessionReady(manager, firstJoined["playerId"] as String)
        invokeMaybeStartNextRound(manager, table)

        assertEquals(1, table.service.state.publicSeating!!.botSlots.size)
        assertEquals(firstBotId, table.service.state.publicSeating!!.botSlots.first().id)
    }

    @Test
    fun publicTableReusesStoredBotSlotWhenBotsReturn() {
        val config = testGameConfig("classic").apply { publicTableMaxBots = 1 }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = joinPublic(manager, "Alpha")
        val secondJoined = joinPublic(manager, "Bravo")
        val bravoId = secondJoined["playerId"] as String
        val table = managedTable(manager, firstJoined["tableId"] as String)
        val firstBotId = table.service.state.round!!.seats.first { it.isBot }.id

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = clock.nowIso()
        markPublicSessionReady(manager, firstJoined["playerId"] as String)
        invokeMaybeStartNextRound(manager, table)

        table.service.state.round!!.status = "complete"
        table.service.state.round!!.settledAt = "2026-01-01T00:00:20Z"
        markPublicSessionReady(manager, firstJoined["playerId"] as String)
        val bravo = sessionRepository.loadSession(bravoId)!!
        bravo.status = "left"
        bravo.connected = false
        sessionRepository.saveSession(bravo)

        invokeMaybeStartNextRound(manager, table)

        val returnedBotSeat = table.service.state.round!!.seats.first { it.isBot }
        assertEquals(firstBotId, returnedBotSeat.id)
    }

    @Test
    fun publicTableSettlementTracksActualCasinoIncomeAndHistoryForRealWinner() {
        val roundHistoryRepository = InMemoryRoundHistoryRepository()
        val service = roundService(roundHistoryRepository = roundHistoryRepository)

        service.startRound(listOf(participant("player-1", "Alpha"), botParticipant("public-bot-1", "Guest_100001", "raj")))
        service.state.round!!.status = "active"
        setActivePlayer(service, "public-bot-1")

        service.performAction("public-bot-1", "pack", emptyMap())
        service.performAction("player-1", "dealer_tip", mapOf("amount" to 0))

        val result = service.state.round!!.result!!
        assertEquals(1_000, result.realPlayerContributionTotal)
        assertEquals(1_000, result.botContributionTotal)
        assertEquals(0, result.bootCommission)
        assertEquals(0, result.actualBootCommission)
        assertEquals(200, result.winCommission)
        assertEquals(100, result.actualWinCommission)
        assertEquals(-800, result.actualCasinoIncomeTotal)

        val historyItem = service.state.history.first()
        assertEquals(1_000, historyItem.realPlayerContributionTotal)
        assertEquals(1_000, historyItem.botContributionTotal)
        assertEquals(0, historyItem.actualBootCommission)
        assertEquals(100, historyItem.actualWinCommission)
        assertEquals(-800, historyItem.actualCasinoIncomeTotal)

        val historyEntry = roundHistoryRepository.entries.first()
        assertEquals(1_000, historyEntry.realPlayerContributionTotal)
        assertEquals(1_000, historyEntry.botContributionTotal)
        assertEquals(0, historyEntry.actualBootCommission)
        assertEquals(100, historyEntry.actualWinCommission)
        assertEquals(-800, historyEntry.actualCasinoIncomeTotal)
    }

    @Test
    fun publicTableCasinoIncomeUsesAllRealPlayerContributionsButNoBotWinnerCommission() {
        val service = roundService()

        service.startRound(
            listOf(
                participant("player-1", "Alpha"),
                botParticipant("public-bot-1", "Guest_100001", "raj"),
                participant("player-2", "Bravo"),
            ),
        )

        val round = service.state.round!!
        val firstHuman = seat(service, "player-1")
        val bot = seat(service, "public-bot-1")
        val secondHuman = seat(service, "player-2")
        firstHuman.totalContributed = 4_000
        bot.totalContributed = 1_000
        secondHuman.totalContributed = 2_000
        round.potAmount = 7_000

        invokeFinishRound(service, bot, "Bot win.")

        val result = service.state.round!!.result!!
        assertEquals(6_000, result.realPlayerContributionTotal)
        assertEquals(1_000, result.botContributionTotal)
        assertEquals(0, result.actualBootCommission)
        assertEquals(0, result.actualWinCommission)
        assertEquals(6_000, result.actualCasinoIncomeTotal)

        val historyItem = service.state.history.first()
        assertEquals(4_000, historyItem.userContribution)
        assertEquals(6_000, historyItem.realPlayerContributionTotal)
        assertEquals(6_000, historyItem.actualCasinoIncomeTotal)
    }

    @Test
    fun noBotRoundsKeepGrossCommissionAsActualAndUseRealPlayerIncomeTotal() {
        val publicService = roundService(tableType = "public_table")
        publicService.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        publicService.state.round!!.status = "active"
        setActivePlayer(publicService, "player-1")
        publicService.performAction("player-1", "pack", emptyMap())
        publicService.performAction("player-2", "dealer_tip", mapOf("amount" to 0))

        val publicResult = publicService.state.round!!.result!!
        assertEquals(publicResult.bootCommission, publicResult.actualBootCommission)
        assertEquals(publicResult.winCommission, publicResult.actualWinCommission)
        assertEquals(publicResult.realPlayerContributionTotal - publicResult.payout, publicResult.actualCasinoIncomeTotal)

        val privateService = roundService(tableType = "private_room")
        privateService.startRound(listOf(participant("player-1", "Alpha"), participant("player-2", "Bravo")))
        privateService.state.round!!.status = "active"
        setActivePlayer(privateService, "player-1")
        privateService.performAction("player-1", "pack", emptyMap())
        privateService.performAction("player-2", "dealer_tip", mapOf("amount" to 0))

        val privateResult = privateService.state.round!!.result!!
        assertEquals(privateResult.bootCommission, privateResult.actualBootCommission)
        assertEquals(privateResult.winCommission, privateResult.actualWinCommission)
        assertEquals(privateResult.realPlayerContributionTotal - privateResult.payout, privateResult.actualCasinoIncomeTotal)
    }

    @Test
    fun publicDealerTipDoesNotClearExistingReadyState() {
        val config = testGameConfig("classic").apply {
            playerCount = 2
            publicTableMaxBots = 0
        }
        val tableRepository = InMemoryTableRepository()
        val sessionRepository = InMemoryPublicSessionRepository()
        val clock = MutableClock()
        val manager = publicManager(config, tableRepository, sessionRepository, InMemoryRoundHistoryRepository(), clock)

        val firstJoined = manager.joinPublicTable("Alpha", clientSeed("Alpha"))
        val alphaId = firstJoined["playerId"] as String
        val alphaToken = firstJoined["playerToken"] as String
        val tableId = firstJoined["tableId"] as String
        val secondJoined = manager.joinPublicTable("Bravo", clientSeed("Bravo"))
        val bravoId = secondJoined["playerId"] as String
        val bravoToken = secondJoined["playerToken"] as String

        val table = managedTable(manager, tableId)
        invokeMaybeStartNextRound(manager, table)

        table.service.state.round!!.status = "active"
        table.service.state.round!!.activePlayerIndex = table.service.state.round!!.seats.indexOfFirst { it.id == bravoId }

        manager.performAction(bravoId, bravoToken, "pack", emptyMap())
        manager.performAction(bravoId, bravoToken, "ready_next_round", emptyMap())
        manager.performAction(alphaId, alphaToken, "dealer_tip", mapOf("amount" to 100))

        val bravo = sessionRepository.loadSession(bravoId)!!
        assertTrue(bravo.nextRoundReady)
        assertTrue(table.service.state.round!!.dealerTipState?.pending != true)
        assertNotNull(table.service.state.round!!.nextRoundDecisionExpiresAt)
    }

    @Test
    fun publicDealerTipDoesNotRescheduleNextRoundWindow() {
        val scheduler = RecordingScheduler()
        val config = testGameConfig("classic").apply {
            playerCount = 2
            publicTableMaxBots = 1
        }
        val manager =
            PublicTableManager(
                config,
                InMemoryTableRepository(),
                InMemoryPublicSessionRepository(),
                InMemoryRoundHistoryRepository(),
                MutableClock(),
                IncrementingIdGenerator(),
                FixedRandomSource(),
                scheduler,
                NoOpPublicTableRealtimeGateway(),
                NoOpPlayerPresence(),
                15_000L,
                "node-a",
            )
        manager.initialize()

        val joined = joinPublic(manager, "Alpha")
        val tableId = joined["tableId"] as String
        val table = managedTable(manager, tableId)
        table.service.state.round!!.status = "complete"
        table.service.state.round!!.nextRoundDecisionExpiresAt = "2026-01-01T00:00:15Z"

        val scheduledBefore = scheduler.nonZeroDelayCount()
        invokeHandleTableEvent(manager, tableId, "round_complete")

        assertEquals(scheduledBefore + 1, scheduler.nonZeroDelayCount())
        assertEquals(15_000L, scheduler.lastNonZeroDelay())

        invokeHandleTableEvent(manager, tableId, "dealer_tip")

        assertEquals(scheduledBefore + 1, scheduler.nonZeroDelayCount())
        assertEquals(15_000L, scheduler.lastNonZeroDelay())
    }

    @Test
    fun publicJoinRejectsMissingClientSeed() {
        val manager = publicManager()
        val error = assertThrows(AppException::class.java) { manager.joinPublicTable("Alpha", null) }
        assertEquals("client_seed_required", error.code)
    }

    @Test
    fun publicJoinEnforcesLowBalanceCheckWhenEnabledAndAllowsWhenDisabled() {
        val tiers =
            listOf(
                org.teenpatti.server.config.BootPotTier(5, 500),
                org.teenpatti.server.config.BootPotTier(100, 10_000),
            )
        val config = testGameConfig("classic").apply { initialBalance = 2_000 }
        val enabledManager =
            PublicTableManager(
                config = config,
                tableRepository = InMemoryTableRepository(),
                publicSessionRepository = InMemoryPublicSessionRepository(),
                roundHistoryRepository = InMemoryRoundHistoryRepository(),
                clockProvider = FixedClock(),
                idGenerator = IncrementingIdGenerator(),
                randomSource = FixedRandomSource(),
                scheduler = ManualScheduler(),
                realtimeGateway = NoOpPublicTableRealtimeGateway(),
                playerPresence = NoOpPlayerPresence(),
                reconnectGraceMs = 15_000L,
                instanceId = "test-node",
                bootPotTiers = tiers,
                lowBalanceCheckEnabled = true,
                lowBalancePotPercent = 50,
            )

        // Boot 100 / Max Pot 10,000 requires 50% = 5,000; balance 2,000 is short by 3,000.
        val lowError =
            assertThrows(AppException::class.java) {
                enabledManager.joinPublicTable("Alpha", clientSeed("alpha"), 100)
            }
        assertEquals("low_balance_for_table", lowError.code)
        assertEquals("Your balance is low to play this table. Add 3000 to play.", lowError.message)

        // Boot 5 / Max Pot 500 requires 50% = 250; balance 2,000 joins cleanly with tier config.
        val joinedLowTier = enabledManager.joinPublicTable("Alpha", clientSeed("alpha"), 5)
        @Suppress("UNCHECKED_CAST")
        val lowTierTable = joinedLowTier["table"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val lowTierConfig = lowTierTable["config"] as Map<String, Any?>
        assertEquals(5, lowTierConfig["bootAmount"])
        assertEquals(500, lowTierConfig["maxPotAmount"])

        // When LOW_BALANCE_CHECK_ENABLED=false, joining Boot 100 succeeds with balance 2,000.
        val disabledManager =
            PublicTableManager(
                config = config,
                tableRepository = InMemoryTableRepository(),
                publicSessionRepository = InMemoryPublicSessionRepository(),
                roundHistoryRepository = InMemoryRoundHistoryRepository(),
                clockProvider = FixedClock(),
                idGenerator = IncrementingIdGenerator(),
                randomSource = FixedRandomSource(),
                scheduler = ManualScheduler(),
                realtimeGateway = NoOpPublicTableRealtimeGateway(),
                playerPresence = NoOpPlayerPresence(),
                reconnectGraceMs = 15_000L,
                instanceId = "test-node",
                bootPotTiers = tiers,
                lowBalanceCheckEnabled = false,
                lowBalancePotPercent = 50,
            )
        val joinedHighTier = disabledManager.joinPublicTable("Alpha", clientSeed("alpha"), 100)
        @Suppress("UNCHECKED_CAST")
        val highTierTable = joinedHighTier["table"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val highTierConfig = highTierTable["config"] as Map<String, Any?>
        assertEquals(100, highTierConfig["bootAmount"])
        assertEquals(10_000, highTierConfig["maxPotAmount"])
    }
}

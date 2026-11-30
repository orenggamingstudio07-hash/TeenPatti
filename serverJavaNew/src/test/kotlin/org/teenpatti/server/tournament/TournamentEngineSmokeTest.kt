package org.teenpatti.server.tournament

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.teenpatti.server.FixedRandomSource
import org.teenpatti.server.InMemoryRoundHistoryRepository
import org.teenpatti.server.IncrementingIdGenerator
import org.teenpatti.server.MutableClock
import org.teenpatti.server.clientSeed
import org.teenpatti.server.common.AppException
import org.teenpatti.server.common.ScheduledTask
import org.teenpatti.server.common.Scheduler
import org.teenpatti.server.testGameConfig
import java.util.concurrent.CopyOnWriteArrayList

internal class TournamentEngineSmokeTest {
    private class InMemoryTournamentRepository : TournamentRepository {
        private val store = LinkedHashMap<String, TournamentState>()

        override fun loadTournament(tournamentId: String): TournamentState? = store[tournamentId]

        override fun saveTournament(state: TournamentState): TournamentState {
            state.version += 1
            store[state.id] = state
            return state
        }

        override fun deleteTournament(tournamentId: String): Boolean = store.remove(tournamentId) != null

        override fun listTournaments(): List<TournamentState> = store.values.toList()
    }

    private class ControllableScheduler : Scheduler {
        private val tasks = CopyOnWriteArrayList<Pair<Long, Runnable>>()

        override fun schedule(delayMs: Long, task: Runnable): ScheduledTask {
            val entry = delayMs to task
            tasks.add(entry)
            return ScheduledTask { tasks.remove(entry) }
        }

        fun runCountdownTasks(clock: MutableClock) {
            var guard = 0
            while (guard++ < 10) {
                val snapshot = tasks.filter { it.first in 1L..6_000L }
                if (snapshot.isEmpty()) {
                    break
                }
                val maxDelay = snapshot.maxOf { it.first }
                clock.advanceMillis(maxDelay)
                for (entry in snapshot) {
                    if (tasks.remove(entry)) {
                        entry.second.run()
                    }
                }
            }
        }
    }

    private fun createEngine(
        clock: MutableClock = MutableClock(),
        scheduler: Scheduler = ControllableScheduler(),
        repository: TournamentRepository = InMemoryTournamentRepository(),
    ): TournamentEngine {
        val configs =
            mapOf(
                "classic" to testGameConfig("classic"),
                "ak47" to testGameConfig("ak47"),
                "muflis" to testGameConfig("muflis"),
                "flipper" to testGameConfig("flipper"),
                "jhandu" to testGameConfig("jhandu"),
            )
        return TournamentEngine(
            repository = repository,
            variantConfigs = configs,
            roundHistoryRepository = InMemoryRoundHistoryRepository(),
            clockProvider = clock,
            idGenerator = IncrementingIdGenerator(),
            randomSource = FixedRandomSource(),
            scheduler = scheduler,
            platformWalletService = null,
            realtimeGateway = null,
        )
    }

    @Test
    fun partitionIntoBalancedTablesProducesExactFiveSeatTablesAndBalancedSmallTables() {
        val hundred = TournamentEngine.partitionIntoBalancedTables((1..100).toList(), 5)
        assertEquals(20, hundred.size)
        assertTrue(hundred.all { it.size == 5 })

        val twenty = TournamentEngine.partitionIntoBalancedTables((1..20).toList(), 5)
        assertEquals(4, twenty.size)
        assertTrue(twenty.all { it.size == 5 })

        val four = TournamentEngine.partitionIntoBalancedTables((1..4).toList(), 5)
        assertEquals(1, four.size)
        assertEquals(4, four.first().size)

        val six = TournamentEngine.partitionIntoBalancedTables((1..6).toList(), 5)
        assertEquals(2, six.size)
        assertEquals(listOf(3, 3), six.map { it.size })
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun fullHundredPlayerThreeRoundTournamentPromotesWinnersAwardsSeparatePrizeAndRanksLeaderboard() {
        val clock = MutableClock() // starts at 2026-01-01T00:00:00Z
        val scheduler = ControllableScheduler()
        val engine = createEngine(clock = clock, scheduler = scheduler)

        val created =
            engine.createTournament(
                CreateTournamentCommand(
                    name = "Royal 100 Classic Championship",
                    variantId = "classic",
                    maxPlayers = 100,
                    entryFee = 500,
                    prizePool = 50_000,
                    bootAmount = 100,
                    round1StartAt = "2026-01-01T00:10:00Z",
                    round2StartAt = "2026-01-01T00:20:00Z",
                    finalStartAt = "2026-01-01T00:30:00Z",
                ),
            )
        val tournamentId = created["id"] as String
        assertEquals(TournamentStatus.REGISTRATION_OPEN, created["status"])
        assertEquals(500, created["entryFee"])
        assertEquals(50_000, created["prizePool"])

        // Register 100 players
        val initialBalance = testGameConfig("classic").initialBalance
        val tokensByPlayerId = LinkedHashMap<String, String>()
        for (i in 1..100) {
            val reg = engine.registerPlayer(tournamentId, "Player_$i", clientSeed("p-$i"))
            tokensByPlayerId[reg.playerId] = reg.playerToken
            assertEquals(initialBalance - 500, reg.tournament["playerBalance"])
        }

        // 101st player rejected as full
        val fullError =
            assertThrows(AppException::class.java) {
                engine.registerPlayer(tournamentId, "OverflowPlayer", clientSeed("overflow"))
            }
        assertEquals("tournament_full", fullError.code)

        // Advance clock to Round 1 start -> 100/5 = 20 tables created
        clock.advanceMillis(10 * 60 * 1000L)
        engine.processScheduledTransitions()
        scheduler.runCountdownTasks(clock)

        val r1Detail = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.ROUND_1_LIVE, r1Detail["status"])
        val r1Stages = r1Detail["stages"] as List<Map<String, Any?>>
        assertEquals(1, r1Stages.size)
        val r1Tables = r1Stages[0]["tables"] as List<Map<String, Any?>>
        assertEquals(20, r1Tables.size)
        assertTrue(r1Tables.all { (it["seatPlayerIds"] as List<*>).size == 5 })

        // Complete all 20 Round 1 tables by having active players pack until 1 winner remains per table
        resolveAllLiveTablesInStage(engine, tournamentId, 1, tokensByPlayerId)

        val afterR1 = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.ROUND_2_SCHEDULED, afterR1["status"])
        assertEquals(20, afterR1["remainingPlayers"])

        // Advance clock to Round 2 start -> 20/5 = 4 tables created
        clock.advanceMillis(10 * 60 * 1000L)
        engine.processScheduledTransitions()
        scheduler.runCountdownTasks(clock)

        val r2Detail = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.ROUND_2_LIVE, r2Detail["status"])
        val r2Stages = r2Detail["stages"] as List<Map<String, Any?>>
        assertEquals(2, r2Stages.size)
        val r2Tables = r2Stages[1]["tables"] as List<Map<String, Any?>>
        assertEquals(4, r2Tables.size)
        assertTrue(r2Tables.all { (it["seatPlayerIds"] as List<*>).size == 5 })

        // Complete all 4 Round 2 tables -> 4 winners promoted to Final
        resolveAllLiveTablesInStage(engine, tournamentId, 2, tokensByPlayerId)

        val afterR2 = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.FINAL_SCHEDULED, afterR2["status"])
        assertEquals(4, afterR2["remainingPlayers"])

        // Advance clock to Final start -> 1 Final table created with 4 players
        clock.advanceMillis(10 * 60 * 1000L)
        engine.processScheduledTransitions()
        scheduler.runCountdownTasks(clock)

        val finalDetail = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.FINAL_LIVE, finalDetail["status"])
        val finalStages = finalDetail["stages"] as List<Map<String, Any?>>
        assertEquals(3, finalStages.size)
        val finalTables = finalStages[2]["tables"] as List<Map<String, Any?>>
        assertEquals(1, finalTables.size)
        assertEquals(4, (finalTables[0]["seatPlayerIds"] as List<*>).size)

        // Complete Final table -> 1 Champion awarded separate 50,000 winning prize
        resolveAllLiveTablesInStage(engine, tournamentId, 3, tokensByPlayerId)

        val completed = engine.getTournamentDetail(tournamentId)
        assertEquals(TournamentStatus.COMPLETED, completed["status"])
        assertEquals(true, completed["prizeAwarded"])
        val championId = completed["championPlayerId"] as String
        assertNotNull(championId)

        // Verify leaderboard rankings
        val leaderboard = engine.getLeaderboard(tournamentId, championId)
        assertEquals(100, leaderboard.size)
        val rank1 = leaderboard[0]
        assertEquals(1, rank1["rank"])
        assertEquals(championId, rank1["playerId"])
        assertEquals(TournamentPlayerStatus.CHAMPION, rank1["status"])
        assertEquals(3, rank1["highestRoundReached"])
        assertEquals(3, rank1["tablesWon"])
        assertEquals(50_000, rank1["prizeWon"])
        assertEquals(true, rank1["isViewer"])

        // Final runners-up are ranks 2..4 (reached Round 3)
        for (idx in 1..3) {
            assertEquals(idx + 1, leaderboard[idx]["rank"])
            assertEquals(3, leaderboard[idx]["highestRoundReached"])
            assertEquals(0, leaderboard[idx]["prizeWon"])
        }
        // Round 2 eliminated players are ranks 5..20 (reached Round 2)
        for (idx in 4..19) {
            assertEquals(2, leaderboard[idx]["highestRoundReached"])
        }
        // Round 1 eliminated players are ranks 21..100 (reached Round 1)
        for (idx in 20..99) {
            assertEquals(1, leaderboard[idx]["highestRoundReached"])
        }
    }

    @Test
    fun unregisterAndCancelRefundEntryFees() {
        val clock = MutableClock()
        val engine = createEngine(clock = clock)
        val created =
            engine.createTournament(
                CreateTournamentCommand(
                    name = "Refund Test Cup",
                    variantId = "muflis",
                    maxPlayers = 25,
                    entryFee = 1000,
                    prizePool = 10_000,
                    bootAmount = 100,
                    round1StartAt = "2026-01-01T01:00:00Z",
                    round2StartAt = "2026-01-01T01:30:00Z",
                    finalStartAt = "2026-01-01T02:00:00Z",
                ),
            )
        val id = created["id"] as String
        val p1 = engine.registerPlayer(id, "Alice", clientSeed("alice"))
        val p2 = engine.registerPlayer(id, "Bob", clientSeed("bob"))
        assertEquals(2, engine.getTournamentDetail(id)["registeredCount"])

        engine.unregisterPlayer(id, p1.playerId, p1.playerToken)
        assertEquals(1, engine.getTournamentDetail(id)["registeredCount"])

        // Advance past round1StartAt with only 1 player -> auto-cancelled & refunded
        clock.advanceMillis(60 * 60 * 1000L)
        engine.processScheduledTransitions()
        val after = engine.getTournamentDetail(id)
        assertEquals(TournamentStatus.CANCELLED, after["status"])
        assertEquals(testGameConfig("muflis").initialBalance, engine.getPlayerSession(id, p2.playerId, p2.playerToken)["playerBalance"])
    }

    @Test
    fun adminCanUpdateAndDeleteTournament() {
        val clock = MutableClock()
        val engine = createEngine(clock = clock)
        val created =
            engine.createTournament(
                CreateTournamentCommand(
                    name = "Original Cup",
                    variantId = "classic",
                    maxPlayers = 50,
                    entryFee = 200,
                    prizePool = 10_000,
                    bootAmount = 100,
                    round1StartAt = "2026-01-01T01:00:00Z",
                    round2StartAt = "2026-01-01T01:30:00Z",
                    finalStartAt = "2026-01-01T02:00:00Z",
                ),
            )
        val id = created["id"] as String

        val updated =
            engine.updateTournament(
                id,
                UpdateTournamentCommand(
                    name = "Updated Royal Cup",
                    variantId = "ak47",
                    maxPlayers = 100,
                    entryFee = 500,
                    prizePool = 75_000,
                    bootAmount = 200,
                    round1StartAt = "2026-01-01T02:00:00Z",
                    round2StartAt = "2026-01-01T02:30:00Z",
                    finalStartAt = "2026-01-01T03:00:00Z",
                ),
            )
        assertEquals("Updated Royal Cup", updated["name"])
        assertEquals("ak47", updated["variantId"])
        assertEquals(100, updated["maxPlayers"])
        assertEquals(500, updated["entryFee"])
        assertEquals(75_000, updated["prizePool"])
        assertEquals(200, updated["bootAmount"])

        val deleted = engine.deleteTournament(id)
        assertEquals(true, deleted["deleted"])
        assertTrue(engine.listTournaments().isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolveAllLiveTablesInStage(
        engine: TournamentEngine,
        tournamentId: String,
        stageNumber: Int,
        tokensByPlayerId: Map<String, String>,
    ) {
        val detail = engine.getTournamentDetail(tournamentId)
        val stages = detail["stages"] as List<Map<String, Any?>>
        val stage = stages.first { it["stageNumber"] == stageNumber }
        val tables = stage["tables"] as List<Map<String, Any?>>

        for (table in tables) {
            val seatIds = table["seatPlayerIds"] as List<String>
            val samplePlayerId = seatIds.first()
            val sampleToken = tokensByPlayerId.getValue(samplePlayerId)
            var guard = 0
            while (guard++ < 15) {
                val session = engine.getPlayerSession(tournamentId, samplePlayerId, sampleToken)
                val activeTable = session["table"] as? Map<String, Any?> ?: break
                if (activeTable["tableStatus"] == TournamentTableStatus.COMPLETED) {
                    break
                }
                val round = activeTable["round"] as? Map<String, Any?> ?: break
                if (round["status"] == "complete") {
                    break
                }
                val seats = round["seats"] as List<Map<String, Any?>>
                val activeIdx = (round["activePlayerIndex"] as Number).toInt()
                val actorId = seats[activeIdx]["id"] as String
                val actorToken = tokensByPlayerId.getValue(actorId)
                engine.performTableAction(tournamentId, actorId, actorToken, "pack")
            }
        }
    }
}

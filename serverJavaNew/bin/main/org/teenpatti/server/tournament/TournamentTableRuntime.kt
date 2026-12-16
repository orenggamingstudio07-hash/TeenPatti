package org.teenpatti.server.tournament

import org.teenpatti.server.common.AppException
import org.teenpatti.server.common.ClockProvider
import org.teenpatti.server.common.GameEventLog
import org.teenpatti.server.common.IdGenerator
import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.common.Scheduler
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.PlayerBankroll
import org.teenpatti.server.game.RoundParticipant
import org.teenpatti.server.game.RoundTableService
import org.teenpatti.server.infrastructure.persistence.RoundHistoryRepository
import org.teenpatti.server.platform.OperationsGameType
import org.teenpatti.server.platform.PlatformPlayerRef
import org.teenpatti.server.platform.PlatformWalletService
import org.teenpatti.server.platform.TeenPattiWalletStatement
import java.io.Closeable

/**
 * Runs a single knockout hand for one table inside a tournament stage.
 * Real-money boots, actions, and pot payouts settle via PlatformWalletService when platform-linked.
 */
internal class TournamentTableRuntime(
    val tournamentId: String,
    val tableState: TournamentTableState,
    private val config: GameConfig,
    private val playersById: () -> Map<String, TournamentPlayer>,
    private val roundHistoryRepository: RoundHistoryRepository?,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val randomSource: RandomSource,
    private val scheduler: Scheduler,
    private val platformWalletService: PlatformWalletService?,
    private val onStateChanged: (TournamentTableRuntime, String) -> Unit,
    private val onTableCompleted: (TournamentTableRuntime) -> Unit,
) {
    private val runtime =
        RoundTableService(
            config = config,
            store = null,
            roundHistoryRepository = roundHistoryRepository,
            clockProvider = clockProvider,
            idGenerator = idGenerator,
            randomSource = randomSource,
            scheduler = scheduler,
            instanceId = tableState.tableId,
            tableType = "tournament",
            existingState = null,
        )

    private var listenerHandle: Closeable? = null
    private var completionNotified: Boolean = false
    private var payoutCreditedRoundId: String? = null

    init {
        listenerHandle =
            runtime.registerListener { event ->
                handleRuntimeEvent(event.type)
            }
    }

    @Synchronized
    fun startHand(): Boolean {
        val allPlayers = playersById()
        val seatedPlayers =
            tableState.seatPlayerIds.mapNotNull { allPlayers[it] }.toMutableList()
        if (seatedPlayers.isEmpty()) {
            return false
        }
        if (seatedPlayers.size == 1) {
            completeByWalkover(seatedPlayers.first(), "Bye / sole remaining player at table.")
            return true
        }

        val handRoundId = "tourney:$tournamentId:s${tableState.stageNumber}:t${tableState.tableNumber}:${idGenerator.newId().take(8)}"
        val fundedPlayers = mutableListOf<TournamentPlayer>()
        val excludedPlayers = mutableListOf<TournamentPlayer>()

        for (player in seatedPlayers) {
            if (isPlatformLinked(player) && platformWalletService?.enabled() == true) {
                try {
                    platformWalletService.debit(
                        platformRef(player),
                        handRoundId,
                        "tp:$handRoundId:${player.id}:boot",
                        config.bootAmount,
                        TeenPattiWalletStatement.description(
                            config.bootAmount,
                            "debited",
                            "tournament boot",
                            handRoundId,
                            tableState.tableId,
                        ),
                    )
                    fundedPlayers.add(player)
                } catch (error: Exception) {
                    GameEventLog.error(
                        "tournament_boot_debit_failed",
                        error,
                        "tournamentId" to tournamentId,
                        "tableId" to tableState.tableId,
                        "playerId" to player.id,
                    )
                    player.status = TournamentPlayerStatus.ELIMINATED
                    player.eliminatedAt = clockProvider.nowIso()
                    player.eliminatedReason = error.message ?: "Insufficient wallet balance for table boot."
                    excludedPlayers.add(player)
                }
            } else {
                if (player.balance < config.bootAmount) {
                    player.status = TournamentPlayerStatus.ELIMINATED
                    player.eliminatedAt = clockProvider.nowIso()
                    player.eliminatedReason = "Insufficient balance for table boot."
                    excludedPlayers.add(player)
                } else {
                    fundedPlayers.add(player)
                }
            }
        }

        if (fundedPlayers.size < 2) {
            refundBoots(fundedPlayers, handRoundId)
            if (fundedPlayers.size == 1) {
                completeByWalkover(fundedPlayers.first(), "Opponent(s) unable to post table boot.")
                return true
            }
            tableState.status = TournamentTableStatus.COMPLETED
            tableState.completedAt = clockProvider.nowIso()
            tableState.walkoverReason = "No players able to post boot."
            notifyCompletionOnce()
            return false
        }

        tableState.seatPlayerIds = fundedPlayers.map { it.id }.toMutableList()
        runtime.state.playerBankrolls =
            fundedPlayers.map { player ->
                PlayerBankroll().apply {
                    id = player.id
                    balance = player.balance
                }
            }.toMutableList()

        val participants =
            fundedPlayers.map { player ->
                RoundParticipant().apply {
                    id = player.id
                    name = player.name
                    avatar = player.avatar
                    isBot = false
                    connected = player.connected
                    clientSeed = player.clientSeed
                }
            }

        try {
            runtime.startRound(participants, handRoundId)
            syncRuntimeState()
        } catch (error: Exception) {
            refundBoots(fundedPlayers, handRoundId)
            throw error
        }
        return true
    }

    @Synchronized
    fun performAction(playerId: String, type: String, payload: Map<String, Any?>): Map<String, Any?> {
        if (tableState.status == TournamentTableStatus.COMPLETED) {
            throw AppException.badRequest("tournament_table_completed", "This tournament table has already finished.")
        }
        val player =
            playersById()[playerId]
                ?: throw AppException.badRequest("tournament_player_not_found", "Player is not seated at this table.")
        if (!tableState.seatPlayerIds.contains(playerId)) {
            throw AppException.badRequest("tournament_player_not_seated", "Player is not seated at this table.")
        }
        val debitedAction = debitActionIfNeeded(player, type, payload)
        try {
            runtime.performAction(playerId, type, payload)
        } catch (error: Exception) {
            if (debitedAction != null) {
                refundAction(debitedAction, type)
            }
            throw error
        }
        syncRuntimeState()
        checkCompletionAndSettle()
        onStateChanged(this, "action:$type")
        return serializeTableForViewer(playerId)
    }

    @Synchronized
    fun serializeTableForViewer(viewerId: String?): Map<String, Any?> {
        val clientState = runtime.getTableState(viewerId)
        val response = LinkedHashMap<String, Any?>(clientState)
        response["tableId"] = tableState.tableId
        response["stageNumber"] = tableState.stageNumber
        response["tableNumber"] = tableState.tableNumber
        response["tableStatus"] = tableState.status
        response["winnerPlayerId"] = tableState.winnerPlayerId
        response["winnerName"] = tableState.winnerName
        response["walkoverReason"] = tableState.walkoverReason
        return response
    }

    @Synchronized
    fun shutdown() {
        listenerHandle?.close()
        listenerHandle = null
        runtime.shutdown()
    }

    private fun handleRuntimeEvent(reason: String) {
        synchronized(this) {
            syncRuntimeState()
            checkCompletionAndSettle()
        }
        onStateChanged(this, reason)
    }

    private fun syncRuntimeState() {
        val round = runtime.state.round
        tableState.round = round
        if (round != null) {
            val allPlayers = playersById()
            for (seat in round.seats) {
                val player = allPlayers[seat.id] ?: continue
                player.balance = seat.balance
            }
        }
    }

    private fun checkCompletionAndSettle() {
        if (completionNotified) {
            return
        }
        val round = runtime.state.round ?: return
        if (round.status != "complete") {
            return
        }
        // In single-hand tournament knockout, auto-close pending dealer tip with 0 so payout & promotion finalize cleanly
        if (round.dealerTipState?.pending == true) {
            val winnerId = round.dealerTipState!!.winnerId
            try {
                runtime.performAction(winnerId, "dealer_tip", mapOf("amount" to 0))
                syncRuntimeState()
            } catch (_: Exception) {
            }
        }
        val settledRound = runtime.state.round ?: return
        val result = settledRound.result ?: return
        creditHandWinnerIfNeeded(settledRound.id, result.winnerId, result.payout)

        tableState.status = TournamentTableStatus.COMPLETED
        tableState.winnerPlayerId = result.winnerId
        tableState.winnerName = result.winnerName
        tableState.winningHand = result.winningHand
        tableState.potAmount = settledRound.potAmount
        tableState.payout = result.payout
        tableState.completedAt = settledRound.settledAt ?: clockProvider.nowIso()

        val allPlayers = playersById()
        for (seatPlayerId in tableState.seatPlayerIds) {
            val player = allPlayers[seatPlayerId] ?: continue
            if (seatPlayerId == result.winnerId) {
                player.tablesWon += 1
                player.totalPotWon += result.payout
            } else {
                player.status = TournamentPlayerStatus.ELIMINATED
                player.eliminatedAt = tableState.completedAt
                player.eliminatedReason = "Eliminated in Stage ${tableState.stageNumber} (Table ${tableState.tableNumber})."
            }
        }
        notifyCompletionOnce()
    }

    private fun completeByWalkover(winner: TournamentPlayer, reason: String) {
        tableState.status = TournamentTableStatus.COMPLETED
        tableState.winnerPlayerId = winner.id
        tableState.winnerName = winner.name
        tableState.winningHand = "Walkover"
        tableState.walkoverReason = reason
        tableState.completedAt = clockProvider.nowIso()
        winner.tablesWon += 1
        notifyCompletionOnce()
    }

    private fun notifyCompletionOnce() {
        if (completionNotified) {
            return
        }
        completionNotified = true
        onTableCompleted(this)
    }

    private data class DebitedActionRef(
        val roundId: String,
        val operationKey: String,
        val amount: Int,
        val player: TournamentPlayer,
    )

    private fun debitActionIfNeeded(
        player: TournamentPlayer,
        type: String,
        payload: Map<String, Any?>,
    ): DebitedActionRef? {
        if (!isPlatformLinked(player) || platformWalletService?.enabled() != true) {
            return null
        }
        val roundId = runtime.currentRoundId() ?: return null
        val amount =
            try {
                runtime.quoteDebitForAction(player.id, type, payload)
            } catch (error: IllegalStateException) {
                throw AppException.badRequest("invalid_action", error.message ?: "Action is not allowed.")
            }
        if (amount <= 0) {
            return null
        }
        val seq = runtime.currentActionLogSize() + 1
        val operationKey = "tp:$roundId:${player.id}:$type:$seq"
        platformWalletService.debit(
            platformRef(player),
            roundId,
            operationKey,
            amount,
            TeenPattiWalletStatement.description(
                amount,
                "debited",
                "tournament $type",
                roundId,
                tableState.tableId,
            ),
            if (type == "dealer_tip") OperationsGameType.TIP else OperationsGameType.BET,
        )
        return DebitedActionRef(roundId, operationKey, amount, player)
    }

    private fun refundAction(debited: DebitedActionRef, type: String) {
        try {
            platformWalletService?.refund(
                platformRef(debited.player),
                debited.roundId,
                "${debited.operationKey}:refund",
                debited.amount,
                TeenPattiWalletStatement.description(
                    debited.amount,
                    "credited",
                    "tournament $type refund",
                    debited.roundId,
                    tableState.tableId,
                ),
                debited.operationKey,
            )
        } catch (error: Exception) {
            GameEventLog.error(
                "tournament_action_refund_failed",
                error,
                "tournamentId" to tournamentId,
                "tableId" to tableState.tableId,
                "playerId" to debited.player.id,
            )
        }
    }

    private fun refundBoots(players: List<TournamentPlayer>, handRoundId: String) {
        for (player in players) {
            if (!isPlatformLinked(player) || platformWalletService?.enabled() != true) {
                continue
            }
            try {
                platformWalletService.refund(
                    platformRef(player),
                    handRoundId,
                    "tp:$handRoundId:${player.id}:boot-refund",
                    config.bootAmount,
                    TeenPattiWalletStatement.description(
                        config.bootAmount,
                        "credited",
                        "tournament boot refund",
                        handRoundId,
                        tableState.tableId,
                    ),
                    "tp:$handRoundId:${player.id}:boot",
                )
            } catch (error: Exception) {
                GameEventLog.error(
                    "tournament_boot_refund_failed",
                    error,
                    "tournamentId" to tournamentId,
                    "tableId" to tableState.tableId,
                    "playerId" to player.id,
                )
            }
        }
    }

    private fun creditHandWinnerIfNeeded(roundId: String, winnerId: String, payout: Int) {
        if (payout <= 0 || payoutCreditedRoundId == roundId) {
            return
        }
        val winner = playersById()[winnerId] ?: return
        if (!isPlatformLinked(winner) || platformWalletService?.enabled() != true) {
            payoutCreditedRoundId = roundId
            return
        }
        platformWalletService.credit(
            platformRef(winner),
            roundId,
            "tp:$roundId:$winnerId:payout",
            payout,
            TeenPattiWalletStatement.description(
                payout,
                "credited",
                "tournament table payout",
                roundId,
                tableState.tableId,
            ),
        )
        payoutCreditedRoundId = roundId
    }

    private fun isPlatformLinked(player: TournamentPlayer): Boolean =
        !player.platformUserId.isNullOrBlank() || !player.platformToken.isNullOrBlank()

    private fun platformRef(player: TournamentPlayer): PlatformPlayerRef =
        PlatformPlayerRef(
            playerId = player.id,
            platformUserId = player.platformUserId,
            platformToken = player.platformToken,
            platformGameId = player.platformGameId,
            platformOperatorId = player.platformOperatorId,
            ip = player.lastKnownIp,
            isBot = false,
        )
}

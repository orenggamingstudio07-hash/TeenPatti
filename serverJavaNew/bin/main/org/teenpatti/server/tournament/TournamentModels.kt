package org.teenpatti.server.tournament

import org.teenpatti.server.game.RoundState

internal object TournamentStatus {
    const val REGISTRATION_OPEN = "registration_open"
    const val ROUND_1_LIVE = "round_1_live"
    const val ROUND_2_SCHEDULED = "round_2_scheduled"
    const val ROUND_2_LIVE = "round_2_live"
    const val FINAL_SCHEDULED = "final_scheduled"
    const val FINAL_LIVE = "final_live"
    const val COMPLETED = "completed"
    const val CANCELLED = "cancelled"
}

internal object TournamentPlayerStatus {
    const val REGISTERED = "registered"
    const val PLAYING = "playing"
    const val QUALIFIED = "qualified"
    const val ELIMINATED = "eliminated"
    const val CHAMPION = "champion"
}

internal object TournamentTableStatus {
    const val LIVE = "live"
    const val COMPLETED = "completed"
}

internal class TournamentState {
    var id: String = ""
    var version: Int = 0
    var name: String = ""
    var variantId: String = "classic"
    var status: String = TournamentStatus.REGISTRATION_OPEN
    var maxPlayers: Int = 100
    var seatsPerTable: Int = 5
    var entryFee: Int = 0
    var prizePool: Int = 0
    var bootAmount: Int = 100
    var currentStage: Int = 0
    var round1StartAt: String = ""
    var round2StartAt: String = ""
    var finalStartAt: String = ""
    var createdAt: String = ""
    var updatedAt: String = ""
    var completedAt: String? = null
    var cancelledReason: String? = null
    var championPlayerId: String? = null
    var championName: String? = null
    var prizeAwarded: Boolean = false
    var players: MutableList<TournamentPlayer> = mutableListOf()
    var stages: MutableList<TournamentStageState> = mutableListOf()
}

internal class TournamentPlayer {
    var id: String = ""
    var tokenHash: String = ""
    var clientSeed: String = ""
    var name: String = ""
    var avatar: String = "player"
    var balance: Int = 0
    var status: String = TournamentPlayerStatus.REGISTERED
    var highestRoundReached: Int = 0
    var tablesWon: Int = 0
    var totalPotWon: Int = 0
    var entryFeePaid: Int = 0
    var entryFeeRefunded: Boolean = false
    var prizeWon: Int = 0
    var currentTableId: String? = null
    var registeredAt: String = ""
    var eliminatedAt: String? = null
    var eliminatedReason: String? = null
    var connected: Boolean = true
    var platformUserId: String? = null
    var platformToken: String? = null
    var platformGameId: Int? = null
    var platformOperatorId: String? = null
    var platformUsername: String? = null
    var platformCurrency: String? = null
    var platformBalanceSnapshot: Int? = null
    var lastKnownIp: String? = null
}

internal class TournamentStageState {
    var stageNumber: Int = 1
    var name: String = "Round 1"
    var scheduledAt: String = ""
    var startedAt: String? = null
    var completedAt: String? = null
    var status: String = "scheduled"
    var entrantPlayerIds: MutableList<String> = mutableListOf()
    var winnerPlayerIds: MutableList<String> = mutableListOf()
    var tables: MutableList<TournamentTableState> = mutableListOf()
}

internal class TournamentTableState {
    var tableId: String = ""
    var stageNumber: Int = 1
    var tableNumber: Int = 1
    var status: String = TournamentTableStatus.LIVE
    var seatPlayerIds: MutableList<String> = mutableListOf()
    var winnerPlayerId: String? = null
    var winnerName: String? = null
    var winningHand: String? = null
    var potAmount: Int = 0
    var payout: Int = 0
    var startedAt: String = ""
    var completedAt: String? = null
    var walkoverReason: String? = null
    var round: RoundState? = null
}

internal class TournamentLeaderboardEntry {
    var rank: Int = 0
    var playerId: String = ""
    var name: String = ""
    var status: String = TournamentPlayerStatus.REGISTERED
    var highestRoundReached: Int = 0
    var tablesWon: Int = 0
    var totalPotWon: Int = 0
    var prizeWon: Int = 0
    var entryFeePaid: Int = 0
    var currentTableId: String? = null
    var isViewer: Boolean = false
}

internal interface TournamentRepository {
    fun loadTournament(tournamentId: String): TournamentState?

    fun saveTournament(state: TournamentState): TournamentState

    fun deleteTournament(tournamentId: String): Boolean

    fun listTournaments(): List<TournamentState>
}

internal interface TournamentRealtimeGateway {
    fun publishTournamentUpdated(tournamentId: String, reason: String)
}

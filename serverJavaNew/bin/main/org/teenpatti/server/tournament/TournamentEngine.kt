package org.teenpatti.server.tournament

import org.teenpatti.server.common.ApiSupport
import org.teenpatti.server.common.AppException
import org.teenpatti.server.common.ClockProvider
import org.teenpatti.server.common.GameEventLog
import org.teenpatti.server.common.IdGenerator
import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.common.ScheduledTask
import org.teenpatti.server.common.Scheduler
import org.teenpatti.server.common.TokenSupport
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.infrastructure.persistence.RoundHistoryRepository
import org.teenpatti.server.platform.OperationsGameType
import org.teenpatti.server.platform.PlatformPlayerRef
import org.teenpatti.server.platform.PlatformSession
import org.teenpatti.server.platform.PlatformWalletService
import org.teenpatti.server.platform.TeenPattiWalletStatement
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

internal data class CreateTournamentCommand(
    val name: String,
    val variantId: String,
    val maxPlayers: Int,
    val entryFee: Int,
    val prizePool: Int,
    val bootAmount: Int?,
    val round1StartAt: String,
    val round2StartAt: String,
    val finalStartAt: String,
)

internal data class UpdateTournamentCommand(
    val name: String? = null,
    val variantId: String? = null,
    val maxPlayers: Int? = null,
    val entryFee: Int? = null,
    val prizePool: Int? = null,
    val bootAmount: Int? = null,
    val round1StartAt: String? = null,
    val round2StartAt: String? = null,
    val finalStartAt: String? = null,
)

internal data class RegisterTournamentResult(
    val tournamentId: String,
    val playerId: String,
    val playerToken: String,
    val tournament: Map<String, Any?>,
)

/**
 * Standalone 3-round knockout Tournament Engine for Teen Patti.
 *
 * Bracket structure (5 seats per table, max 125 players = 5 * 5 * 5):
 *  - Stage 1 (Round 1): ceil(N / 5) balanced tables (e.g. 100 players -> 20 tables of 5) -> table winners advance
 *  - Stage 2 (Round 2): scheduled at round2StartAt; ceil(W1 / 5) balanced tables (e.g. 20 -> 4 tables of 5) -> table winners advance
 *  - Stage 3 (Final):   scheduled at finalStartAt; 1 table of finalists -> Final winner wins separate tournament prizePool
 */
internal class TournamentEngine(
    private val repository: TournamentRepository,
    private val variantConfigs: Map<String, GameConfig>,
    private val roundHistoryRepository: RoundHistoryRepository?,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val randomSource: RandomSource,
    private val scheduler: Scheduler,
    private val platformWalletService: PlatformWalletService?,
    private val realtimeGateway: TournamentRealtimeGateway?,
) {
    private val tournaments = ConcurrentHashMap<String, TournamentState>()
    private val liveRuntimes = ConcurrentHashMap<String, ConcurrentHashMap<String, TournamentTableRuntime>>()
    private var tickerTask: ScheduledTask? = null

    @Volatile
    private var running = false

    fun initialize() {
        if (running) {
            return
        }
        running = true
        for (saved in repository.listTournaments()) {
            tournaments[saved.id] = saved
        }
        scheduleNextTick()
    }

    fun shutdown() {
        running = false
        tickerTask?.cancel()
        tickerTask = null
        liveRuntimes.values.forEach { tableMap ->
            tableMap.values.forEach { it.shutdown() }
        }
        liveRuntimes.clear()
    }

    fun createTournament(command: CreateTournamentCommand): Map<String, Any?> {
        val name = command.name.trim()
        if (name.length < 3 || name.length > 80) {
            throw AppException.badRequest("tournament_name_invalid", "Tournament name must be between 3 and 80 characters.")
        }
        val variantId = ApiSupport.normalizeVariantId(command.variantId)
        val variantConfig =
            variantConfigs[variantId]
                ?: throw AppException.badRequest("unsupported_variant", "Unsupported game variant: $variantId")
        if (command.maxPlayers < MIN_TOURNAMENT_PLAYERS || command.maxPlayers > MAX_TOURNAMENT_PLAYERS) {
            throw AppException.badRequest(
                "tournament_max_players_invalid",
                "Max players must be between $MIN_TOURNAMENT_PLAYERS and $MAX_TOURNAMENT_PLAYERS (3 rounds of 5-seat tables).",
            )
        }
        if (command.entryFee < 0) {
            throw AppException.badRequest("tournament_entry_fee_invalid", "Entry fee cannot be negative.")
        }
        if (command.prizePool < 0) {
            throw AppException.badRequest("tournament_prize_invalid", "Winning prize cannot be negative.")
        }
        val bootAmount = (command.bootAmount ?: variantConfig.bootAmount).coerceAtLeast(10)
        val r1Instant = parseIsoInstant(command.round1StartAt, "round1StartAt")
        val r2Instant = parseIsoInstant(command.round2StartAt, "round2StartAt")
        val finalInstant = parseIsoInstant(command.finalStartAt, "finalStartAt")
        if (r2Instant.isBefore(r1Instant)) {
            throw AppException.badRequest("tournament_schedule_invalid", "Round 2 start time must be after Round 1 start time.")
        }
        if (finalInstant.isBefore(r2Instant)) {
            throw AppException.badRequest("tournament_schedule_invalid", "Final round start time must be after Round 2 start time.")
        }

        val now = clockProvider.nowIso()
        val state =
            TournamentState().apply {
                id = "trn-${idGenerator.newId().take(10)}"
                this.name = name
                this.variantId = variantId
                this.status = TournamentStatus.REGISTRATION_OPEN
                this.maxPlayers = command.maxPlayers
                this.seatsPerTable = SEATS_PER_TABLE
                this.entryFee = command.entryFee
                this.prizePool = command.prizePool
                this.bootAmount = bootAmount
                this.currentStage = 0
                this.round1StartAt = r1Instant.toString()
                this.round2StartAt = r2Instant.toString()
                this.finalStartAt = finalInstant.toString()
                this.createdAt = now
                this.updatedAt = now
            }

        val saved = persist(state)
        realtimeGateway?.publishTournamentUpdated(saved.id, "tournament_created")
        return serializeTournamentSummary(saved, null)
    }

    fun updateTournament(tournamentId: String, command: UpdateTournamentCommand): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        val payload =
            synchronized(state) {
                if (state.status == TournamentStatus.COMPLETED || state.status == TournamentStatus.CANCELLED) {
                    throw AppException.badRequest(
                        "tournament_not_editable",
                        "Completed or cancelled tournaments cannot be edited.",
                    )
                }
                val isRegistrationOpen = state.status == TournamentStatus.REGISTRATION_OPEN

                command.name?.let { rawName ->
                    val trimmed = rawName.trim()
                    if (trimmed.length < 3 || trimmed.length > 80) {
                        throw AppException.badRequest("tournament_name_invalid", "Tournament name must be between 3 and 80 characters.")
                    }
                    state.name = trimmed
                }

                command.variantId?.let { rawVariant ->
                    val normalizedVariant = ApiSupport.normalizeVariantId(rawVariant)
                    if (normalizedVariant != state.variantId) {
                        if (!isRegistrationOpen) {
                            throw AppException.badRequest("tournament_variant_locked", "Variant cannot be changed after Round 1 starts.")
                        }
                        if (!variantConfigs.containsKey(normalizedVariant)) {
                            throw AppException.badRequest("unsupported_variant", "Unsupported game variant: $normalizedVariant")
                        }
                        state.variantId = normalizedVariant
                    }
                }

                command.maxPlayers?.let { nextMax ->
                    if (nextMax < MIN_TOURNAMENT_PLAYERS || nextMax > MAX_TOURNAMENT_PLAYERS) {
                        throw AppException.badRequest(
                            "tournament_max_players_invalid",
                            "Max players must be between $MIN_TOURNAMENT_PLAYERS and $MAX_TOURNAMENT_PLAYERS.",
                        )
                    }
                    if (nextMax < state.players.size) {
                        throw AppException.badRequest(
                            "tournament_max_players_below_registered",
                            "Max players ($nextMax) cannot be less than currently registered players (${state.players.size}).",
                        )
                    }
                    state.maxPlayers = nextMax
                }

                command.entryFee?.let { nextFee ->
                    if (nextFee < 0) {
                        throw AppException.badRequest("tournament_entry_fee_invalid", "Entry fee cannot be negative.")
                    }
                    if (nextFee != state.entryFee && state.players.isNotEmpty()) {
                        throw AppException.badRequest(
                            "tournament_entry_fee_locked",
                            "Entry fee cannot be changed after players have registered.",
                        )
                    }
                    state.entryFee = nextFee
                }

                command.prizePool?.let { nextPrize ->
                    if (nextPrize < 0) {
                        throw AppException.badRequest("tournament_prize_invalid", "Winning prize cannot be negative.")
                    }
                    state.prizePool = nextPrize
                }

                command.bootAmount?.let { nextBoot ->
                    if (nextBoot < 10) {
                        throw AppException.badRequest("tournament_boot_invalid", "Table boot amount must be at least 10.")
                    }
                    state.bootAmount = nextBoot
                }

                val nextR1 = command.round1StartAt?.let { parseIsoInstant(it, "round1StartAt") } ?: parseIsoInstant(state.round1StartAt, "round1StartAt")
                val nextR2 = command.round2StartAt?.let { parseIsoInstant(it, "round2StartAt") } ?: parseIsoInstant(state.round2StartAt, "round2StartAt")
                val nextFinal = command.finalStartAt?.let { parseIsoInstant(it, "finalStartAt") } ?: parseIsoInstant(state.finalStartAt, "finalStartAt")
                if (nextR2.isBefore(nextR1)) {
                    throw AppException.badRequest("tournament_schedule_invalid", "Round 2 start time must be after Round 1 start time.")
                }
                if (nextFinal.isBefore(nextR2)) {
                    throw AppException.badRequest("tournament_schedule_invalid", "Final round start time must be after Round 2 start time.")
                }
                state.round1StartAt = nextR1.toString()
                state.round2StartAt = nextR2.toString()
                state.finalStartAt = nextFinal.toString()

                state.updatedAt = clockProvider.nowIso()
                persist(state)
                serializeTournamentDetail(state, null, includeTableRuntimes = false)
            }
        realtimeGateway?.publishTournamentUpdated(state.id, "tournament_updated")
        return payload
    }

    fun deleteTournament(tournamentId: String): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        synchronized(state) {
            shutdownRuntimes(state.id)
            if (state.status != TournamentStatus.COMPLETED && state.status != TournamentStatus.CANCELLED) {
                for (player in state.players) {
                    refundEntryFeeIfNeeded(state, player)
                }
            }
            tournaments.remove(state.id)
            repository.deleteTournament(state.id)
        }
        realtimeGateway?.publishTournamentUpdated(tournamentId, "tournament_deleted")
        return linkedMapOf(
            "id" to tournamentId,
            "deleted" to true,
        )
    }

    fun listTournaments(variantFilter: String? = null): List<Map<String, Any?>> {
        val normalizedVariant = variantFilter?.trim()?.lowercase()?.takeIf { it.isNotBlank() && it != "all" }
        return tournaments.values
            .filter { normalizedVariant == null || it.variantId == normalizedVariant }
            .sortedByDescending { it.createdAt }
            .map { serializeTournamentSummary(it, null) }
    }

    fun getTournamentDetail(tournamentId: String, viewerPlayerId: String? = null): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        return synchronized(state) {
            serializeTournamentDetail(state, viewerPlayerId, includeTableRuntimes = false)
        }
    }

    fun getLeaderboard(tournamentId: String, viewerPlayerId: String? = null): List<Map<String, Any?>> {
        val state = requireTournament(tournamentId)
        return synchronized(state) {
            computeLeaderboard(state, viewerPlayerId).map(::serializeLeaderboardEntry)
        }
    }

    fun registerPlayer(
        tournamentId: String,
        playerName: String?,
        clientSeed: String?,
        platformSession: PlatformSession? = null,
        clientIp: String? = null,
    ): RegisterTournamentResult {
        val state = requireTournament(tournamentId)
        val result =
            synchronized(state) {
                if (state.status != TournamentStatus.REGISTRATION_OPEN) {
                    throw AppException.badRequest("tournament_registration_closed", "Registration for this tournament is closed.")
                }
                if (state.players.size >= state.maxPlayers) {
                    throw AppException.badRequest("tournament_full", "This tournament is full (${state.maxPlayers}/${state.maxPlayers}).")
                }
                if (platformSession != null) {
                    val existing = state.players.firstOrNull { it.platformUserId == platformSession.userId }
                    if (existing != null) {
                        throw AppException.badRequest("tournament_already_registered", "You are already registered in this tournament.")
                    }
                }
                val variantConfig = variantConfigs[state.variantId] ?: variantConfigs.values.first()
                val rawToken = idGenerator.newId()
                val playerId = idGenerator.newId()
                val normalizedName =
                    platformSession?.user?.username?.trim()?.takeIf { it.isNotBlank() }
                        ?: playerName?.trim()?.takeIf { it.isNotBlank() }?.take(24)
                        ?: "Player_${playerId.take(4)}"
                val startingBalance =
                    if (platformSession != null) {
                        platformSession.user.balance
                    } else {
                        variantConfig.initialBalance
                    }
                if (startingBalance < state.entryFee) {
                    throw AppException.badRequest(
                        "tournament_insufficient_balance",
                        "Insufficient balance to pay the tournament entry fee (${state.entryFee}).",
                    )
                }

                val player =
                    TournamentPlayer().apply {
                        id = playerId
                        tokenHash = TokenSupport.hashToken(rawToken)
                        this.clientSeed = TokenSupport.requireClientSeed(clientSeed)
                        name = normalizedName
                        balance = startingBalance - state.entryFee
                        status = TournamentPlayerStatus.REGISTERED
                        highestRoundReached = 0
                        entryFeePaid = state.entryFee
                        registeredAt = clockProvider.nowIso()
                        connected = true
                        if (platformSession != null) {
                            platformUserId = platformSession.userId
                            platformToken = platformSession.token
                            platformGameId = platformSession.gameId
                            platformOperatorId = platformSession.partnerCode
                            platformUsername = platformSession.user.username
                            platformCurrency = platformSession.user.currency
                            platformBalanceSnapshot = startingBalance - state.entryFee
                            lastKnownIp = clientIp
                        }
                    }

                if (state.entryFee > 0 && platformSession != null && platformWalletService?.enabled() == true) {
                    platformWalletService.debit(
                        platformRef(player),
                        state.id,
                        "tp:tourney:${state.id}:${player.id}:entry",
                        state.entryFee,
                        TeenPattiWalletStatement.description(
                            state.entryFee,
                            "debited",
                            "tournament entry fee",
                            state.id,
                            state.name,
                        ),
                    )
                }

                state.players.add(player)
                state.updatedAt = clockProvider.nowIso()
                persist(state)
                RegisterTournamentResult(
                    tournamentId = state.id,
                    playerId = player.id,
                    playerToken = rawToken,
                    tournament = serializePlayerSession(state, player),
                )
            }
        realtimeGateway?.publishTournamentUpdated(state.id, "player_registered")
        return result
    }

    fun unregisterPlayer(tournamentId: String, playerId: String, playerToken: String): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        val payload =
            synchronized(state) {
                val player = authenticatePlayer(state, playerId, playerToken)
                if (state.status != TournamentStatus.REGISTRATION_OPEN) {
                    throw AppException.badRequest("tournament_already_started", "Cannot unregister after the tournament has started.")
                }
                refundEntryFeeIfNeeded(state, player)
                state.players.removeIf { it.id == player.id }
                state.updatedAt = clockProvider.nowIso()
                persist(state)
                serializeTournamentSummary(state, null)
            }
        realtimeGateway?.publishTournamentUpdated(state.id, "player_unregistered")
        return payload
    }

    fun getPlayerSession(tournamentId: String, playerId: String, playerToken: String): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        return synchronized(state) {
            val player = authenticatePlayer(state, playerId, playerToken)
            serializePlayerSession(state, player)
        }
    }

    fun markPlayerConnection(tournamentId: String, playerId: String, connected: Boolean) {
        val state = tournaments[tournamentId] ?: return
        synchronized(state) {
            val player = state.players.firstOrNull { it.id == playerId } ?: return
            player.connected = connected
        }
    }

    fun performTableAction(
        tournamentId: String,
        playerId: String,
        playerToken: String,
        type: String,
        payload: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        val runtime =
            synchronized(state) {
                val player = authenticatePlayer(state, playerId, playerToken)
                val tableId =
                    player.currentTableId
                        ?: throw AppException.badRequest("tournament_not_seated", "You are not currently seated at an active tournament table.")
                liveRuntimes[state.id]?.get(tableId)
                    ?: throw AppException.badRequest("tournament_table_inactive", "Your tournament table is not currently live.")
            }
        runtime.performAction(playerId, type, payload)
        return synchronized(state) {
            val player = state.players.first { it.id == playerId }
            serializePlayerSession(state, player)
        }
    }

    /**
     * Admin action: immediately starts whichever stage is next (Round 1, Round 2, or Final)
     * without waiting for the scheduled wall-clock timestamp.
     */
    fun adminStartNextStage(tournamentId: String): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        val reason =
            synchronized(state) {
                when (state.status) {
                    TournamentStatus.REGISTRATION_OPEN -> {
                        startRound1Locked(state)
                        "round_1_started"
                    }
                    TournamentStatus.ROUND_2_SCHEDULED -> {
                        startRound2Locked(state)
                        "round_2_started"
                    }
                    TournamentStatus.FINAL_SCHEDULED -> {
                        startFinalLocked(state)
                        "final_started"
                    }
                    else ->
                        throw AppException.badRequest(
                            "tournament_stage_not_startable",
                            "Tournament is currently in status '${state.status}' and cannot start a new stage right now.",
                        )
                }
            }
        realtimeGateway?.publishTournamentUpdated(state.id, reason)
        return synchronized(state) {
            serializeTournamentDetail(state, null, includeTableRuntimes = false)
        }
    }

    fun cancelTournament(tournamentId: String, reason: String? = null): Map<String, Any?> {
        val state = requireTournament(tournamentId)
        val payload =
            synchronized(state) {
                if (state.status == TournamentStatus.COMPLETED || state.status == TournamentStatus.CANCELLED) {
                    throw AppException.badRequest("tournament_already_finished", "Tournament is already ${state.status}.")
                }
                shutdownRuntimes(state.id)
                for (player in state.players) {
                    refundEntryFeeIfNeeded(state, player)
                }
                state.status = TournamentStatus.CANCELLED
                state.cancelledReason = reason?.trim()?.takeIf { it.isNotBlank() } ?: "Cancelled by admin."
                state.completedAt = clockProvider.nowIso()
                state.updatedAt = clockProvider.nowIso()
                persist(state)
                serializeTournamentDetail(state, null, includeTableRuntimes = false)
            }
        realtimeGateway?.publishTournamentUpdated(state.id, "tournament_cancelled")
        return payload
    }

    /**
     * Evaluates scheduled start times for all tournaments. Publicly callable in tests with a fixed clock.
     */
    fun processScheduledTransitions() {
        val now = clockProvider.now()
        for (state in tournaments.values) {
            var updatedReason: String? = null
            synchronized(state) {
                when (state.status) {
                    TournamentStatus.REGISTRATION_OPEN -> {
                        val r1 = parseInstantOrNull(state.round1StartAt)
                        if (r1 != null && !now.isBefore(r1)) {
                            updatedReason = startRound1Locked(state)
                        }
                    }
                    TournamentStatus.ROUND_2_SCHEDULED -> {
                        val r2 = parseInstantOrNull(state.round2StartAt)
                        if (r2 != null && !now.isBefore(r2)) {
                            updatedReason = startRound2Locked(state)
                        }
                    }
                    TournamentStatus.FINAL_SCHEDULED -> {
                        val finalAt = parseInstantOrNull(state.finalStartAt)
                        if (finalAt != null && !now.isBefore(finalAt)) {
                            updatedReason = startFinalLocked(state)
                        }
                    }
                }
            }
            if (updatedReason != null) {
                realtimeGateway?.publishTournamentUpdated(state.id, updatedReason!!)
            }
        }
    }

    private fun startRound1Locked(state: TournamentState): String {
        if (state.players.size < MIN_TOURNAMENT_PLAYERS) {
            for (player in state.players) {
                refundEntryFeeIfNeeded(state, player)
            }
            state.status = TournamentStatus.CANCELLED
            state.cancelledReason = "Minimum $MIN_TOURNAMENT_PLAYERS players required to start Round 1."
            state.completedAt = clockProvider.nowIso()
            state.updatedAt = clockProvider.nowIso()
            persist(state)
            return "tournament_cancelled_min_players"
        }
        val entrants = state.players.toList()
        launchStageLocked(
            state = state,
            stageNumber = 1,
            stageName = "Round 1",
            scheduledAt = state.round1StartAt,
            entrants = entrants,
            liveStatus = TournamentStatus.ROUND_1_LIVE,
        )
        return "round_1_started"
    }

    private fun startRound2Locked(state: TournamentState): String {
        val entrants = state.players.filter { it.status == TournamentPlayerStatus.QUALIFIED }
        if (entrants.isEmpty()) {
            state.status = TournamentStatus.CANCELLED
            state.cancelledReason = "No qualified players remaining for Round 2."
            state.completedAt = clockProvider.nowIso()
            state.updatedAt = clockProvider.nowIso()
            persist(state)
            return "tournament_cancelled_no_entrants"
        }
        if (entrants.size == 1) {
            crownChampionLocked(state, entrants.first())
            return "tournament_completed"
        }
        launchStageLocked(
            state = state,
            stageNumber = 2,
            stageName = "Round 2",
            scheduledAt = state.round2StartAt,
            entrants = entrants,
            liveStatus = TournamentStatus.ROUND_2_LIVE,
        )
        return "round_2_started"
    }

    private fun startFinalLocked(state: TournamentState): String {
        val entrants = state.players.filter { it.status == TournamentPlayerStatus.QUALIFIED }
        if (entrants.isEmpty()) {
            state.status = TournamentStatus.CANCELLED
            state.cancelledReason = "No finalists remaining for Final round."
            state.completedAt = clockProvider.nowIso()
            state.updatedAt = clockProvider.nowIso()
            persist(state)
            return "tournament_cancelled_no_finalists"
        }
        if (entrants.size == 1) {
            crownChampionLocked(state, entrants.first())
            return "tournament_completed"
        }
        launchStageLocked(
            state = state,
            stageNumber = 3,
            stageName = "Final Round",
            scheduledAt = state.finalStartAt,
            entrants = entrants,
            liveStatus = TournamentStatus.FINAL_LIVE,
        )
        return "final_started"
    }

    private fun launchStageLocked(
        state: TournamentState,
        stageNumber: Int,
        stageName: String,
        scheduledAt: String,
        entrants: List<TournamentPlayer>,
        liveStatus: String,
    ) {
        shutdownRuntimes(state.id)
        val now = clockProvider.nowIso()
        val shuffled = entrants.toMutableList()
        for (i in shuffled.lastIndex downTo 1) {
            val j = randomSource.nextInt(i + 1)
            val tmp = shuffled[i]
            shuffled[i] = shuffled[j]
            shuffled[j] = tmp
        }

        val groups =
            if (stageNumber == 3 && shuffled.size <= state.seatsPerTable) {
                listOf(shuffled)
            } else {
                partitionIntoBalancedTables(shuffled, state.seatsPerTable)
            }

        val stage =
            TournamentStageState().apply {
                this.stageNumber = stageNumber
                this.name = stageName
                this.scheduledAt = scheduledAt
                this.startedAt = now
                this.status = "live"
                this.entrantPlayerIds = shuffled.map { it.id }.toMutableList()
            }

        val tableMap = ConcurrentHashMap<String, TournamentTableRuntime>()
        liveRuntimes[state.id] = tableMap
        val runtimesToStart = mutableListOf<TournamentTableRuntime>()

        groups.forEachIndexed { idx, group ->
            val tableNumber = idx + 1
            val tableId = "${state.id}-s$stageNumber-t$tableNumber"
            val tableState =
                TournamentTableState().apply {
                    this.tableId = tableId
                    this.stageNumber = stageNumber
                    this.tableNumber = tableNumber
                    this.status = TournamentTableStatus.LIVE
                    this.seatPlayerIds = group.map { it.id }.toMutableList()
                    this.startedAt = now
                }
            stage.tables.add(tableState)

            for (player in group) {
                player.status = TournamentPlayerStatus.PLAYING
                player.highestRoundReached = maxOf(player.highestRoundReached, stageNumber)
                player.currentTableId = tableId
            }

            val runtime =
                TournamentTableRuntime(
                    tournamentId = state.id,
                    tableState = tableState,
                    config = buildTableConfig(state, tableId),
                    playersById = { state.players.associateBy { it.id } },
                    roundHistoryRepository = roundHistoryRepository,
                    clockProvider = clockProvider,
                    idGenerator = idGenerator,
                    randomSource = randomSource,
                    scheduler = scheduler,
                    platformWalletService = platformWalletService,
                    onStateChanged = { _, reason ->
                        synchronized(state) {
                            state.updatedAt = clockProvider.nowIso()
                            persist(state)
                        }
                        realtimeGateway?.publishTournamentUpdated(state.id, reason)
                    },
                    onTableCompleted = { completedRuntime ->
                        handleTableCompleted(state, stageNumber, completedRuntime)
                    },
                )
            tableMap[tableId] = runtime
            runtimesToStart.add(runtime)
        }

        state.stages.removeIf { it.stageNumber == stageNumber }
        state.stages.add(stage)
        state.currentStage = stageNumber
        state.status = liveStatus
        state.updatedAt = now
        persist(state)

        for (runtime in runtimesToStart) {
            runtime.startHand()
        }
    }

    private fun handleTableCompleted(
        state: TournamentState,
        stageNumber: Int,
        completedRuntime: TournamentTableRuntime,
    ) {
        var broadcastReason: String? = null
        synchronized(state) {
            val stage = state.stages.firstOrNull { it.stageNumber == stageNumber } ?: return
            val winnerId = completedRuntime.tableState.winnerPlayerId
            if (winnerId != null && !stage.winnerPlayerIds.contains(winnerId)) {
                stage.winnerPlayerIds.add(winnerId)
            }
            if (winnerId != null) {
                val winner = state.players.firstOrNull { it.id == winnerId }
                if (winner != null && stageNumber < 3) {
                    winner.status = TournamentPlayerStatus.QUALIFIED
                }
            }

            val allCompleted = stage.tables.all { it.status == TournamentTableStatus.COMPLETED }
            if (allCompleted && stage.status != "completed") {
                stage.status = "completed"
                stage.completedAt = clockProvider.nowIso()
                for (player in state.players) {
                    player.currentTableId = null
                }
                shutdownRuntimes(state.id)

                val winners =
                    stage.winnerPlayerIds.mapNotNull { id -> state.players.firstOrNull { it.id == id } }

                broadcastReason =
                    when {
                        winners.isEmpty() -> {
                            state.status = TournamentStatus.CANCELLED
                            state.cancelledReason = "No winners produced in Stage $stageNumber."
                            state.completedAt = clockProvider.nowIso()
                            "tournament_cancelled"
                        }
                        stageNumber == 3 || winners.size == 1 -> {
                            crownChampionLocked(state, winners.first())
                            "tournament_completed"
                        }
                        stageNumber == 1 && winners.size > state.seatsPerTable -> {
                            winners.forEach { it.status = TournamentPlayerStatus.QUALIFIED }
                            state.status = TournamentStatus.ROUND_2_SCHEDULED
                            "round_1_completed"
                        }
                        else -> {
                            winners.forEach { it.status = TournamentPlayerStatus.QUALIFIED }
                            state.status = TournamentStatus.FINAL_SCHEDULED
                            if (stageNumber == 1) "round_1_completed_to_final" else "round_2_completed"
                        }
                    }
            } else {
                broadcastReason = "table_completed"
            }

            state.updatedAt = clockProvider.nowIso()
            persist(state)
        }
        if (broadcastReason != null) {
            realtimeGateway?.publishTournamentUpdated(state.id, broadcastReason!!)
        }
    }

    private fun crownChampionLocked(state: TournamentState, champion: TournamentPlayer) {
        val now = clockProvider.nowIso()
        champion.status = TournamentPlayerStatus.CHAMPION
        champion.highestRoundReached = 3
        champion.currentTableId = null
        state.championPlayerId = champion.id
        state.championName = champion.name
        state.status = TournamentStatus.COMPLETED
        state.completedAt = now
        state.updatedAt = now

        if (!state.prizeAwarded && state.prizePool > 0) {
            if (isPlatformLinked(champion) && platformWalletService?.enabled() == true) {
                platformWalletService.credit(
                    platformRef(champion),
                    state.id,
                    "tp:tourney:${state.id}:${champion.id}:prize",
                    state.prizePool,
                    TeenPattiWalletStatement.description(
                        state.prizePool,
                        "credited",
                        "tournament champion prize",
                        state.id,
                        state.name,
                    ),
                    gameType = OperationsGameType.BONUS,
                )
            }
            champion.balance += state.prizePool
            champion.prizeWon = state.prizePool
            if (champion.platformBalanceSnapshot != null) {
                champion.platformBalanceSnapshot = champion.platformBalanceSnapshot!! + state.prizePool
            }
            state.prizeAwarded = true
        }
        persist(state)
    }

    private fun refundEntryFeeIfNeeded(state: TournamentState, player: TournamentPlayer) {
        if (player.entryFeePaid <= 0 || player.entryFeeRefunded) {
            return
        }
        if (isPlatformLinked(player) && platformWalletService?.enabled() == true) {
            try {
                platformWalletService.refund(
                    platformRef(player),
                    state.id,
                    "tp:tourney:${state.id}:${player.id}:entry:refund",
                    player.entryFeePaid,
                    TeenPattiWalletStatement.description(
                        player.entryFeePaid,
                        "credited",
                        "tournament entry fee refund",
                        state.id,
                        state.name,
                    ),
                    "tp:tourney:${state.id}:${player.id}:entry",
                )
            } catch (error: Exception) {
                GameEventLog.error(
                    "tournament_entry_refund_failed",
                    error,
                    "tournamentId" to state.id,
                    "playerId" to player.id,
                )
            }
        }
        player.balance += player.entryFeePaid
        player.entryFeeRefunded = true
    }

    private fun buildTableConfig(state: TournamentState, tableId: String): GameConfig {
        val base = variantConfigs[state.variantId] ?: variantConfigs.values.first()
        return GameConfig().apply {
            this.tableId = tableId
            this.variant = base.variant
            this.bootAmount = state.bootAmount
            this.maxPotAmount = maxOf(base.maxPotAmount, state.bootAmount * 100)
            this.minStake = minOf(base.minStake, state.bootAmount)
            this.maxStake = maxOf(base.maxStake, state.bootAmount * 64)
            this.maxRoundsBeforeForcedShow = base.maxRoundsBeforeForcedShow
            this.playerCount = state.seatsPerTable
            this.casinoBootCommissionPercent = base.casinoBootCommissionPercent
            this.casinoWinCommissionPercent = base.casinoWinCommissionPercent
            this.initialBalance = base.initialBalance
            this.turnDurationMs = base.turnDurationMs
            this.allowA23Sequence = base.allowA23Sequence
            this.allowAkqSequence = base.allowAkqSequence
            this.sequenceRankingMode = base.sequenceRankingMode
        }
    }

    private fun computeLeaderboard(
        state: TournamentState,
        viewerPlayerId: String?,
    ): List<TournamentLeaderboardEntry> {
        val sorted =
            state.players.sortedWith(
                compareByDescending<TournamentPlayer> { it.status == TournamentPlayerStatus.CHAMPION }
                    .thenByDescending { it.highestRoundReached }
                    .thenByDescending { statusSortWeight(it.status) }
                    .thenByDescending { it.tablesWon }
                    .thenByDescending { it.totalPotWon }
                    .thenByDescending { it.eliminatedAt ?: "9999-12-31T23:59:59Z" }
                    .thenBy { it.registeredAt },
            )
        return sorted.mapIndexed { idx, player ->
            TournamentLeaderboardEntry().apply {
                rank = idx + 1
                playerId = player.id
                name = player.name
                status = player.status
                highestRoundReached = player.highestRoundReached
                tablesWon = player.tablesWon
                totalPotWon = player.totalPotWon
                prizeWon = player.prizeWon
                entryFeePaid = player.entryFeePaid
                currentTableId = player.currentTableId
                isViewer = viewerPlayerId != null && player.id == viewerPlayerId
            }
        }
    }

    private fun statusSortWeight(status: String): Int =
        when (status) {
            TournamentPlayerStatus.CHAMPION -> 5
            TournamentPlayerStatus.PLAYING -> 4
            TournamentPlayerStatus.QUALIFIED -> 3
            TournamentPlayerStatus.REGISTERED -> 2
            else -> 1
        }

    private fun serializePlayerSession(state: TournamentState, player: TournamentPlayer): Map<String, Any?> {
        val detail = serializeTournamentDetail(state, player.id, includeTableRuntimes = true)
        val tableId = player.currentTableId
        val activeTableState =
            if (tableId != null) {
                liveRuntimes[state.id]?.get(tableId)?.serializeTableForViewer(player.id)
            } else {
                null
            }
        val leaderboard = computeLeaderboard(state, player.id)
        val viewerRank = leaderboard.firstOrNull { it.playerId == player.id }?.rank

        return linkedMapOf(
            "tournamentId" to state.id,
            "playerId" to player.id,
            "playerName" to player.name,
            "playerStatus" to player.status,
            "playerBalance" to player.balance,
            "viewerPlatformBalance" to player.platformBalanceSnapshot,
            "playerRank" to viewerRank,
            "highestRoundReached" to player.highestRoundReached,
            "tablesWon" to player.tablesWon,
            "prizeWon" to player.prizeWon,
            "currentTableId" to tableId,
            "tournament" to detail,
            "table" to activeTableState,
        )
    }

    private fun serializeTournamentSummary(state: TournamentState, viewerPlayerId: String?): Map<String, Any?> {
        val activePlayers =
            state.players.count {
                it.status != TournamentPlayerStatus.ELIMINATED
            }
        val expectedRound1Tables =
            if (state.players.size >= 2) {
                (state.players.size + state.seatsPerTable - 1) / state.seatsPerTable
            } else {
                (state.maxPlayers + state.seatsPerTable - 1) / state.seatsPerTable
            }
        val nextScheduledAt =
            when (state.status) {
                TournamentStatus.REGISTRATION_OPEN -> state.round1StartAt
                TournamentStatus.ROUND_2_SCHEDULED -> state.round2StartAt
                TournamentStatus.FINAL_SCHEDULED -> state.finalStartAt
                else -> null
            }
        return linkedMapOf(
            "id" to state.id,
            "name" to state.name,
            "variantId" to state.variantId,
            "status" to state.status,
            "maxPlayers" to state.maxPlayers,
            "registeredCount" to state.players.size,
            "remainingPlayers" to activePlayers,
            "seatsPerTable" to state.seatsPerTable,
            "expectedRound1Tables" to expectedRound1Tables,
            "entryFee" to state.entryFee,
            "prizePool" to state.prizePool,
            "bootAmount" to state.bootAmount,
            "currentStage" to state.currentStage,
            "round1StartAt" to state.round1StartAt,
            "round2StartAt" to state.round2StartAt,
            "finalStartAt" to state.finalStartAt,
            "nextScheduledAt" to nextScheduledAt,
            "championPlayerId" to state.championPlayerId,
            "championName" to state.championName,
            "prizeAwarded" to state.prizeAwarded,
            "cancelledReason" to state.cancelledReason,
            "createdAt" to state.createdAt,
            "completedAt" to state.completedAt,
            "isRegistered" to (viewerPlayerId != null && state.players.any { it.id == viewerPlayerId }),
        )
    }

    private fun serializeTournamentDetail(
        state: TournamentState,
        viewerPlayerId: String?,
        includeTableRuntimes: Boolean,
    ): Map<String, Any?> {
        val summary = LinkedHashMap<String, Any?>(serializeTournamentSummary(state, viewerPlayerId))
        summary["stages"] =
            state.stages.sortedBy { it.stageNumber }.map { stage ->
                linkedMapOf(
                    "stageNumber" to stage.stageNumber,
                    "name" to stage.name,
                    "scheduledAt" to stage.scheduledAt,
                    "startedAt" to stage.startedAt,
                    "completedAt" to stage.completedAt,
                    "status" to stage.status,
                    "entrantCount" to stage.entrantPlayerIds.size,
                    "winnerCount" to stage.winnerPlayerIds.size,
                    "winnerPlayerIds" to stage.winnerPlayerIds,
                    "tables" to
                        stage.tables.map { table ->
                            linkedMapOf(
                                "tableId" to table.tableId,
                                "stageNumber" to table.stageNumber,
                                "tableNumber" to table.tableNumber,
                                "status" to table.status,
                                "seatPlayerIds" to table.seatPlayerIds,
                                "players" to
                                    table.seatPlayerIds.mapNotNull { pid ->
                                        state.players.firstOrNull { it.id == pid }?.let { p ->
                                            mapOf(
                                                "id" to p.id,
                                                "name" to p.name,
                                                "status" to p.status,
                                                "isWinner" to (table.winnerPlayerId == p.id),
                                            )
                                        }
                                    },
                                "winnerPlayerId" to table.winnerPlayerId,
                                "winnerName" to table.winnerName,
                                "winningHand" to table.winningHand,
                                "potAmount" to table.potAmount,
                                "payout" to table.payout,
                                "walkoverReason" to table.walkoverReason,
                                "completedAt" to table.completedAt,
                            )
                        },
                )
            }
        summary["leaderboard"] = computeLeaderboard(state, viewerPlayerId).map(::serializeLeaderboardEntry)
        if (!includeTableRuntimes) {
            summary["players"] =
                state.players.map { p ->
                    linkedMapOf(
                        "id" to p.id,
                        "name" to p.name,
                        "status" to p.status,
                        "highestRoundReached" to p.highestRoundReached,
                        "tablesWon" to p.tablesWon,
                        "totalPotWon" to p.totalPotWon,
                        "prizeWon" to p.prizeWon,
                        "entryFeePaid" to p.entryFeePaid,
                        "registeredAt" to p.registeredAt,
                    )
                }
        }
        return summary
    }

    private fun serializeLeaderboardEntry(entry: TournamentLeaderboardEntry): Map<String, Any?> =
        linkedMapOf(
            "rank" to entry.rank,
            "playerId" to entry.playerId,
            "name" to entry.name,
            "status" to entry.status,
            "highestRoundReached" to entry.highestRoundReached,
            "tablesWon" to entry.tablesWon,
            "totalPotWon" to entry.totalPotWon,
            "prizeWon" to entry.prizeWon,
            "entryFeePaid" to entry.entryFeePaid,
            "currentTableId" to entry.currentTableId,
            "isViewer" to entry.isViewer,
        )

    private fun authenticatePlayer(state: TournamentState, playerId: String, playerToken: String): TournamentPlayer {
        val player =
            state.players.firstOrNull { it.id == playerId }
                ?: throw AppException.badRequest("tournament_session_invalid", "Tournament player session was not found.")
        if (player.tokenHash != TokenSupport.hashToken(playerToken)) {
            throw AppException.badRequest("tournament_session_invalid", "Invalid tournament player token.")
        }
        return player
    }

    private fun requireTournament(tournamentId: String): TournamentState =
        tournaments[tournamentId]
            ?: repository.loadTournament(tournamentId)?.also { tournaments[it.id] = it }
            ?: throw AppException.badRequest("tournament_not_found", "Tournament not found: $tournamentId")

    private fun persist(state: TournamentState): TournamentState {
        val saved = repository.saveTournament(state)
        state.version = saved.version
        tournaments[state.id] = state
        return state
    }

    private fun shutdownRuntimes(tournamentId: String) {
        val removed = liveRuntimes.remove(tournamentId) ?: return
        removed.values.forEach { it.shutdown() }
    }

    private fun scheduleNextTick() {
        tickerTask =
            scheduler.schedule(TICK_INTERVAL_MS) {
                try {
                    processScheduledTransitions()
                } catch (error: Exception) {
                    GameEventLog.error("tournament_scheduler_tick_failed", error)
                } finally {
                    if (running) {
                        scheduleNextTick()
                    }
                }
            }
    }

    private fun parseIsoInstant(raw: String, fieldName: String): Instant =
        try {
            Instant.parse(raw.trim())
        } catch (_: Exception) {
            throw AppException.badRequest("tournament_time_invalid", "$fieldName must be a valid ISO-8601 timestamp.")
        }

    private fun parseInstantOrNull(raw: String): Instant? =
        try {
            Instant.parse(raw.trim())
        } catch (_: Exception) {
            null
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

    companion object {
        const val SEATS_PER_TABLE = 5
        const val MIN_TOURNAMENT_PLAYERS = 2
        const val MAX_TOURNAMENT_PLAYERS = 125
        private const val TICK_INTERVAL_MS = 1000L

        /**
         * Partitions N players into ceil(N / seatsPerTable) balanced tables so that when N >= 2,
         * every table has at least 2 players (e.g. 100 -> 20x5, 20 -> 4x5, 6 -> 2x3).
         */
        fun <T> partitionIntoBalancedTables(players: List<T>, seatsPerTable: Int = SEATS_PER_TABLE): List<List<T>> {
            if (players.isEmpty()) {
                return emptyList()
            }
            val tableCount = (players.size + seatsPerTable - 1) / seatsPerTable
            val baseSize = players.size / tableCount
            val remainder = players.size % tableCount
            val groups = mutableListOf<List<T>>()
            var cursor = 0
            for (index in 0 until tableCount) {
                val size = baseSize + if (index < remainder) 1 else 0
                groups.add(players.subList(cursor, cursor + size).toList())
                cursor += size
            }
            return groups
        }
    }
}

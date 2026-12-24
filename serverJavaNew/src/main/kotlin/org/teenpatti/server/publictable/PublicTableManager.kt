package org.teenpatti.server.publictable

import org.teenpatti.server.common.AppException
import org.teenpatti.server.common.ClockProvider
import org.teenpatti.server.common.IdGenerator
import org.teenpatti.server.common.BotUsernames
import org.teenpatti.server.common.RandomSource
import org.teenpatti.server.common.ScheduledTask
import org.teenpatti.server.common.Scheduler
import org.teenpatti.server.common.TokenSupport
import org.teenpatti.server.common.GameEventLog
import org.teenpatti.server.config.BootPotTier
import org.teenpatti.server.config.GameConfig
import org.teenpatti.server.game.*
import org.teenpatti.server.infrastructure.persistence.PublicSessionRepository
import org.teenpatti.server.infrastructure.persistence.RoundHistoryRepository
import org.teenpatti.server.infrastructure.persistence.TableAggregateRepository
import org.teenpatti.server.platform.OperationsGameType
import org.teenpatti.server.platform.PlatformPlayerRef
import org.teenpatti.server.platform.PlatformSession
import org.teenpatti.server.platform.PlatformWalletService
import org.teenpatti.server.platform.TeenPattiWalletStatement
import java.io.Closeable
import java.time.Instant
import java.util.ConcurrentModificationException
import java.util.LinkedHashMap

internal class PublicTableManager(
    private val config: GameConfig,
    private val tableRepository: TableAggregateRepository,
    private val publicSessionRepository: PublicSessionRepository,
    private val roundHistoryRepository: RoundHistoryRepository,
    private val clockProvider: ClockProvider,
    private val idGenerator: IdGenerator,
    private val randomSource: RandomSource,
    private val scheduler: Scheduler,
    private val realtimeGateway: PublicTableRealtimeGateway,
    private val playerPresence: PlayerPresence,
    private val reconnectGraceMs: Long,
    private val instanceId: String,
    private val platformWalletService: PlatformWalletService? = null,
    private val matchmakingCoordinator: MatchmakingCoordinator? = null,
    private val matchmakingWindowMs: Long = PUBLIC_TABLE_JOIN_WAIT_MS,
    private val matchmakingPvpThreshold: Int = 1,
    private val bootPotTiers: List<BootPotTier> = emptyList(),
    private val lowBalanceCheckEnabled: Boolean = false,
    private val lowBalancePotPercent: Int = 50,
) {
    private val tables = LinkedHashMap<String, ManagedPublicTable>()
    private val players = LinkedHashMap<String, PublicPlayerSessionState>()
    private var playerSequence = 1

    @Synchronized
    fun initialize() {
        for (table in tableRepository.listActiveTables("public_table", config.variant.id)) {
            val claimed = claimLease(table.id)
            val managed = createManagedTable(claimed ?: table, claimed != null)
            restoreNextRoundTask(managed)
        }
        if (matchmakingCoordinator != null) {
            scheduleMatchmakingResolution()
        }
    }

    @Synchronized
    fun joinPublicTable(playerName: String?, clientSeed: String?, requestedBootAmount: Int? = null): Map<String, Any?> {
        return joinPublicTable(playerName, clientSeed, null, requestedBootAmount)
    }

    @Synchronized
    fun joinPlatformPublicTable(
        platformSession: PlatformSession,
        clientSeed: String?,
        ip: String?,
        requestedBootAmount: Int? = null,
    ): Map<String, Any?> {
        val name = platformSession.user.username.ifBlank { platformSession.userId }
        return joinPublicTable(name, clientSeed, PlatformJoinContext(platformSession, ip), requestedBootAmount)
    }

    private fun joinPublicTable(
        playerName: String?,
        clientSeed: String?,
        platformContext: PlatformJoinContext?,
        requestedBootAmount: Int?,
    ): Map<String, Any?> {
        val tier = resolveTier(requestedBootAmount)
        val balanceToCheck = platformContext?.session?.user?.balance ?: config.initialBalance
        validateBalanceForTier(balanceToCheck, tier)
        val now = clockProvider.nowIso()
        val rawToken = idGenerator.newId()
        if (matchmakingCoordinator != null) {
            return enqueueForMatchmaking(playerName, clientSeed, platformContext, now, rawToken, tier)
        }
        var table = findTableForMatchmakingJoin(null, tier)
        if (table == null) {
            table = createTable(tier)
        }
        val session = PublicPlayerSessionState()
        session.id = idGenerator.newId()
        session.variantId = config.variant.id
        session.tableId = table.tableId
        session.tokenHash = TokenSupport.hashToken(rawToken)
        session.clientSeed = TokenSupport.requireClientSeed(clientSeed)
        session.displayName = normalizePlayerName(playerName)
        session.selectedBootAmount = tier.bootAmount
        session.selectedMaxPotAmount = tier.maxPotAmount
        if (platformContext != null) {
            session.platformUserId = platformContext.session.userId
            session.platformToken = platformContext.session.token
            session.platformGameId = platformContext.session.gameId
            session.platformOperatorId = platformContext.session.user.operatorId
            session.platformUsername = platformContext.session.user.username
            session.platformCurrency = platformContext.session.user.currency
            session.platformBalanceSnapshot = platformContext.session.user.balance
            session.platformTokenIssuedAt = platformContext.session.issuedAt
            session.lastKnownIp = platformContext.ip
        }
        session.status = "active_at_table"
        session.connected = true
        session.joinedAt = now
        session.lastSeenAt = now
        session.createdAt = now
        session.updatedAt = now
        val seating = seating(table)
        seating.seatedPlayerIds.add(session.id)
        val savedSession = saveSession(session)
        table.service.state.expiresAt = null
        table.service.persistSnapshot()
        scheduleInitialJoinWait(table)
        return serializeForPlayer(savedSession.id, rawToken)
    }

    private fun enqueueForMatchmaking(
        playerName: String?,
        clientSeed: String?,
        platformContext: PlatformJoinContext?,
        now: String,
        rawToken: String,
        tier: BootPotTier,
    ): Map<String, Any?> {
        val session = PublicPlayerSessionState()
        session.id = idGenerator.newId()
        session.variantId = config.variant.id
        session.tableId = null
        session.tokenHash = TokenSupport.hashToken(rawToken)
        session.clientSeed = TokenSupport.requireClientSeed(clientSeed)
        session.displayName = normalizePlayerName(playerName)
        session.selectedBootAmount = tier.bootAmount
        session.selectedMaxPotAmount = tier.maxPotAmount
        if (platformContext != null) {
            session.platformUserId = platformContext.session.userId
            session.platformToken = platformContext.session.token
            session.platformGameId = platformContext.session.gameId
            session.platformOperatorId = platformContext.session.user.operatorId
            session.platformUsername = platformContext.session.user.username
            session.platformCurrency = platformContext.session.user.currency
            session.platformBalanceSnapshot = platformContext.session.user.balance
            session.platformTokenIssuedAt = platformContext.session.issuedAt
            session.lastKnownIp = platformContext.ip
        }
        session.status = "matchmaking"
        session.connected = true
        session.joinedAt = now
        session.lastSeenAt = now
        session.createdAt = now
        session.updatedAt = now
        val saved = saveSession(session)
        try {
            matchmakingCoordinator!!.enqueue(config.variant.id, saved.id, clockProvider.now().toEpochMilli())
        } catch (error: Exception) {
            saved.connected = false
            saved.status = "left"
            saved.leftAt = clockProvider.nowIso()
            saveSession(saved)
            GameEventLog.error("matchmaking_enqueue_failed", error, "variantId" to config.variant.id, "playerId" to saved.id)
            throw error
        }
        GameEventLog.info("matchmaking_joined", "variantId" to config.variant.id, "playerId" to saved.id)

        // If an open table already exists, seat them immediately for the next round
        // instead of waiting for the full matchmaking window.
        if (placeMatchmakingSessionOnExistingTable(saved)) {
            GameEventLog.info(
                "matchmaking_immediate_table",
                "variantId" to config.variant.id,
                "playerId" to saved.id,
                "lobbyId" to saved.tableId,
                "playerStatus" to saved.status,
            )
        }
        return serializeForPlayer(saved.id, rawToken)
    }

    @Synchronized
    fun getSession(playerId: String, playerToken: String): Map<String, Any?> {
        val session = validatePlayerSession(playerId, playerToken)
        val updated = markConnected(session)
        return serializeForPlayer(updated.id, playerToken)
    }

    @Synchronized
    fun getSessionSnapshot(playerId: String, playerToken: String): Map<String, Any?> {
        val session = validatePlayerSession(playerId, playerToken)
        val updated = markConnected(session)
        return serializeForPlayer(updated.id, playerToken)
    }

    @Synchronized
    fun connect(playerId: String, playerToken: String): Map<String, Any?> {
        val session = validatePlayerSession(playerId, playerToken)
        val updated = markConnected(session)
        if (updated.tableId != null) {
            notifyTableUpdated(requireTable(updated.tableId!!, true), "player_reconnected")
        }
        return serializeForPlayer(updated.id, playerToken)
    }

    @Synchronized
    fun performAction(playerId: String, playerToken: String, actionType: String, payload: Map<String, Any?>): Map<String, Any?> {
        var session = validatePlayerSession(playerId, playerToken)
        val sessionId = session.id
        val table = requireTable(session.tableId ?: throw IllegalStateException("Assigned table no longer exists."), true)
        if (actionType == "ready_next_round") {
            if (table.service.state.round == null || table.service.state.round?.status != "complete") {
                throw IllegalStateException("The next round can only be confirmed after the current round completes.")
            }
            if (session.status == "left") {
                throw IllegalStateException("Player already left the table.")
            }
            session = markConnected(session)
            session.nextRoundReady = true
            saveSession(session)
            val round = table.service.state.round
            val liveSeatedSessions =
                seating(table).seatedPlayerIds
                    .mapNotNull(::loadSession)
                    .filter(::isLivePublicPlayer)
            val allSeatedReady =
                liveSeatedSessions.isNotEmpty() && liveSeatedSessions.all { it.nextRoundReady }
            if (allSeatedReady && round?.dealerTipState?.pending != true) {
                maybeStartNextRound(table)
            } else {
                notifyTableUpdated(table, "next_round_ready")
            }
            return serializeForPlayer(session.id, playerToken)
        }
        session = reconcileSessionWithCurrentRoundSeat(table, session)
        if (session.status != "active_at_table") {
            throw IllegalStateException("Player is waiting for the next round.")
        }
        if (table.service.state.round == null || table.service.state.round!!.seats.none { it.id == sessionId }) {
            throw IllegalStateException("Player is not seated at this table.")
        }
        markConnected(session)
        val debitedAction = debitActionIfNeeded(table, session, actionType, payload)
        try {
            table.service.performAction(sessionId, actionType, payload)
        } catch (error: Exception) {
            if (debitedAction != null) {
                try {
                    platformWalletService?.refund(
                        platformRef(session),
                        debitedAction.roundId,
                        "${debitedAction.operationKey}:refund",
                        debitedAction.amount,
                        TeenPattiWalletStatement.description(
                            debitedAction.amount,
                            "credited",
                            "$actionType refund",
                            debitedAction.roundId,
                            table.tableId,
                        ),
                        debitedAction.operationKey,
                    )
                } catch (refundError: Exception) {
                    GameEventLog.error(
                        "wallet_action_refund_failed",
                        refundError,
                        "playerId" to session.id,
                        "roundId" to debitedAction.roundId,
                        "lobbyId" to table.tableId,
                        "amount" to debitedAction.amount,
                    )
                }
            }
            throw error
        }
        creditWinnerSafely(table, "action:$actionType")
        return serializeForPlayer(sessionId, playerToken)
    }

    @Synchronized
    fun leave(playerId: String, playerToken: String): Map<String, Any?> {
        var session = validatePlayerSession(playerId, playerToken)
        val sessionId = session.id
        val table = session.tableId?.let { requireTable(it, true) }
        if (table == null && session.status == "matchmaking") {
            matchmakingCoordinator?.remove(config.variant.id, session.id)
            session.connected = false
            session.status = "left"
            session.leftAt = clockProvider.nowIso()
            session.lastSeenAt = session.leftAt
            session.expiresAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_SESSION_TTL_MS)
            session = saveSession(session)
            return serializeForPlayer(sessionId, playerToken)
        }
        if (table != null) {
            val seating = seating(table)
            seating.waitingPlayerIds.remove(sessionId)
            val round = table.service.state.round
            val inActiveRound = round != null && round.status == "active" && round.seats.any { it.id == sessionId && !it.packed }
            if (!inActiveRound) {
                seating.seatedPlayerIds.remove(sessionId)
            }
            session.connected = false
            session.status = "left"
            session.nextRoundReady = false
            session.lastSeenAt = clockProvider.nowIso()
            session.leftAt = session.lastSeenAt
            session.expiresAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_SESSION_TTL_MS)
            session = saveSession(session)
            updateSeatConnectivity(table, sessionId, false, false)
            if (round != null && round.activePlayerIndex in round.seats.indices) {
                val activeSeat = round.seats[round.activePlayerIndex]
                if (activeSeat.id == sessionId && round.status == "active" && !activeSeat.packed) {
                    table.service.performAction(sessionId, "pack", emptyMap())
                    creditWinnerSafely(table, "player_leave_pack")
                } else {
                    table.service.persistSnapshot()
                }
            } else {
                table.service.persistSnapshot()
            }
            notifyTableUpdated(table, "player_left")
            cleanupTableIfEmpty(table)
        }
        return serializeForPlayer(sessionId, playerToken)
    }

    @Synchronized
    fun disconnect(playerId: String, playerToken: String) {
        val session = validatePlayerSession(playerId, playerToken)
        disconnectPlayer(session.id)
    }

    @Synchronized
    fun disconnectPlayer(playerId: String?) {
        val session = playerId?.let { loadSession(it) }
        if (session == null || session.status == "left") {
            return
        }
        session.connected = false
        session.lastSeenAt = clockProvider.nowIso()
        if (session.status == "active_at_table") {
            session.status = "disconnected"
        }
        saveSession(session)
        if (session.tableId == null) {
            matchmakingCoordinator?.remove(config.variant.id, session.id)
        }
        if (session.tableId != null) {
            val table = requireTable(session.tableId!!, true)
            updateSeatConnectivity(table, session.id, false, true)
            notifyTableUpdated(table, "player_disconnected")
        }
    }

    @Synchronized
    fun ensureOwnership(tableId: String): Boolean =
        try {
            loadManagedTable(tableId, true) != null
        } catch (_: Exception) {
            false
        }

    private fun createTable(): ManagedPublicTable = createTable(defaultTier())

    private fun createTable(tier: BootPotTier): ManagedPublicTable {
        while (true) {
            val tableId = idGenerator.newId()
            if (tableRepository.loadTable(tableId) != null) {
                continue
            }
            val tableConfig = configForTable(tableId, tier)
            val state = TableState()
            state.id = tableId
            state.tableType = "public_table"
            state.variantId = config.variant.id
            state.status = "idle"
            state.config = tableConfig
            state.publicSeating = PublicSeatingState()
            state.createdAt = clockProvider.nowIso()
            state.updatedAt = state.createdAt
            val service =
                RoundTableService(
                    tableConfig,
                    tableRepository,
                    roundHistoryRepository,
                    clockProvider,
                    idGenerator,
                    randomSource,
                    scheduler,
                    instanceId,
                    "public_table",
                    state,
                )
            try {
                service.persistSnapshot()
            } catch (error: ConcurrentModificationException) {
                if (tableRepository.loadTable(tableId) != null) {
                    continue
                }
                throw error
            }
            val managed = ManagedPublicTable(tableId, service, true)
            registerManagedTableListener(managed)
            tables[tableId] = managed
            return managed
        }
    }

    private fun scheduleMatchmakingResolution() {
        scheduler.schedule(matchmakingWindowMs) {
            synchronized(this) {
                try {
                    matchmakingCoordinator?.resolveReadyBatch(
                        config.variant.id,
                        clockProvider.now().toEpochMilli(),
                        matchmakingWindowMs,
                        ::resolveMatchmakingBatch,
                    )
                } catch (error: Exception) {
                    GameEventLog.error("matchmaking_resolution_failed", error, "variantId" to config.variant.id)
                } finally {
                    scheduleMatchmakingResolution()
                }
            }
        }
    }

    private fun resolveMatchmakingBatch(playerIds: List<String>): List<String> {
        val eligible =
            playerIds.mapNotNull(::loadSession)
                .filter { it.status == "matchmaking" && it.tableId == null && isLiveMatchmakingPlayer(it) }
                .toMutableList()
        if (eligible.isEmpty()) {
            return emptyList()
        }
        shuffleSessions(eligible)

        // Prefer filling open seats on live tables before creating new ones.
        val stillQueued = mutableListOf<PublicPlayerSessionState>()
        val heldForBetweenRounds = mutableListOf<String>()
        for (session in eligible) {
            if (placeMatchmakingSessionOnExistingTable(session)) {
                continue
            }
            if (hasBetweenRoundsTableWithBotSlot(session)) {
                heldForBetweenRounds.add(session.id)
                continue
            }
            stillQueued.add(session)
        }
        if (stillQueued.isEmpty()) {
            return heldForBetweenRounds
        }

        val distinctPlayerCount = stillQueued.map(::matchmakingIdentity).distinct().size
        if (distinctPlayerCount < matchmakingPvpThreshold) {
            GameEventLog.info(
                "matchmaking_bot_batch",
                "variantId" to config.variant.id,
                "playerCount" to stillQueued.size,
                "distinctPlayerCount" to distinctPlayerCount,
            )
            stillQueued.forEach { session -> tryAssignMatchmakingTable(listOf(session)) }
            return heldForBetweenRounds
        }
        val groupSize = maxHumanPlayers()
        val groups =
            stillQueued
                .groupBy(::sessionTier)
                .values
                .flatMap { tierSessions -> buildDistinctMatchmakingGroups(tierSessions, groupSize) }
        val assignableCount = groups.sumOf { it.size }
        GameEventLog.info(
            "matchmaking_pvp_batch",
            "variantId" to config.variant.id,
            "playerCount" to stillQueued.size,
            "distinctPlayerCount" to distinctPlayerCount,
            "assignedCount" to assignableCount,
            "queuedRemainder" to stillQueued.size - assignableCount,
        )
        val assignedIds = linkedSetOf<String>()
        groups.forEach { group ->
            if (group.size == 1 && placeMatchmakingSessionOnExistingTable(group.first())) {
                assignedIds.add(group.first().id)
            } else {
                tryAssignMatchmakingTable(group)
                assignedIds.addAll(group.map { it.id })
            }
        }
        val leftovers = stillQueued.filter { !assignedIds.contains(it.id) }
        val requeued = mutableListOf<String>()
        requeued.addAll(heldForBetweenRounds)
        for (session in leftovers) {
            if (placeMatchmakingSessionOnExistingTable(session)) {
                continue
            }
            requeued.add(session.id)
        }
        return requeued
    }

    private fun shuffleSessions(sessions: MutableList<PublicPlayerSessionState>) {
        for (index in sessions.lastIndex downTo 1) {
            val other = randomSource.nextInt(index + 1)
            val current = sessions[index]
            sessions[index] = sessions[other]
            sessions[other] = current
        }
    }

    private fun buildDistinctMatchmakingGroups(
        sessions: List<PublicPlayerSessionState>,
        groupSize: Int,
    ): List<List<PublicPlayerSessionState>> {
        val remaining = sessions.toMutableList()
        val groups = mutableListOf<List<PublicPlayerSessionState>>()

        while (remaining.isNotEmpty()) {
            val group = mutableListOf<PublicPlayerSessionState>()
            val identities = linkedSetOf<String>()
            val selected = mutableListOf<PublicPlayerSessionState>()

            for (session in remaining) {
                val identity = matchmakingIdentity(session)
                if (identities.add(identity)) {
                    group.add(session)
                    selected.add(session)
                    if (group.size == groupSize) {
                        break
                    }
                }
            }

            if (group.isEmpty()) {
                break
            }

            remaining.removeAll(selected.toSet())
            groups.add(group)
        }

        return groups
    }

    private fun matchmakingIdentity(session: PublicPlayerSessionState): String =
        session.platformUserId?.trim()?.takeIf { it.isNotBlank() }
            ?.lowercase()
            ?: session.id

    private fun tryAssignMatchmakingTable(sessions: List<PublicPlayerSessionState>) {
        val validSessions = mutableListOf<PublicPlayerSessionState>()
        try {
            validSessions.addAll(assignMatchmakingTable(sessions))
        } catch (error: Exception) {
            val targets = if (validSessions.isNotEmpty()) validSessions else sessions
            targets.forEach { session -> failMatchmakingSession(session, error) }
        }
    }

    private fun failMatchmakingSession(session: PublicPlayerSessionState, error: Exception) {
        GameEventLog.error(
            "matchmaking_assignment_failed",
            error,
            "variantId" to config.variant.id,
            "playerId" to session.id,
        )
        matchmakingCoordinator?.remove(config.variant.id, session.id)
        val current = loadSession(session.id) ?: return
        current.connected = false
        current.status = "left"
        current.tableId = null
        current.lastSeenAt = clockProvider.nowIso()
        current.leftAt = current.lastSeenAt
        current.expiresAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_SESSION_TTL_MS)
        saveSession(current)
    }

    private fun assignMatchmakingTable(sessions: List<PublicPlayerSessionState>): List<PublicPlayerSessionState> {
        val tier = sessionTier(sessions.first())
        val table = createTable(tier)
        val seating = seating(table)
        val roundId = idGenerator.newId()
        val tableBootAmount = tableBootAmount(table)
        val validSessions = mutableListOf<PublicPlayerSessionState>()
        val debitedSessions = mutableListOf<PublicPlayerSessionState>()
        // Debit each player individually so a single failed debit never kills peers in the same batch.
        for (session in sessions) {
            try {
                platformWalletService?.debit(
                    platformRef(session),
                    roundId,
                    "tp:$roundId:${session.id}:boot",
                    tableBootAmount,
                    TeenPattiWalletStatement.description(tableBootAmount, "debited", "boot", roundId, table.tableId),
                )
                validSessions.add(session)
                debitedSessions.add(session)
            } catch (error: Exception) {
                failMatchmakingSession(session, error)
            }
        }
        if (validSessions.isEmpty()) {
            discardUnstartedTable(table)
            return emptyList()
        }
        seating.seatedPlayerIds = validSessions.map { it.id }.toMutableList()
        // Always fill remaining seats with bots (1 real + 4 bots, 2 reals + 3 bots, …).
        val participants = buildParticipants(table, seating.seatedPlayerIds)
        try {
            table.service.startRound(participants, roundId)
        } catch (error: Exception) {
            refundDebitedBoots(table, debitedSessions, roundId)
            discardUnstartedTable(table)
            validSessions.forEach { session -> failMatchmakingSession(session, error) }
            return emptyList()
        }
        validSessions.forEach { session ->
            session.tableId = table.tableId
            activatePublicSession(session.id, table.tableId)
        }
        val botCount = participants.count { it.isBot }
        GameEventLog.info(
            "matchmaking_assigned",
            "variantId" to config.variant.id,
            "lobbyId" to table.tableId,
            "roundId" to roundId,
            "humanPlayers" to validSessions.size,
            "botPlayers" to botCount,
        )
        notifyTableUpdated(table, "matchmaking_assigned")
        return validSessions
    }

    private fun createManagedTable(state: TableState, leaseOwned: Boolean): ManagedPublicTable {
        val storedConfig = state.config
        val tier =
            if (storedConfig.bootAmount > 0 && storedConfig.maxPotAmount > 0) {
                BootPotTier(storedConfig.bootAmount, storedConfig.maxPotAmount)
            } else {
                defaultTier()
            }
        val service =
            RoundTableService(
                configForTable(state.id, tier),
                tableRepository,
                roundHistoryRepository,
                clockProvider,
                idGenerator,
                randomSource,
                scheduler,
                instanceId,
                "public_table",
                state,
            )
        val table = ManagedPublicTable(state.id, service, leaseOwned)
        if (service.state.publicSeating == null) {
            service.state.publicSeating = PublicSeatingState()
        }
        if (leaseOwned) {
            registerManagedTableListener(table)
        }
        tables[state.id] = table
        return table
    }

    private fun registerManagedTableListener(table: ManagedPublicTable) {
        table.registration =
            table.service.registerListener { event ->
                scheduler.schedule(0L) {
                    synchronized(this) {
                        handleTableEvent(table.tableId, event.type)
                    }
                }
            }
    }

    private fun findTableForJoin(): ManagedPublicTable? = findTableForMatchmakingJoin(null)

    private fun findTableForMatchmakingJoin(
        session: PublicPlayerSessionState?,
        requestedTier: BootPotTier? = null,
    ): ManagedPublicTable? {
        val identity = session?.let(::matchmakingIdentity)
        val tier = requestedTier ?: session?.let(::sessionTier)

        for (table in tables.values) {
            if (!table.leaseOwned) {
                continue
            }
            if (table.service.state.round != null) {
                continue
            }
            if (tier != null) {
                val tableConfig = table.service.state.config
                if (tableConfig.bootAmount != tier.bootAmount || tableConfig.maxPotAmount != tier.maxPotAmount) {
                    continue
                }
            }
            if (identity != null && tableHasMatchmakingIdentity(table, identity)) {
                continue
            }
            if (activePlayerCount(table) >= maxHumanPlayers()) {
                continue
            }
            return table
        }

        return null
    }

    private fun hasBetweenRoundsTableWithBotSlot(session: PublicPlayerSessionState): Boolean {
        val identity = matchmakingIdentity(session)
        val tier = sessionTier(session)
        val nowMs = clockProvider.now().toEpochMilli()
        for (table in tables.values) {
            if (!table.leaseOwned) {
                continue
            }
            val round = table.service.state.round ?: continue
            if (round.status != "complete") {
                continue
            }
            if (round.dealerTipState?.pending == true) {
                continue
            }
            val tableConfig = table.service.state.config
            if (tableConfig.bootAmount != tier.bootAmount || tableConfig.maxPotAmount != tier.maxPotAmount) {
                continue
            }
            if (tableHasMatchmakingIdentity(table, identity)) {
                continue
            }
            val liveHumanCount = seating(table).seatedPlayerIds.count { isLivePublicPlayer(loadSession(it)) }
            if (liveHumanCount <= 0 || liveHumanCount >= maxHumanPlayers()) {
                continue
            }
            val expiresAt =
                round.nextRoundDecisionExpiresAt?.let {
                    runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                }
            if (expiresAt != null && expiresAt - nowMs <= BETWEEN_ROUNDS_HOLD_MAX_MS) {
                return true
            }
        }
        return false
    }

    private fun tableHasMatchmakingIdentity(table: ManagedPublicTable, identity: String): Boolean {
        val seating = seating(table)
        for (playerId in seating.seatedPlayerIds + seating.waitingPlayerIds) {
            val existing = loadSession(playerId) ?: continue
            if (matchmakingIdentity(existing) == identity) {
                return true
            }
        }
        return false
    }

    /**
     * Immediately place a matchmaking player onto an unstarted table lobby with open capacity.
     * Tables with an active or completed round are never joined in spectating/waiting mode;
     * instead, matchmaking assigns a brand-new table for the player.
     */
    private fun placeMatchmakingSessionOnExistingTable(session: PublicPlayerSessionState): Boolean {
        if (session.status != "matchmaking" || session.tableId != null) {
            return false
        }
        val table = findTableForMatchmakingJoin(session) ?: return false
        matchmakingCoordinator?.remove(config.variant.id, session.id)

        val seating = seating(table)
        session.tableId = table.tableId
        session.leftAt = null
        session.expiresAt = null
        session.nextRoundReady = false
        session.status = "active_at_table"
        if (seating.seatedPlayerIds.contains(session.id).not()) {
            if (activePlayerCount(table) >= maxHumanPlayers()) {
                return false
            }
            seating.seatedPlayerIds.add(session.id)
        }
        seating.waitingPlayerIds.remove(session.id)
        saveSession(session)
        scheduleInitialJoinWait(table)
        return true
    }

    private fun activePlayerCount(table: ManagedPublicTable): Int {
        var count = 0
        for (playerId in seating(table).seatedPlayerIds) {
            if (isLivePublicPlayer(loadSession(playerId))) {
                count++
            }
        }
        return count
    }

    private fun isEligibleForFutureRound(playerId: String): Boolean = isLivePublicPlayer(loadSession(playerId))

    private fun handleTableEvent(tableId: String, eventType: String) {
        val table = tables[tableId] ?: return
        if (eventType == "round_complete" || eventType == "dealer_tip_timeout" || eventType == "dealer_tip") {
            creditWinnerSafely(table, eventType)
        }
        if (eventType == "round_complete") {
            for (playerId in seating(table).seatedPlayerIds) {
                val session = loadSession(playerId)
                if (session != null) {
                    session.nextRoundReady = false
                    saveSession(session)
                }
            }
            scheduleNextRoundTask(table)
        }
        notifyTableUpdated(table, eventType)
    }

    private fun maybeStartNextRound(table: ManagedPublicTable) {
        var round = table.service.state.round
        if (round != null && round.status != "complete") {
            return
        }
        if (round != null && round.dealerTipState?.pending == true) {
            val winnerSession = loadSession(round.dealerTipState!!.winnerId)
            if (winnerSession == null || !winnerSession.connected || winnerSession.status == "left") {
                table.service.performAction(round.dealerTipState!!.winnerId, "dealer_tip", mapOf("amount" to 0))
                round = table.service.state.round
                creditWinnerSafely(table, "dealer_tip_auto_skip")
            }
            if (round != null && round.dealerTipState?.pending == true) {
                table.nextRoundTask =
                    scheduler.schedule(1_000L) {
                        synchronized(this) {
                            table.nextRoundTask = null
                            maybeStartNextRound(table)
                        }
                    }
                return
            }
        }
        if (round != null && round.status == "complete") {
            creditWinnerSafely(table, "pre_next_round")
        }
        table.nextRoundTask?.cancel()
        table.nextRoundTask = null
        val seating = seating(table)
        val retained = seating.seatedPlayerIds.filter { shouldRetainForNextRound(round, loadSession(it)) }
        val waitingEligible = seating.waitingPlayerIds.filter { isLivePublicPlayer(loadSession(it)) }
        val removedSeated = seating.seatedPlayerIds.filter { !retained.contains(it) }
        removedSeated.forEach { removeFromNextRound(table, it) }
        val availableSlots = maxOf(0, maxHumanPlayers() - retained.size)
        val promoted = waitingEligible.take(availableSlots)
        val remainingWaiting = waitingEligible.drop(promoted.size).toMutableList()
        val lobbyPromoted =
            pullLobbyPlayersForNextRound(
                table,
                retained + promoted,
                maxOf(0, availableSlots - promoted.size),
            )
        val allPromoted = promoted + lobbyPromoted

        val nextSeatedPlayerIds = retained + allPromoted
        if (nextSeatedPlayerIds.isEmpty()) {
            cleanupTableIfEmpty(table)
            return
        }
        val participants = buildParticipants(table, nextSeatedPlayerIds)
        val roundId = idGenerator.newId()
        val debitedSessions = mutableListOf<PublicPlayerSessionState>()
        val failedLobbyIds = linkedSetOf<String>()
        val tableBootAmount = tableBootAmount(table)
        for (participant in participants) {
            if (participant.isBot) {
                continue
            }
            val session = loadSession(participant.id) ?: continue
            try {
                platformWalletService?.debit(
                    platformRef(session),
                    roundId,
                    "tp:$roundId:${session.id}:boot",
                    tableBootAmount,
                    TeenPattiWalletStatement.description(tableBootAmount, "debited", "boot", roundId, table.tableId),
                )
                debitedSessions.add(session)
            } catch (error: Exception) {
                if (lobbyPromoted.contains(participant.id)) {
                    GameEventLog.error(
                        "matchmaking_boot_debit_failed",
                        error,
                        "variantId" to config.variant.id,
                        "lobbyId" to table.tableId,
                        "playerId" to participant.id,
                    )
                    failedLobbyIds.add(participant.id)
                    failMatchmakingSession(session, error)
                } else {
                    refundDebitedBoots(table, debitedSessions, roundId)
                    throw error
                }
            }
        }
        val finalPromoted = allPromoted.filterNot { failedLobbyIds.contains(it) }
        val finalSeatedPlayerIds = retained + finalPromoted
        val finalParticipants =
            if (failedLobbyIds.isEmpty()) participants else buildParticipants(table, finalSeatedPlayerIds)
        try {
            retained.forEach { activatePublicSession(it, table.tableId) }
            finalPromoted.forEach { activatePublicSession(it, table.tableId) }
            remainingWaiting.forEach { playerId ->
                val session = loadSession(playerId)
                if (session != null) {
                    session.status = "waiting_for_next_round"
                    session.nextRoundReady = false
                    session.tableId = table.tableId
                    saveSession(session)
                }
            }
            seating.seatedPlayerIds = mutableListOf<String>().apply {
                addAll(finalSeatedPlayerIds)
            }
            seating.waitingPlayerIds = remainingWaiting
            val allPromotedCount = finalPromoted.size
            seating.lastPromotionMessage =
                if (allPromotedCount == 0) {
                    null
                } else if (allPromotedCount == 1) {
                    val newPlayerId = finalPromoted.first()
                    "${loadSession(newPlayerId)!!.displayName} joins this round."
                } else {
                    "$allPromotedCount new players joined this round."
                }
            seating.joinWaitStartedAt = null
            seating.joinWaitEndsAt = null
            table.service.state.expiresAt = null
            table.service.startRound(finalParticipants, roundId)
        } catch (error: Exception) {
            refundDebitedBoots(table, debitedSessions, roundId)
            throw error
        }
    }

    private fun pullLobbyPlayersForNextRound(
        table: ManagedPublicTable,
        existingPlayerIds: List<String>,
        maxCount: Int,
    ): List<String> {
        val coordinator = matchmakingCoordinator ?: return emptyList()
        if (maxCount <= 0) {
            return emptyList()
        }
        val tableConfig = table.service.state.config
        val targetTier =
            if (tableConfig.bootAmount > 0 && tableConfig.maxPotAmount > 0) {
                BootPotTier(tableConfig.bootAmount, tableConfig.maxPotAmount)
            } else {
                defaultTier()
            }
        val usedIdentities =
            existingPlayerIds
                .mapNotNull(::loadSession)
                .map(::matchmakingIdentity)
                .toMutableSet()
        val pulled =
            coordinator.drainMatching(config.variant.id, maxCount) { playerId ->
                val session = loadSession(playerId) ?: return@drainMatching false
                if (session.status != "matchmaking" || session.tableId != null || !isLiveMatchmakingPlayer(session)) {
                    return@drainMatching false
                }
                if (sessionTier(session) != targetTier) {
                    return@drainMatching false
                }
                usedIdentities.add(matchmakingIdentity(session))
            }
        if (pulled.isNotEmpty()) {
            GameEventLog.info(
                "matchmaking_replaced_bots",
                "variantId" to config.variant.id,
                "lobbyId" to table.tableId,
                "promotedCount" to pulled.size,
            )
        }
        return pulled
    }

    private fun shouldRetainForNextRound(round: RoundState?, session: PublicPlayerSessionState?): Boolean {
        if (!isLivePublicPlayer(session)) {
            return false
        }
        if (round?.status != "complete") {
            return true
        }
        return session?.nextRoundReady == true
    }

    private fun removeFromNextRound(table: ManagedPublicTable, playerId: String) {
        val session = loadSession(playerId) ?: return
        if (session.status == "left") {
            return
        }
        session.connected = false
        session.status = "left"
        session.nextRoundReady = false
        session.lastSeenAt = clockProvider.nowIso()
        session.leftAt = session.lastSeenAt
        session.expiresAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_SESSION_TTL_MS)
        session.tableId = table.tableId
        saveSession(session)
    }

    private fun scheduleInitialJoinWait(table: ManagedPublicTable) {
        val round = table.service.state.round
        if (round != null && round.status != "complete") {
            return
        }
        if (round?.status == "complete") {
            maybeStartNextRound(table)
            return
        }
        if (table.nextRoundTask != null) {
            notifyTableUpdated(table, "player_joined_lobby")
            return
        }
        val seating = seating(table)
        seating.joinWaitStartedAt = clockProvider.nowIso()
        seating.joinWaitEndsAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_TABLE_JOIN_WAIT_MS)
        table.service.persistSnapshot()
        notifyTableUpdated(table, "player_joined_lobby")
        table.nextRoundTask =
            scheduler.schedule(PUBLIC_TABLE_JOIN_WAIT_MS) {
                synchronized(this) {
                    table.nextRoundTask = null
                    maybeStartNextRound(table)
                }
            }
    }

    private data class DebitedActionRef(
        val roundId: String,
        val operationKey: String,
        val amount: Int,
    )

    private fun debitBootsIfNeeded(
        table: ManagedPublicTable,
        participants: List<RoundParticipant>,
        roundId: String,
    ): List<PublicPlayerSessionState> {
        val debited = mutableListOf<PublicPlayerSessionState>()
        val tableBootAmount = tableBootAmount(table)
        try {
            for (participant in participants) {
                if (participant.isBot) {
                    continue
                }
                val session = loadSession(participant.id) ?: continue
                platformWalletService?.debit(
                    platformRef(session),
                    roundId,
                    "tp:$roundId:${session.id}:boot",
                    tableBootAmount,
                    TeenPattiWalletStatement.description(tableBootAmount, "debited", "boot", roundId, table.tableId),
                )
                debited.add(session)
            }
        } catch (error: Exception) {
            refundDebitedBoots(table, debited, roundId)
            throw error
        }
        return debited
    }

    private fun refundDebitedBoots(
        table: ManagedPublicTable,
        debited: List<PublicPlayerSessionState>,
        roundId: String,
    ) {
        val tableBootAmount = tableBootAmount(table)
        debited.forEach { session ->
            try {
                platformWalletService?.refund(
                    platformRef(session),
                    roundId,
                    "tp:$roundId:${session.id}:boot-refund",
                    tableBootAmount,
                    TeenPattiWalletStatement.description(tableBootAmount, "credited", "boot refund", roundId, table.tableId),
                    "tp:$roundId:${session.id}:boot",
                )
            } catch (refundError: Exception) {
                GameEventLog.error(
                    "wallet_boot_refund_failed",
                    refundError,
                    "playerId" to session.id,
                    "roundId" to roundId,
                    "lobbyId" to table.tableId,
                    "amount" to tableBootAmount,
                )
            }
        }
    }

    private fun discardUnstartedTable(table: ManagedPublicTable) {
        table.registration?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        table.service.state.status = "idle"
        table.service.state.expiresAt = clockProvider.nowIso()
        table.service.persistSnapshot()
        table.service.shutdown()
        tables.remove(table.tableId)
        GameEventLog.info("matchmaking_table_discarded", "variantId" to config.variant.id, "lobbyId" to table.tableId)
    }

    private fun debitActionIfNeeded(
        table: ManagedPublicTable,
        session: PublicPlayerSessionState,
        actionType: String,
        payload: Map<String, Any?> = emptyMap(),
    ): DebitedActionRef? {
        val amount = table.service.quoteDebitForAction(session.id, actionType, payload)
        if (amount <= 0) {
            return null
        }
        val roundId = table.service.currentRoundId() ?: throw IllegalStateException("No active round is available.")
        val actionIndex = table.service.currentActionLogSize()
        val operationKey =
            if (actionType == "dealer_tip") {
                "tp:$roundId:${session.id}:dealer_tip:$amount:${clockProvider.now().toEpochMilli()}"
            } else {
                "tp:$roundId:${session.id}:$actionIndex:$actionType"
            }
        platformWalletService?.debit(
            platformRef(session),
            roundId,
            operationKey,
            amount,
            TeenPattiWalletStatement.description(amount, "debited", actionType, roundId, table.tableId),
            if (actionType == "dealer_tip") OperationsGameType.TIP else OperationsGameType.BET,
        )
        return DebitedActionRef(roundId, operationKey, amount)
    }

    private fun creditWinnerSafely(table: ManagedPublicTable, trigger: String) {
        try {
            creditWinnerIfNeeded(table)
        } catch (error: Exception) {
            val round = table.service.state.round
            GameEventLog.error(
                "wallet_round_credit_deferred",
                error,
                "trigger" to trigger,
                "variantId" to config.variant.id,
                "lobbyId" to table.tableId,
                "roundId" to round?.id,
                "winnerId" to round?.result?.winnerId,
                "amount" to round?.result?.payout,
            )
        }
    }

    private fun creditWinnerIfNeeded(table: ManagedPublicTable) {
        val round = table.service.state.round ?: return
        val result = round.result ?: return
        if (round.settledAt == null || result.payout <= 0) {
            return
        }
        val winnerSession = loadSession(result.winnerId) ?: return
        platformWalletService?.credit(
            platformRef(winnerSession),
            round.id,
            "tp:${round.id}:${winnerSession.id}:payout",
            result.payout,
            TeenPattiWalletStatement.description(result.payout, "credited", "payout", round.id, table.tableId),
        )
    }

    private fun platformRef(session: PublicPlayerSessionState): PlatformPlayerRef =
        PlatformPlayerRef(
            session.id,
            session.platformUserId,
            session.platformToken,
            session.platformGameId,
            session.platformOperatorId,
            session.lastKnownIp,
            false,
        )

    private fun activatePublicSession(playerId: String, tableId: String) {
        val session = loadSession(playerId) ?: return
        session.status = "active_at_table"
        session.nextRoundReady = false
        session.connected = true
        session.tableId = tableId
        session.leftAt = null
        session.expiresAt = null
        saveSession(session)
    }

    private fun buildParticipants(table: ManagedPublicTable): MutableList<RoundParticipant> {
        return buildParticipants(table, seating(table).seatedPlayerIds)
    }

    private fun buildParticipants(table: ManagedPublicTable, playerIds: List<String>): MutableList<RoundParticipant> {
        return buildParticipants(table, playerIds, null)
    }

    private fun buildParticipants(
        table: ManagedPublicTable,
        playerIds: List<String>,
        forcedBotCount: Int?,
    ): MutableList<RoundParticipant> {
        val participants = mutableListOf<RoundParticipant>()
        val maxHumans = maxHumanPlayers()
        val seenPlayerIds = linkedSetOf<String>()
        for (playerId in playerIds) {
            if (participants.size >= maxHumans || !seenPlayerIds.add(playerId)) {
                continue
            }
            val session = loadSession(playerId) ?: continue
            val participant = RoundParticipant()
            participant.id = session.id
            participant.name = session.displayName
            participant.avatar = "player"
            participant.isBot = false
            participant.connected = session.connected
            participant.clientSeed = session.clientSeed
            participants.add(participant)
        }
        val botCount =
            when {
                forcedBotCount != null -> forcedBotCount.coerceIn(0, maxOf(0, config.playerCount - participants.size))
                participants.isEmpty() -> 0
                else -> reservedBotCount()
            }
        val botSlots = activeBotSlots(table, botCount)
        refreshBotSlotNames(botSlots)
        for (botSlot in botSlots) {
            val participant = RoundParticipant()
            participant.id = botSlot.id
            participant.name = botSlot.name
            participant.avatar = botSlot.avatar
            participant.isBot = true
            participant.connected = true
            participant.clientSeed = null
            participants.add(participant)
        }
        return participants
    }

    private fun refreshBotSlotNames(botSlots: List<PublicBotSlot>) {
        val used = mutableListOf<String>()
        for (slot in botSlots) {
            slot.name = BotUsernames.resolve(slot.name, randomSource, used)
            used.add(slot.name)
        }
    }

    /** Permanent reserved bot seats per public table (never depends on real player count). */
    private fun reservedBotCount(): Int =
        config.publicTableMaxBots.coerceIn(0, maxOf(0, config.playerCount - 1))

    /** Maximum real human seats available after reserving [reservedBotCount] bot seats. */
    private fun maxHumanPlayers(): Int =
        maxOf(1, config.playerCount - reservedBotCount())

    private fun targetBotCount(realPlayerCount: Int): Int =
        if (realPlayerCount <= 0) 0 else reservedBotCount()

    private fun activeBotSlots(table: ManagedPublicTable, botCount: Int): MutableList<PublicBotSlot> {
        val seating = seating(table)
        val safeBotCount = botCount.coerceAtLeast(0)
        // Deduplicate & restore any malformed reserved bot slot without touching valid permanent bots.
        val validSlots = mutableListOf<PublicBotSlot>()
        val seenBotIds = linkedSetOf<String>()
        for (slot in seating.botSlots) {
            if (slot.id.isBlank() || !seenBotIds.add(slot.id)) {
                continue
            }
            if (slot.avatar.isBlank()) {
                slot.avatar = listOf("raj", "captain", "maya", "ace")[randomSource.nextInt(4)]
            }
            validSlots.add(slot)
        }
        seating.botSlots = validSlots
        while (seating.botSlots.size < safeBotCount) {
            seating.botSlots.add(createBotSlot(table, seating))
        }
        return seating.botSlots.take(safeBotCount).toMutableList()
    }

    private fun createBotSlot(table: ManagedPublicTable, seating: PublicSeatingState): PublicBotSlot {
        val botNumber = seating.botSequence++
        val usedNames = seating.botSlots.map { it.name }
        val slot = PublicBotSlot()
        slot.id = "${table.tableId}-bot-$botNumber"
        slot.name = BotUsernames.resolve(null, randomSource, usedNames)
        slot.avatar = listOf("raj", "captain", "maya", "ace")[randomSource.nextInt(4)]
        return slot
    }

    private fun markConnected(session: PublicPlayerSessionState): PublicPlayerSessionState {
        session.connected = true
        session.lastSeenAt = clockProvider.nowIso()
        session.leftAt = null
        session.expiresAt = null
        if (session.status == "disconnected") {
            session.status = "active_at_table"
        }
        val updated = saveSession(session)
        if (updated.status == "matchmaking" && updated.tableId == null) {
            matchmakingCoordinator?.enqueue(config.variant.id, updated.id, clockProvider.now().toEpochMilli())
        }
        if (updated.tableId != null) {
            val table = tables[updated.tableId]
            if (table != null && table.leaseOwned) {
                updateSeatConnectivity(table, updated.id, true, true)
            }
        }
        return updated
    }

    private fun updateSeatConnectivity(table: ManagedPublicTable, playerId: String, connected: Boolean, persist: Boolean) {
        val round = table.service.state.round ?: return
        for (seat in round.seats) {
            if (seat.id == playerId) {
                seat.connected = connected
                break
            }
        }
        if (persist) {
            table.service.persistSnapshot()
        }
    }

    private fun notifyTableUpdated(table: ManagedPublicTable, eventType: String) {
        GameEventLog.info(
            eventType,
            "variantId" to config.variant.id,
            "lobbyId" to table.tableId,
            "roundId" to table.service.currentRoundId(),
        )
        realtimeGateway.tableUpdated(config.variant.id, table.tableId, eventType)
    }

    private fun serializeForPlayer(playerId: String, rawToken: String): Map<String, Any?> {
        var session = loadSession(playerId) ?: throw IllegalStateException("Unknown player.")
        val table =
            session.tableId?.let {
                if (tables.containsKey(it)) {
                    tables[it]
                } else {
                    loadManagedTable(it, false)
                }
            }
        if (table != null) {
            session = reconcileSessionWithCurrentRoundSeat(table, session)
        }
        val response = linkedMapOf<String, Any?>()
        response["playerId"] = session.id
        response["playerToken"] = rawToken
        response["playerName"] = session.displayName
        response["tableId"] = session.tableId
        response["playerStatus"] = session.status
        response["nextRoundReady"] = session.nextRoundReady
        response["connected"] = session.connected
        response["joinedAt"] = session.joinedAt
        response["lastSeenAt"] = session.lastSeenAt
        response["table"] = table?.let { serializeTableForPlayer(it, session) }
        return response
    }

    private fun reconcileSessionWithCurrentRoundSeat(
        table: ManagedPublicTable,
        session: PublicPlayerSessionState,
    ): PublicPlayerSessionState {
        val round = table.service.state.round ?: return session
        if (round.status == "complete" || round.seats.none { it.id == session.id }) {
            return session
        }
        if (session.status == "active_at_table") {
            return session
        }
        if (session.status == "left") {
            return session
        }
        val seating = seating(table)
        seating.waitingPlayerIds.remove(session.id)
        if (!seating.seatedPlayerIds.contains(session.id)) {
            seating.seatedPlayerIds.add(session.id)
        }
        session.status = "active_at_table"
        session.nextRoundReady = false
        session.tableId = table.tableId
        session.leftAt = null
        session.expiresAt = null
        table.service.persistSnapshot()
        return saveSession(session)
    }

    private fun serializeTableForPlayer(table: ManagedPublicTable, session: PublicPlayerSessionState): Map<String, Any?> {
        val base = LinkedHashMap(table.service.getTableState(session.id))
        base["viewerPlayerId"] = session.id
        base["viewerPlayerStatus"] = session.status
        base["viewerNextRoundReady"] = session.nextRoundReady
        base["viewerPlatformBalance"] = session.platformBalanceSnapshot
        base["publicJoinWaitStartedAt"] = seating(table).joinWaitStartedAt
        base["publicJoinWaitEndsAt"] = seating(table).joinWaitEndsAt
        base["waitingPlayers"] =
            seating(table).waitingPlayerIds.mapNotNull { playerId ->
                val waiting = loadSession(playerId) ?: return@mapNotNull null
                mapOf("playerId" to waiting.id, "name" to waiting.displayName, "status" to waiting.status)
            }
        base["admissionMessage"] = seating(table).lastPromotionMessage
        return base
    }

    private fun requireTable(tableId: String, requireLease: Boolean): ManagedPublicTable =
        loadManagedTable(tableId, requireLease) ?: throw IllegalStateException("Assigned table no longer exists.")

    private fun loadManagedTable(tableId: String, requireLease: Boolean): ManagedPublicTable? {
        val cached = tables[tableId]
        if (cached != null && (!requireLease || cached.leaseOwned)) {
            return cached
        }
        val claimed = if (requireLease) claimLease(tableId) else null
        val leaseOwned = claimed != null
        val state = claimed ?: tableRepository.loadTable(tableId)
        if (state == null) {
            return null
        }
        if (requireLease && !leaseOwned) {
            throw IllegalStateException("Public table is currently handled by another server node.")
        }
        val managed = createManagedTable(state, leaseOwned)
        restoreNextRoundTask(managed)
        return managed
    }

    private fun restoreNextRoundTask(table: ManagedPublicTable) {
        val round = table.service.state.round
        if (!table.leaseOwned || round == null || round.status != "complete" || round.nextRoundDecisionExpiresAt == null) {
            return
        }
        scheduleNextRoundTask(table)
    }

    private fun scheduleNextRoundTask(table: ManagedPublicTable) {
        val round = table.service.state.round
        if (round == null || round.status != "complete" || round.nextRoundDecisionExpiresAt == null) {
            return
        }
        table.nextRoundTask?.cancel()
        val remaining = maxOf(0L, Instant.parse(round.nextRoundDecisionExpiresAt).toEpochMilli() - clockProvider.now().toEpochMilli())
        table.nextRoundTask =
            scheduler.schedule(remaining) {
                synchronized(this) {
                    table.nextRoundTask = null
                    maybeStartNextRound(table)
                }
            }
    }

    private fun cleanupTableIfEmpty(table: ManagedPublicTable) {
        val activePlayers = mutableListOf<PublicPlayerSessionState>()
        for (playerId in seating(table).seatedPlayerIds.toList()) {
            val session = loadSession(playerId)
            if (isLivePublicPlayer(session)) {
                activePlayers.add(session!!)
            }
        }
        for (playerId in seating(table).waitingPlayerIds.toList()) {
            val session = loadSession(playerId)
            if (isLivePublicPlayer(session)) {
                activePlayers.add(session!!)
            }
        }
        if (activePlayers.isNotEmpty()) {
            return
        }
        table.nextRoundTask?.cancel()
        table.registration?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        table.service.state.status = "idle"
        table.service.state.expiresAt = clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_TABLE_TTL_MS)
        table.service.persistSnapshot()
        table.service.shutdown()
        tables.remove(table.tableId)
    }

    private fun validatePlayerSession(playerId: String?, playerToken: String?): PublicPlayerSessionState {
        if (playerId.isNullOrBlank()) {
            throw IllegalStateException("Player id is required.")
        }
        if (playerToken.isNullOrBlank()) {
            throw IllegalStateException("Player token is required.")
        }
        val session = loadSession(playerId) ?: throw IllegalStateException("Unknown player.")
        if (TokenSupport.hashToken(playerToken) != session.tokenHash) {
            throw IllegalStateException("Invalid player token.")
        }
        return session
    }

    private fun isLivePublicPlayer(session: PublicPlayerSessionState?): Boolean {
        if (session == null || session.status == "left" || !session.connected) {
            return false
        }
        if (playerPresence.isConnected("public", session.id)) {
            return true
        }
        if (session.lastSeenAt == null) {
            return false
        }
        val lastSeenMs = Instant.parse(session.lastSeenAt).toEpochMilli()
        return lastSeenMs + reconnectGraceMs > clockProvider.now().toEpochMilli()
    }

    private fun isLiveMatchmakingPlayer(session: PublicPlayerSessionState?): Boolean {
        if (session == null || session.status != "matchmaking" || !session.connected || session.lastSeenAt == null) {
            return false
        }
        val lastSeenMs = Instant.parse(session.lastSeenAt).toEpochMilli()
        return lastSeenMs + MATCHMAKING_HEARTBEAT_GRACE_MS > clockProvider.now().toEpochMilli()
    }

    private fun normalizePlayerName(playerName: String?): String {
        val normalized = playerName?.trim().orEmpty()
        if (normalized.isNotBlank()) {
            return normalized
        }
        playerSequence += 1
        return nextGuestName()
    }

    private fun nextGuestName(): String = "Guest_${100000 + randomSource.nextInt(900000)}"

    private fun loadSession(playerId: String): PublicPlayerSessionState? {
        if (players.containsKey(playerId)) {
            return players[playerId]
        }
        val loaded = publicSessionRepository.loadSession(playerId)
        if (loaded != null) {
            players[playerId] = loaded
        }
        return loaded
    }

    private fun saveSession(session: PublicPlayerSessionState): PublicPlayerSessionState {
        session.updatedAt = clockProvider.nowIso()
        val saved = publicSessionRepository.saveSession(session)
        players[saved.id] = saved
        return saved
    }

    private fun claimLease(tableId: String): TableState? =
        tableRepository.claimLease(
            tableId,
            instanceId,
            clockProvider.isoFromMillis(clockProvider.now().toEpochMilli() + PUBLIC_TABLE_LEASE_DURATION_MS),
            clockProvider.nowIso(),
        )

    private fun seating(table: ManagedPublicTable): PublicSeatingState {
        if (table.service.state.publicSeating == null) {
            table.service.state.publicSeating = PublicSeatingState()
        }
        val seating = table.service.state.publicSeating!!
        if (seating.botSlots.isEmpty()) {
            seating.botSlots = mutableListOf()
        } else {
            // Prevent duplicate bot entries when restoring persisted seating state.
            val unique = LinkedHashMap<String, PublicBotSlot>()
            for (slot in seating.botSlots) {
                if (slot.id.isNotBlank() && !unique.containsKey(slot.id)) {
                    unique[slot.id] = slot
                }
            }
            seating.botSlots = unique.values.toMutableList()
        }
        seedBotSlotsFromCurrentRound(table, seating)
        seating.botSequence = nextBotSequence(table, seating)
        return seating
    }

    private fun seedBotSlotsFromCurrentRound(table: ManagedPublicTable, seating: PublicSeatingState) {
        val round = table.service.state.round ?: return
        for (seat in round.seats) {
            if (!seat.isBot || findBotSlot(seating, seat.id) != null) {
                continue
            }
            val slot = PublicBotSlot()
            slot.id = seat.id
            slot.name = BotUsernames.resolve(seat.name, randomSource, seating.botSlots.map { it.name })
            slot.avatar = seat.avatar
            seating.botSlots.add(slot)
            if (BotUsernames.isPlaceholder(seat.name) || seat.name != slot.name) {
                seat.name = slot.name
            }
        }
        refreshBotSlotNames(seating.botSlots)
        for (seat in round.seats) {
            if (!seat.isBot) {
                continue
            }
            val slot = findBotSlot(seating, seat.id) ?: continue
            if (seat.name != slot.name) {
                seat.name = slot.name
            }
        }
    }

    private fun nextBotSequence(table: ManagedPublicTable, seating: PublicSeatingState): Int {
        var nextSequence = maxOf(1, seating.botSequence)
        val prefix = "${table.tableId}-bot-"
        for (slot in seating.botSlots) {
            if (slot.id.isBlank() || !slot.id.startsWith(prefix)) {
                continue
            }
            try {
                val sequence = slot.id.substring(prefix.length).toInt()
                nextSequence = maxOf(nextSequence, sequence + 1)
            } catch (_: NumberFormatException) {
            }
        }
        return nextSequence
    }

    private fun findBotSlot(seating: PublicSeatingState, botId: String?): PublicBotSlot? {
        if (botId == null) {
            return null
        }
        return seating.botSlots.firstOrNull { it.id == botId }
    }

    private fun defaultTier(): BootPotTier =
        BootPotTier(config.bootAmount, config.maxPotAmount)

    private fun resolveTier(requestedBootAmount: Int?): BootPotTier {
        if (requestedBootAmount == null || requestedBootAmount <= 0) {
            return defaultTier()
        }
        val tiers = bootPotTiers.ifEmpty { listOf(defaultTier()) }
        return tiers.firstOrNull { it.bootAmount == requestedBootAmount }
            ?: throw AppException.badRequest("invalid_boot_tier", "Selected table boot amount is not available.")
    }

    private fun sessionTier(session: PublicPlayerSessionState): BootPotTier {
        val boot = session.selectedBootAmount
        val maxPot = session.selectedMaxPotAmount
        return if (boot != null && boot > 0 && maxPot != null && maxPot >= boot) {
            BootPotTier(boot, maxPot)
        } else {
            defaultTier()
        }
    }

    private fun tableBootAmount(table: ManagedPublicTable): Int =
        table.service.state.config?.bootAmount?.takeIf { it > 0 } ?: config.bootAmount

    private fun validateBalanceForTier(balance: Int, tier: BootPotTier) {
        if (!lowBalanceCheckEnabled) {
            return
        }
        val minRequired = ((tier.maxPotAmount.toLong() * lowBalancePotPercent + 99L) / 100L).toInt()
        if (balance < minRequired) {
            val shortfall = minRequired - balance
            throw AppException.badRequest(
                "low_balance_for_table",
                "Your balance is low to play this table. Add $shortfall to play.",
            )
        }
    }

    private fun configForTable(tableId: String, tier: BootPotTier = defaultTier()): GameConfig {
        val next = GameConfig()
        next.tableId = tableId
        next.bootAmount = tier.bootAmount
        next.maxPotAmount = tier.maxPotAmount
        next.minStake = tier.bootAmount
        next.maxStake = maxOf(config.maxStake, tier.maxPotAmount)
        next.maxRoundsBeforeForcedShow = config.maxRoundsBeforeForcedShow
        next.playerCount = config.playerCount
        next.publicTableMaxBots = config.publicTableMaxBots
        next.casinoBootCommissionPercent = config.casinoBootCommissionPercent
        next.casinoWinCommissionPercent = config.casinoWinCommissionPercent
        next.maxBalance = config.maxBalance
        next.initialBalance = config.initialBalance
        next.turnDurationMs = config.turnDurationMs
        next.blindSeenMultiplier = config.blindSeenMultiplier
        next.blindRaiseMultiplier = config.blindRaiseMultiplier
        next.seenRaiseMultiplier = config.seenRaiseMultiplier
        next.allowA23Sequence = config.allowA23Sequence
        next.allowAkqSequence = config.allowAkqSequence
        next.sequenceRankingMode = config.sequenceRankingMode
        next.botDecisionMode = config.botDecisionMode
        next.botMaxSimulations = config.botMaxSimulations
        next.botMaxDecisionTimeMs = config.botMaxDecisionTimeMs
        next.botHeadsUpSeeAfterBlindTurns = config.botHeadsUpSeeAfterBlindTurns
        next.actionHandsEnabled = config.actionHandsEnabled
        next.botWinRatePercent = config.botWinRatePercent
        next.autoplay = config.autoplay
        next.botActionDelayMs = config.botActionDelayMs
        next.variant = config.variant
        return next
    }

    internal class ManagedPublicTable(
        val tableId: String,
        val service: RoundTableService,
        val leaseOwned: Boolean,
    ) {
        var registration: Closeable? = null
        var nextRoundTask: ScheduledTask? = null
    }

    private class PlatformJoinContext(
        val session: PlatformSession,
        val ip: String?,
    )

    private companion object {
        const val PUBLIC_TABLE_LEASE_DURATION_MS = 30_000L
        const val PUBLIC_TABLE_JOIN_WAIT_MS = 5_000L
        const val BETWEEN_ROUNDS_HOLD_MAX_MS = 15_000L
        const val MATCHMAKING_HEARTBEAT_GRACE_MS = 4_000L
        const val PUBLIC_SESSION_TTL_MS = 604_800_000L
        const val PUBLIC_TABLE_TTL_MS = 604_800_000L
    }
}

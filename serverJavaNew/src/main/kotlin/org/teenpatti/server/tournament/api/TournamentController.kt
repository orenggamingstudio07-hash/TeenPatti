package org.teenpatti.server.tournament.api

import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.teenpatti.server.common.ApiSupport
import org.teenpatti.server.common.AppException
import org.teenpatti.server.common.ClockProvider
import org.teenpatti.server.config.AppEnvironment
import org.teenpatti.server.platform.PlatformGatewayClient
import org.teenpatti.server.platform.PlatformSession
import org.teenpatti.server.tournament.CreateTournamentCommand
import org.teenpatti.server.tournament.TournamentEngine
import org.teenpatti.server.tournament.UpdateTournamentCommand

internal class CreateTournamentRequest {
    var name: String? = null
    var variantId: String? = null
    var variant: String? = null
    var maxPlayers: Int? = null
    var entryFee: Int? = null
    var prizePool: Int? = null
    var bootAmount: Int? = null
    var round1StartAt: String? = null
    var round2StartAt: String? = null
    var finalStartAt: String? = null
}

internal class RegisterTournamentRequest {
    var playerName: String? = null
    var clientSeed: String? = null
    var token: String? = null
    var partner_code: String? = null
    var partnerCode: String? = null
    var gid: Any? = null
    var gameId: Int? = null
    var username: String? = null
    var user_id: String? = null
    var userId: String? = null
    var currency: String? = null
}

internal class UnregisterTournamentRequest {
    var playerId: String = ""
    var playerToken: String = ""
}

internal class TournamentActionRequest {
    var playerId: String = ""
    var playerToken: String = ""
    var type: String = ""
    var payload: Map<String, Any?>? = null
}

internal class CancelTournamentRequest {
    var reason: String? = null
}

@RestController
@RequestMapping("/api/tournaments")
internal class TournamentController(
    private val tournamentEngine: TournamentEngine,
    private val gatewayClient: PlatformGatewayClient,
    private val clockProvider: ClockProvider,
    private val env: AppEnvironment,
) {
    @GetMapping
    fun listTournaments(
        @RequestParam(required = false) variant: String?,
    ): Map<String, Any?> = ApiSupport.ok(mapOf("items" to tournamentEngine.listTournaments(variant)))

    @GetMapping("/{tournamentId}")
    fun getTournament(
        @PathVariable tournamentId: String,
        @RequestParam(required = false) playerId: String?,
    ): Map<String, Any?> = ApiSupport.ok(tournamentEngine.getTournamentDetail(tournamentId, playerId))

    @GetMapping("/{tournamentId}/leaderboard")
    fun getLeaderboard(
        @PathVariable tournamentId: String,
        @RequestParam(required = false) playerId: String?,
    ): Map<String, Any?> =
        ApiSupport.ok(
            mapOf(
                "tournamentId" to tournamentId,
                "items" to tournamentEngine.getLeaderboard(tournamentId, playerId),
            ),
        )

    @PostMapping("/{tournamentId}/register")
    fun register(
        @PathVariable tournamentId: String,
        @RequestBody(required = false) body: RegisterTournamentRequest?,
        request: HttpServletRequest,
    ): Map<String, Any?> {
        val platformSession = resolveOptionalPlatformSession(body)
        val result =
            tournamentEngine.registerPlayer(
                tournamentId = tournamentId,
                playerName = body?.playerName ?: body?.username,
                clientSeed = body?.clientSeed,
                platformSession = platformSession,
                clientIp = clientIp(request),
            )
        return ApiSupport.ok(
            linkedMapOf(
                "tournamentId" to result.tournamentId,
                "playerId" to result.playerId,
                "playerToken" to result.playerToken,
                "session" to result.tournament,
            ),
        )
    }

    @PostMapping("/{tournamentId}/unregister")
    fun unregister(
        @PathVariable tournamentId: String,
        @RequestBody body: UnregisterTournamentRequest,
    ): Map<String, Any?> =
        ApiSupport.ok(
            tournamentEngine.unregisterPlayer(
                tournamentId = tournamentId,
                playerId = body.playerId,
                playerToken = body.playerToken,
            ),
        )

    @GetMapping("/{tournamentId}/session")
    fun getSession(
        @PathVariable tournamentId: String,
        @RequestParam playerId: String,
        @RequestParam playerToken: String,
    ): Map<String, Any?> =
        ApiSupport.ok(
            tournamentEngine.getPlayerSession(tournamentId, playerId, playerToken),
        )

    @PostMapping("/{tournamentId}/action")
    fun performAction(
        @PathVariable tournamentId: String,
        @RequestBody body: TournamentActionRequest,
    ): Map<String, Any?> =
        ApiSupport.ok(
            tournamentEngine.performTableAction(
                tournamentId = tournamentId,
                playerId = body.playerId,
                playerToken = body.playerToken,
                type = body.type,
                payload = body.payload ?: emptyMap(),
            ),
        )

    private fun resolveOptionalPlatformSession(body: RegisterTournamentRequest?): PlatformSession? {
        val token = body?.token?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (!env.platformEnabled) {
            return null
        }
        val partnerCode =
            (body.partner_code ?: body.partnerCode ?: env.operationsDefaultPartnerCode)
                .trim()
                .uppercase()
        if (partnerCode.isBlank()) {
            throw AppException.badRequest("platform_partner_code_required", "Platform partner_code is required.")
        }
        val gameId =
            parsePositiveInt(body.gid)
                ?: body.gameId?.takeIf { it > 0 }
                ?: env.platformGameId.takeIf { it > 0 }
                ?: throw AppException.badRequest("platform_game_id_required", "Platform gid is required.")
        val user =
            gatewayClient.fetchInitialBalance(
                token = token,
                partnerCode = partnerCode,
                fallbackUserId = body.user_id ?: body.userId,
                fallbackUsername = body.username ?: body.playerName,
                fallbackCurrency = body.currency,
            )
        return PlatformSession().apply {
            this.userId = user.userId
            this.token = token
            this.gameId = gameId
            this.partnerCode = partnerCode
            this.user = user
            this.issuedAt = clockProvider.nowIso()
        }
    }

    private fun parsePositiveInt(raw: Any?): Int? =
        when (raw) {
            is Number -> raw.toInt().takeIf { it > 0 }
            is String -> raw.trim().toIntOrNull()?.takeIf { it > 0 }
            else -> null
        }

    private fun clientIp(request: HttpServletRequest): String? =
        request.getHeader("X-Forwarded-For")?.split(",")?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: request.remoteAddr
}

@RestController
@RequestMapping("/api/admin/tournaments", "/api/v1/admin/tournaments")
internal class AdminTournamentController(
    private val tournamentEngine: TournamentEngine,
) {
    @GetMapping
    fun listTournaments(
        @RequestParam(required = false) variant: String?,
    ): Map<String, Any?> = ApiSupport.ok(mapOf("items" to tournamentEngine.listTournaments(variant)))

    @PostMapping
    fun createTournament(@RequestBody body: CreateTournamentRequest): Map<String, Any?> {
        val command =
            CreateTournamentCommand(
                name = body.name ?: throw AppException.badRequest("tournament_name_required", "Tournament name is required."),
                variantId = body.variantId ?: body.variant ?: "classic",
                maxPlayers = body.maxPlayers ?: 100,
                entryFee = body.entryFee ?: 0,
                prizePool = body.prizePool ?: 0,
                bootAmount = body.bootAmount,
                round1StartAt = body.round1StartAt ?: throw AppException.badRequest("tournament_time_required", "round1StartAt is required."),
                round2StartAt = body.round2StartAt ?: throw AppException.badRequest("tournament_time_required", "round2StartAt is required."),
                finalStartAt = body.finalStartAt ?: throw AppException.badRequest("tournament_time_required", "finalStartAt is required."),
            )
        return ApiSupport.ok(tournamentEngine.createTournament(command))
    }

    @GetMapping("/{tournamentId}")
    fun getTournament(@PathVariable tournamentId: String): Map<String, Any?> =
        ApiSupport.ok(tournamentEngine.getTournamentDetail(tournamentId, null))

    @PutMapping("/{tournamentId}")
    fun updateTournament(
        @PathVariable tournamentId: String,
        @RequestBody body: CreateTournamentRequest,
    ): Map<String, Any?> =
        ApiSupport.ok(
            tournamentEngine.updateTournament(
                tournamentId,
                UpdateTournamentCommand(
                    name = body.name,
                    variantId = body.variantId ?: body.variant,
                    maxPlayers = body.maxPlayers,
                    entryFee = body.entryFee,
                    prizePool = body.prizePool,
                    bootAmount = body.bootAmount,
                    round1StartAt = body.round1StartAt,
                    round2StartAt = body.round2StartAt,
                    finalStartAt = body.finalStartAt,
                ),
            ),
        )

    @DeleteMapping("/{tournamentId}")
    fun deleteTournament(@PathVariable tournamentId: String): Map<String, Any?> =
        ApiSupport.ok(tournamentEngine.deleteTournament(tournamentId))

    @GetMapping("/{tournamentId}/leaderboard")
    fun getLeaderboard(@PathVariable tournamentId: String): Map<String, Any?> =
        ApiSupport.ok(
            mapOf(
                "tournamentId" to tournamentId,
                "items" to tournamentEngine.getLeaderboard(tournamentId, null),
            ),
        )

    @PostMapping("/{tournamentId}/start-stage")
    fun startStage(@PathVariable tournamentId: String): Map<String, Any?> =
        ApiSupport.ok(tournamentEngine.adminStartNextStage(tournamentId))

    @PostMapping("/{tournamentId}/cancel")
    fun cancelTournament(
        @PathVariable tournamentId: String,
        @RequestBody(required = false) body: CancelTournamentRequest?,
    ): Map<String, Any?> = ApiSupport.ok(tournamentEngine.cancelTournament(tournamentId, body?.reason))
}

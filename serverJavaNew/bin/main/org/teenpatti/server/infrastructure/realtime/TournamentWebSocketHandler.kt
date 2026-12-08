package org.teenpatti.server.infrastructure.realtime

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import org.teenpatti.server.common.ApiSupport
import org.teenpatti.server.common.ScheduledTask
import org.teenpatti.server.common.Scheduler
import org.teenpatti.server.tournament.TournamentEngine
import org.teenpatti.server.tournament.TournamentRealtimeGateway
import java.util.concurrent.ConcurrentHashMap

private data class TournamentSocketSubscription(
    val tournamentId: String,
    val playerId: String?,
    val playerToken: String?,
)

private class TournamentSocketRequest {
    var type: String = ""
    var requestId: String? = null
    var tournamentId: String? = null
    var playerId: String? = null
    var playerToken: String? = null
    var actionType: String? = null
    var payload: Map<String, Any?>? = null
}

@Component
internal class TournamentWebSocketHandler(
    private val objectMapper: ObjectMapper,
    private val scheduler: Scheduler,
    private val tournamentEngineProvider: ObjectProvider<TournamentEngine>,
) : TextWebSocketHandler(), TournamentRealtimeGateway {
    private val liveSessions = ConcurrentHashMap<String, WebSocketSession>()
    private val subscriptions = ConcurrentHashMap<String, TournamentSocketSubscription>()
    private val tournamentSubscribers = ConcurrentHashMap<String, MutableSet<String>>()
    private var heartbeatTask: ScheduledTask? = null

    @Volatile
    private var running = false

    @PostConstruct
    fun start() {
        running = true
        scheduleHeartbeat()
    }

    @PreDestroy
    fun stop() {
        running = false
        heartbeatTask?.cancel()
        heartbeatTask = null
    }

    override fun afterConnectionEstablished(session: WebSocketSession) {
        liveSessions[session.id] = session
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        liveSessions.remove(session.id)
        val sub = subscriptions.remove(session.id) ?: return
        tournamentSubscribers[sub.tournamentId]?.remove(session.id)
        if (sub.playerId != null) {
            tournamentEngineProvider.ifAvailable?.markPlayerConnection(sub.tournamentId, sub.playerId, false)
        }
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val request = objectMapper.readValue(message.payload, TournamentSocketRequest::class.java)
        try {
            when (request.type) {
                "tournament:subscribe" -> handleSubscribe(session, request)
                "tournament:action" -> handleAction(session, request)
                "tournament:ping" -> sendJson(session, mapOf("type" to "tournament:pong", "requestId" to request.requestId))
                else -> sendError(session, request.requestId, "unsupported_tournament_ws_event", "Unsupported tournament websocket event.")
            }
        } catch (error: Exception) {
            sendError(session, request.requestId, ApiSupport.errorCode(error), error.message ?: "Tournament request failed.")
        }
    }

    override fun publishTournamentUpdated(tournamentId: String, reason: String) {
        val engine = tournamentEngineProvider.ifAvailable ?: return
        val sessionIds = tournamentSubscribers[tournamentId]?.toList() ?: return
        for (sessionId in sessionIds) {
            val session = liveSessions[sessionId] ?: continue
            if (!session.isOpen) {
                continue
            }
            val sub = subscriptions[sessionId] ?: continue
            try {
                val data =
                    if (!sub.playerId.isNullOrBlank() && !sub.playerToken.isNullOrBlank()) {
                        engine.getPlayerSession(tournamentId, sub.playerId, sub.playerToken)
                    } else {
                        mapOf(
                            "tournamentId" to tournamentId,
                            "tournament" to engine.getTournamentDetail(tournamentId, sub.playerId),
                            "table" to null,
                        )
                    }
                sendJson(
                    session,
                    mapOf(
                        "type" to "tournament:state",
                        "reason" to reason,
                        "data" to data,
                    ),
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun handleSubscribe(session: WebSocketSession, request: TournamentSocketRequest) {
        val engine = tournamentEngineProvider.getObject()
        val tournamentId = request.tournamentId?.trim().orEmpty()
        if (tournamentId.isBlank()) {
            sendError(session, request.requestId, "tournament_id_required", "tournamentId is required.")
            return
        }
        val playerId = request.playerId?.trim()?.takeIf { it.isNotBlank() }
        val playerToken = request.playerToken?.trim()?.takeIf { it.isNotBlank() }

        val data =
            if (playerId != null && playerToken != null) {
                engine.markPlayerConnection(tournamentId, playerId, true)
                engine.getPlayerSession(tournamentId, playerId, playerToken)
            } else {
                mapOf(
                    "tournamentId" to tournamentId,
                    "tournament" to engine.getTournamentDetail(tournamentId, playerId),
                    "table" to null,
                )
            }

        subscriptions.remove(session.id)?.let { previous ->
            tournamentSubscribers[previous.tournamentId]?.remove(session.id)
        }
        subscriptions[session.id] = TournamentSocketSubscription(tournamentId, playerId, playerToken)
        tournamentSubscribers.computeIfAbsent(tournamentId) { ConcurrentHashMap.newKeySet() }.add(session.id)

        sendJson(
            session,
            mapOf(
                "type" to "tournament:subscribed",
                "requestId" to request.requestId,
                "data" to data,
            ),
        )
    }

    private fun handleAction(session: WebSocketSession, request: TournamentSocketRequest) {
        val engine = tournamentEngineProvider.getObject()
        val sub = subscriptions[session.id]
        val tournamentId = request.tournamentId?.trim()?.takeIf { it.isNotBlank() } ?: sub?.tournamentId.orEmpty()
        val playerId = request.playerId?.trim()?.takeIf { it.isNotBlank() } ?: sub?.playerId.orEmpty()
        val playerToken = request.playerToken?.trim()?.takeIf { it.isNotBlank() } ?: sub?.playerToken.orEmpty()
        val actionType = request.actionType?.trim().orEmpty()
        if (tournamentId.isBlank() || playerId.isBlank() || playerToken.isBlank() || actionType.isBlank()) {
            sendError(session, request.requestId, "tournament_action_invalid", "tournamentId, playerId, playerToken, and actionType are required.")
            return
        }
        val data = engine.performTableAction(tournamentId, playerId, playerToken, actionType, request.payload ?: emptyMap())
        sendJson(
            session,
            mapOf(
                "type" to "tournament:action_ack",
                "requestId" to request.requestId,
                "data" to data,
            ),
        )
    }

    private fun scheduleHeartbeat() {
        heartbeatTask =
            scheduler.schedule(HEARTBEAT_INTERVAL_MS) {
                try {
                    for ((sessionId, session) in liveSessions) {
                        if (!session.isOpen) {
                            liveSessions.remove(sessionId)
                            continue
                        }
                        synchronized(session) {
                            try {
                                session.sendMessage(PingMessage())
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    if (running) {
                        scheduleHeartbeat()
                    }
                }
            }
    }

    private fun sendError(session: WebSocketSession, requestId: String?, code: String, message: String) {
        sendJson(
            session,
            mapOf(
                "type" to "tournament:error",
                "requestId" to requestId,
                "error" to mapOf("code" to code, "message" to message),
            ),
        )
    }

    private fun sendJson(session: WebSocketSession, payload: Map<String, Any?>) {
        if (!session.isOpen) {
            return
        }
        val text = objectMapper.writeValueAsString(payload)
        synchronized(session) {
            if (session.isOpen) {
                session.sendMessage(TextMessage(text))
            }
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 20_000L
    }
}

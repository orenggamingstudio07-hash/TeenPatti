import { DEFAULT_VARIANT_ID } from "../config/variant";

const API_BASE = import.meta.env.VITE_API_BASE || "http://localhost:4100/api";
const REQUEST_TIMEOUT_MS = 10000;

export class ApiError extends Error {
  constructor(message, code = "request_failed") {
    super(message);
    this.name = "ApiError";
    this.code = code;
  }
}

function buildApiUrl(path, variant = DEFAULT_VARIANT_ID) {
  const url = new URL(`${API_BASE}${path}`);
  if (variant) {
    url.searchParams.set("variant", variant);
  }
  return url.toString();
}

function buildPlatformSessionPayload(tokenOrSession, gameId) {
  if (tokenOrSession && typeof tokenOrSession === "object") {
    const session = tokenOrSession;
    return {
      token: session.token,
      gameId: session.gameId,
      ...(session.gid ? { gid: session.gid } : {}),
      ...(session.partnerCode ? { partnerCode: session.partnerCode, partner_code: session.partnerCode } : {}),
      ...(session.gameCode ? { gameCode: session.gameCode, game_code: session.gameCode } : {}),
      ...(session.username ? { username: session.username } : {}),
      ...(session.userId ? { userId: session.userId, user_id: session.userId } : {}),
      ...(session.currency ? { currency: session.currency } : {}),
      ...(session.lang ? { lang: session.lang } : {}),
      ...(session.extsess ? { extsess: session.extsess } : {}),
    };
  }

  return {
    token: tokenOrSession,
    gameId,
  };
}

async function fetchJson(url, options = {}) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  try {
    const response = await fetch(url, {
      ...options,
      signal: controller.signal,
      cache: "no-store",
    });
    const data = await response.json();

    if (!response.ok || data.status !== "ok") {
      throw new ApiError(data.message || "Request failed", data.code || "request_failed");
    }

    return data.data;
  } catch (error) {
    if (error?.name === "AbortError") {
      throw new ApiError("Request timed out. Please try again.", "request_timeout");
    }
    throw error;
  } finally {
    clearTimeout(timeout);
  }
}

async function request(path, options = {}, variant = DEFAULT_VARIANT_ID) {
  return fetchJson(buildApiUrl(path, variant), {
    ...options,
    headers: {
      "Content-Type": "application/json",
      ...(options.headers || {}),
    },
  });
}

export function getApiBase() {
  return API_BASE;
}

export function getSocketBase() {
  const apiUrl = new URL(API_BASE);
  apiUrl.pathname = apiUrl.pathname.replace(/\/api\/?$/, "") || "/";
  apiUrl.search = "";
  apiUrl.hash = "";
  return apiUrl.toString().replace(/\/$/, "");
}

export function getPublicTableWebSocketUrl() {
  const socketBase = new URL(getSocketBase());
  socketBase.protocol = socketBase.protocol === "https:" ? "wss:" : "ws:";
  socketBase.pathname = "/ws/public-tables";
  socketBase.search = "";
  socketBase.hash = "";
  return socketBase.toString();
}

export function getPrivateRoomWebSocketUrl() {
  const socketBase = new URL(getSocketBase());
  socketBase.protocol = socketBase.protocol === "https:" ? "wss:" : "ws:";
  socketBase.pathname = "/ws/private-rooms";
  socketBase.search = "";
  socketBase.hash = "";
  return socketBase.toString();
}

export function createPrivateRoom(roomName, playerName, clientSeed, variant = DEFAULT_VARIANT_ID, bootAmount) {
  return request(
    "/private-rooms",
    {
      method: "POST",
      body: JSON.stringify({
        roomName,
        playerName,
        clientSeed,
        variant,
        ...(typeof bootAmount === "number" ? { bootAmount } : {}),
      }),
    },
    null,
  );
}

export function joinPrivateRoom(roomCode, playerName, clientSeed, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/private-rooms/join",
    {
      method: "POST",
      body: JSON.stringify({
        roomCode,
        playerName,
        clientSeed,
        ...(variant ? { variant } : {}),
      }),
    },
    null,
  );
}

export function createPlatformPrivateRoom(
  tokenOrSession,
  gameId,
  roomName,
  clientSeed,
  variant = DEFAULT_VARIANT_ID,
  bootAmount,
) {
  return request(
    "/platform/private-rooms",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        roomName,
        clientSeed,
        variant,
        ...(typeof bootAmount === "number" ? { bootAmount } : {}),
      }),
    },
    null,
  );
}

export function joinPlatformPrivateRoom(
  tokenOrSession,
  gameId,
  roomCode,
  clientSeed,
  variant = DEFAULT_VARIANT_ID,
) {
  return request(
    "/platform/private-rooms/join",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        roomCode,
        clientSeed,
        ...(variant ? { variant } : {}),
      }),
    },
    null,
  );
}

export function fetchPrivateRoomSession(roomCode, playerId, playerToken, variant = DEFAULT_VARIANT_ID) {
  const url = new URL(buildApiUrl(`/private-rooms/${encodeURIComponent(roomCode)}/session`, null));
  url.searchParams.set("playerId", playerId);
  url.searchParams.set("playerToken", playerToken);
  if (variant) {
    url.searchParams.set("variant", variant);
  }

  return fetchJson(url.toString(), {
    headers: {
      "Content-Type": "application/json",
    },
  });
}

export function leavePrivateRoom(roomCode, playerId, playerToken) {
  return request(
    `/private-rooms/${encodeURIComponent(roomCode)}/leave`,
    {
      method: "POST",
      body: JSON.stringify({
        playerId,
        playerToken,
      }),
    },
    null,
  );
}

export function fetchTable(variant = DEFAULT_VARIANT_ID) {
  return request("/table", {}, variant);
}

export function joinPublicTable(playerName, clientSeed, variant = DEFAULT_VARIANT_ID, bootAmount) {
  return request(
    "/public/join",
    {
      method: "POST",
      body: JSON.stringify({
        playerName,
        clientSeed,
        ...(typeof bootAmount === "number" && bootAmount > 0 ? { bootAmount } : {}),
      }),
    },
    variant,
  );
}

export function fetchPublicLobbyConfig() {
  return request("/public/config", {}, null);
}

export function fetchPlatformProfile(tokenOrSession, gameId) {
  return request(
    "/platform/profile",
    {
      method: "POST",
      body: JSON.stringify(buildPlatformSessionPayload(tokenOrSession, gameId)),
    },
    null,
  );
}

export function createPlatformPublicSession(tokenOrSession, gameId, clientSeed, variant = DEFAULT_VARIANT_ID, bootAmount) {
  return request(
    "/platform/session",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        clientSeed,
        variant,
        ...(typeof bootAmount === "number" && bootAmount > 0 ? { bootAmount } : {}),
      }),
    },
    null,
  );
}

export function fetchPlatformDebitTransactions(tokenOrSession, gameId, offset = 0, limit = null, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/platform/transactions/debit",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        offset,
        ...(typeof limit === "number" && limit > 0 ? { limit } : {}),
        ...(variant ? { variant } : {}),
      }),
    },
    null,
  );
}

export function fetchPlatformCreditTransactions(tokenOrSession, gameId, offset = 0, limit = null, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/platform/transactions/credit",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        offset,
        ...(typeof limit === "number" && limit > 0 ? { limit } : {}),
        ...(variant ? { variant } : {}),
      }),
    },
    null,
  );
}

export function fetchPlatformRoundHistory(tokenOrSession, gameId, offset = 0, limit = null, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/platform/history/rounds",
    {
      method: "POST",
      body: JSON.stringify({
        ...buildPlatformSessionPayload(tokenOrSession, gameId),
        offset,
        ...(typeof limit === "number" && limit > 0 ? { limit } : {}),
        ...(variant ? { variant } : {}),
      }),
    },
    null,
  );
}

export function fetchPublicSession(playerId, playerToken, variant = DEFAULT_VARIANT_ID) {
  const url = new URL(buildApiUrl("/public/session", variant));
  url.searchParams.set("playerId", playerId);
  url.searchParams.set("playerToken", playerToken);

  return fetchJson(url.toString(), {
    headers: {
      "Content-Type": "application/json",
    },
  });
}

export function performPublicAction(playerId, playerToken, actionType, payload = {}, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/public/action",
    {
      method: "POST",
      body: JSON.stringify({
        playerId,
        playerToken,
        actionType,
        payload,
      }),
    },
    variant,
  );
}

export function leavePublicTable(playerId, playerToken, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/public/leave",
    {
      method: "POST",
      body: JSON.stringify({
        playerId,
        playerToken,
      }),
    },
    variant,
  );
}

export function startRound(variant = DEFAULT_VARIANT_ID) {
  return request(
    "/round/start",
    {
      method: "POST",
    },
    variant,
  );
}

export function performAction(actionType, payload = {}, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/action",
    {
      method: "POST",
      body: JSON.stringify({
        playerId: "user-1",
        actionType,
        payload,
      }),
    },
    variant,
  );
}

export function fetchHistory(variant = DEFAULT_VARIANT_ID) {
  return request("/history", {}, variant);
}

export function startAutoplay(settings, variant = DEFAULT_VARIANT_ID) {
  return request(
    "/autoplay/start",
    {
      method: "POST",
      body: JSON.stringify(settings),
    },
    variant,
  );
}

export function stopAutoplay(variant = DEFAULT_VARIANT_ID) {
  return request(
    "/autoplay/stop",
    {
      method: "POST",
    },
    variant,
  );
}

export function buildEventSourceUrl(variant = DEFAULT_VARIANT_ID) {
  return buildApiUrl("/events", variant);
}

export function buildTournamentWebSocketUrl() {
  const apiUrl = new URL(API_BASE);
  const protocol = apiUrl.protocol === "https:" ? "wss:" : "ws:";
  return `${protocol}//${apiUrl.host}/ws/tournaments`;
}

export function fetchTournaments(variant = DEFAULT_VARIANT_ID) {
  return request("/tournaments", {}, variant || null);
}

export function fetchTournamentDetail(tournamentId, playerId = null) {
  const url = new URL(buildApiUrl(`/tournaments/${encodeURIComponent(tournamentId)}`, null));
  if (playerId) {
    url.searchParams.set("playerId", playerId);
  }
  return fetchJson(url.toString(), {
    headers: { "Content-Type": "application/json" },
  });
}

export function fetchTournamentLeaderboard(tournamentId, playerId = null) {
  const url = new URL(buildApiUrl(`/tournaments/${encodeURIComponent(tournamentId)}/leaderboard`, null));
  if (playerId) {
    url.searchParams.set("playerId", playerId);
  }
  return fetchJson(url.toString(), {
    headers: { "Content-Type": "application/json" },
  });
}

export function registerForTournament(tournamentId, { playerName, clientSeed, platformSession = null } = {}) {
  const platformFields = platformSession ? buildPlatformSessionPayload(platformSession, platformSession.gameId) : {};
  return request(
    `/tournaments/${encodeURIComponent(tournamentId)}/register`,
    {
      method: "POST",
      body: JSON.stringify({
        playerName,
        clientSeed,
        ...platformFields,
      }),
    },
    null,
  );
}

export function unregisterFromTournament(tournamentId, playerId, playerToken) {
  return request(
    `/tournaments/${encodeURIComponent(tournamentId)}/unregister`,
    {
      method: "POST",
      body: JSON.stringify({ playerId, playerToken }),
    },
    null,
  );
}

export function fetchTournamentSession(tournamentId, playerId, playerToken) {
  const url = new URL(buildApiUrl(`/tournaments/${encodeURIComponent(tournamentId)}/session`, null));
  url.searchParams.set("playerId", playerId);
  url.searchParams.set("playerToken", playerToken);
  return fetchJson(url.toString(), {
    headers: { "Content-Type": "application/json" },
  });
}

export function performTournamentAction(tournamentId, playerId, playerToken, type, payload = {}) {
  return request(
    `/tournaments/${encodeURIComponent(tournamentId)}/action`,
    {
      method: "POST",
      body: JSON.stringify({ playerId, playerToken, type, payload }),
    },
    null,
  );
}

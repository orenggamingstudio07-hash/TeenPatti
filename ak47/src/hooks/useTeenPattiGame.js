import { useCallback, useEffect, useRef, useState, startTransition } from "react";
import { DEFAULT_VARIANT_ID } from "../config/variant";
import {
  joinPublicTable,
  createPlatformPublicSession,
  fetchPublicSession,
  leavePublicTable as apiLeavePublicTable,
  performPublicAction,
  getPublicTableWebSocketUrl
} from "../lib/api";
import { getPlatformLaunchContext } from "../lib/platformLaunch";
import { createClientSeed } from "../lib/clientSeed";

const INITIAL_PUBLIC_LOADING_DELAY_MS = 0;
const SOCKET_HEARTBEAT_INTERVAL_MS = 15000;
const SOCKET_ACK_TIMEOUT_MS = 10000;
const SOCKET_RECONNECT_MAX_ATTEMPTS = 12;
const pendingPublicSessionRequests = new Map();

function createWindowId() {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }

  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

function getWindowId() {
  if (typeof window === "undefined") {
    return "server";
  }

  const current = window.name?.trim();
  if (current) {
    return current;
  }

  const next = `teen-patti-window-${createWindowId()}`;
  window.name = next;
  return next;
}

function getSessionStorageKey(variant) {
  return `teen-patti-public-session:${variant}:${getWindowId()}`;
}

function getCurrentPlatformToken() {
  return String(getPlatformLaunchContext()?.token || "").trim();
}

function getPendingRequestKey(variant, platformToken = getCurrentPlatformToken()) {
  return `${getSessionStorageKey(variant)}:${platformToken || "guest"}`;
}

function readStoredSession(variant) {
  try {
    const key = getSessionStorageKey(variant);
    const raw = window.sessionStorage.getItem(key);
    if (!raw) {
      return null;
    }

    const parsed = JSON.parse(raw);
    if (!parsed?.playerId || !parsed?.playerToken || !parsed?.clientSeed) {
      window.sessionStorage.removeItem(key);
      return null;
    }

    const currentToken = getCurrentPlatformToken();
    const storedToken = String(parsed.platformToken || "").trim();
    if (storedToken !== currentToken) {
      window.sessionStorage.removeItem(key);
      pendingPublicSessionRequests.delete(getPendingRequestKey(variant, storedToken));
      return null;
    }

    return parsed;
  } catch {
    return null;
  }
}

function clearPendingPublicSessionRequests(variant) {
  try {
    const baseKey = getSessionStorageKey(variant);
    const prefix = `${baseKey}:`;
    for (const key of pendingPublicSessionRequests.keys()) {
      if (key === baseKey || key.startsWith(prefix)) {
        pendingPublicSessionRequests.delete(key);
      }
    }
  } catch {}
}

function writeStoredSession(variant, session) {
  try {
    const key = getSessionStorageKey(variant);
    const currentToken = getCurrentPlatformToken();
    if (!session?.playerId || !session?.playerToken || !session?.clientSeed) {
      window.sessionStorage.removeItem(key);
      clearPendingPublicSessionRequests(variant);
      return;
    }

    const platformToken = String(session.platformToken ?? currentToken).trim();
    window.sessionStorage.setItem(
      key,
      JSON.stringify({
        playerId: session.playerId,
        playerToken: session.playerToken,
        clientSeed: session.clientSeed,
        platformToken,
      })
    );
  } catch {}
}

export function clearStoredPublicSession(variant) {
  writeStoredSession(variant, null);
  clearPendingPublicSessionRequests(variant);
}

function createPublicSessionOnce(variant, bootAmount = null) {
  const platformContext = getPlatformLaunchContext();
  const platformToken = String(platformContext?.token || "").trim();
  const bootKey = typeof bootAmount === "number" && bootAmount > 0 ? `:boot=${bootAmount}` : "";
  const key = `${getPendingRequestKey(variant, platformToken)}${bootKey}`;
  const pending = pendingPublicSessionRequests.get(key);
  if (pending) {
    return pending;
  }

  const request = (async () => {
    const clientSeed = createClientSeed();
    const data = platformContext
      ? await createPlatformPublicSession(platformContext, platformContext.gameId, clientSeed, variant, bootAmount)
      : await joinPublicTable(undefined, clientSeed, variant, bootAmount);

    return {
      ...data,
      clientSeed,
      platformToken,
    };
  })();

  pendingPublicSessionRequests.set(key, request);
  // Only dedupe while in flight so future joins never reuse a dead/left session.
  request
    .finally(() => {
      if (pendingPublicSessionRequests.get(key) === request) {
        pendingPublicSessionRequests.delete(key);
      }
    })
    .catch(() => {});
  return request;
}

function normalizeSession(session) {
  const table = session?.table || null;

  if (!table) {
    return null;
  }

  const roundSeats = table?.round?.seats || [];
  const viewerIsSeatedInCurrentRound =
    table?.round?.status !== "complete" &&
    roundSeats.some((seat) => seat?.isUser || seat?.id === session.playerId);
  const playerStatus = viewerIsSeatedInCurrentRound ? "active_at_table" : session.playerStatus;

  return {
    ...table,
    viewerPlayerStatus: viewerIsSeatedInCurrentRound ? "active_at_table" : table.viewerPlayerStatus,
    playerId: session.playerId,
    playerToken: session.playerToken,
    playerName: session.playerName,
    playerStatus,
    connected: session.connected,
    joinedAt: session.joinedAt,
    lastSeenAt: session.lastSeenAt
  };
}

function getReconnectDelay(attempt) {
  if (attempt <= 0) {
    return 500;
  }

  if (attempt === 1) {
    return 1000;
  }

  if (attempt === 2) {
    return 2000;
  }

  return 5000;
}

function waitForInitialLoadingDelay(startedAt) {
  const elapsed = Date.now() - startedAt;
  const remaining = INITIAL_PUBLIC_LOADING_DELAY_MS - elapsed;

  if (remaining <= 0) {
    return Promise.resolve();
  }

  return new Promise((resolve) => {
    window.setTimeout(resolve, remaining);
  });
}

export function useTeenPattiGame(variant = DEFAULT_VARIANT_ID, enabled = true, bootAmount = null) {
  const [tableState, setTableState] = useState(null);
  const [loading, setLoading] = useState(true);
  const [acting, setActing] = useState(false);
  const [error, setError] = useState("");
  const [errorCode, setErrorCode] = useState("");
  const sessionRef = useRef(null);
  const socketRef = useRef(null);
  const reconnectTimeoutRef = useRef(null);
  const reconnectAttemptRef = useRef(0);
  const heartbeatIntervalRef = useRef(null);
  const manualCloseRef = useRef(false);
  const socketReadyRef = useRef(false);
  const connectingSocketRef = useRef(false);
  const pendingRequestsRef = useRef(new Map());
  const requestSequenceRef = useRef(1);
  const packableActionsRef = useRef(new Set(["blind", "chaal", "raise", "show"]));

  function nextRequestId() {
    const current = requestSequenceRef.current;
    requestSequenceRef.current += 1;
    return `public-table-request-${current}`;
  }

  const applyState = useCallback((session) => {
    const clientSeed = session.clientSeed || sessionRef.current?.clientSeed;
    sessionRef.current = {
      playerId: session.playerId,
      playerToken: session.playerToken,
      clientSeed
    };
    writeStoredSession(variant, sessionRef.current);

    startTransition(() => {
      setTableState(normalizeSession(session));
      setLoading(false);
    });
  }, [variant]);

  function rejectPendingRequests(message) {
    pendingRequestsRef.current.forEach(({ reject, timeoutId }) => {
      if (timeoutId) {
        window.clearTimeout(timeoutId);
      }
      reject(new Error(message));
    });
    pendingRequestsRef.current.clear();
  }

  function clearReconnectTimer() {
    if (reconnectTimeoutRef.current) {
      window.clearTimeout(reconnectTimeoutRef.current);
      reconnectTimeoutRef.current = null;
    }
  }

  function clearHeartbeat() {
    if (heartbeatIntervalRef.current) {
      window.clearInterval(heartbeatIntervalRef.current);
      heartbeatIntervalRef.current = null;
    }
  }

  function isConnectionError(message = "") {
    return /connection is not ready|connection closed|connection interrupted|websocket|timed out|authenticate/i.test(
      String(message)
    );
  }

  // Proxies and load balancers drop websockets that sit idle for ~60s, so keep a
  // client-originated frame flowing even when the table has no activity.
  function startHeartbeat(socket) {
    clearHeartbeat();
    heartbeatIntervalRef.current = window.setInterval(() => {
      if (socket.readyState !== WebSocket.OPEN) {
        return;
      }
      try {
        socket.send(JSON.stringify({ type: "public_table:ping", payload: {} }));
      } catch {}
    }, SOCKET_HEARTBEAT_INTERVAL_MS);
  }

  async function emitWithAck(type, payload = {}) {
    const socket = socketRef.current;

    if (!socket || socket.readyState !== WebSocket.OPEN || !socketReadyRef.current) {
      throw new Error("Public table connection is not ready.");
    }

    const requestId = nextRequestId();

    return new Promise((resolve, reject) => {
      const timeoutId = window.setTimeout(() => {
        const pending = pendingRequestsRef.current.get(requestId);
        if (!pending) {
          return;
        }
        pendingRequestsRef.current.delete(requestId);
        reject(new Error("Public table request timed out."));
      }, SOCKET_ACK_TIMEOUT_MS);

      pendingRequestsRef.current.set(requestId, {
        resolve: (data) => {
          window.clearTimeout(timeoutId);
          resolve(data);
        },
        reject: (error) => {
          window.clearTimeout(timeoutId);
          reject(error);
        },
        timeoutId
      });

      try {
        socket.send(
          JSON.stringify({
            type,
            requestId,
            payload
          })
        );
      } catch (error) {
        pendingRequestsRef.current.delete(requestId);
        window.clearTimeout(timeoutId);
        reject(error instanceof Error ? error : new Error("Public table connection is not ready."));
      }
    });
  }

  async function runTransportAction(actionType, payload = {}) {
    const session = sessionRef.current;
    if (!session) {
      throw new Error("Public table session is not ready.");
    }

    try {
      if (socketRef.current?.readyState === WebSocket.OPEN && socketReadyRef.current) {
        return await emitWithAck("public_table:action", { actionType, payload });
      }
    } catch (error) {
      if (!isConnectionError(error?.message)) {
        throw error;
      }
    }

    return performPublicAction(
      session.playerId,
      session.playerToken,
      actionType,
      payload,
      variant
    );
  }

  useEffect(() => {
    if (!enabled) {
      manualCloseRef.current = true;
      clearReconnectTimer();
      clearHeartbeat();
      socketRef.current?.close();
      socketRef.current = null;
      rejectPendingRequests("Public table connection closed.");
      startTransition(() => {
        setTableState(null);
        setError("");
      });
      setLoading(false);
      return undefined;
    }

    let cancelled = false;
    manualCloseRef.current = false;

    setLoading(true);
    setError("");

    async function connectSocket(data) {
      if (cancelled) {
        return;
      }

      socketReadyRef.current = false;
      connectingSocketRef.current = true;

      const previousSocket = socketRef.current;
      socketRef.current = null;
      if (previousSocket && previousSocket.readyState < WebSocket.CLOSING) {
        try {
          previousSocket.close();
        } catch {}
      }

      try {
        await new Promise((resolve, reject) => {
          const socket = new WebSocket(getPublicTableWebSocketUrl());
          socketRef.current = socket;
          let settled = false;

          const settle = (fn, value) => {
            if (settled) {
              return;
            }
            settled = true;
            fn(value);
          };

          socket.addEventListener("open", () => {
            reconnectAttemptRef.current = 0;
            startHeartbeat(socket);
            const requestId = nextRequestId();
            const timeoutId = window.setTimeout(() => {
              const pending = pendingRequestsRef.current.get(requestId);
              if (!pending) {
                return;
              }
              pendingRequestsRef.current.delete(requestId);
              socketReadyRef.current = false;
              settle(reject, new Error("Public table authentication timed out."));
            }, SOCKET_ACK_TIMEOUT_MS);

            pendingRequestsRef.current.set(requestId, {
              resolve: (snapshot) => {
                window.clearTimeout(timeoutId);
                if (cancelled || socketRef.current !== socket) {
                  settle(reject, new Error("Public table connection closed."));
                  return;
                }
                socketReadyRef.current = true;
                if (snapshot) {
                  applyState({
                    ...snapshot,
                    clientSeed: sessionRef.current?.clientSeed || data.clientSeed
                  });
                }
                if (!cancelled) {
                  setError("");
                }
                settle(resolve);
              },
              reject: (nextError) => {
                window.clearTimeout(timeoutId);
                socketReadyRef.current = false;
                settle(reject, nextError instanceof Error ? nextError : new Error(String(nextError)));
              },
              timeoutId
            });

            try {
              socket.send(
                JSON.stringify({
                  type: "public_table:authenticate",
                  requestId,
                  payload: {
                    variant,
                    playerId: data.playerId,
                    playerToken: data.playerToken
                  }
                })
              );
            } catch (error) {
              window.clearTimeout(timeoutId);
              pendingRequestsRef.current.delete(requestId);
              settle(reject, error instanceof Error ? error : new Error("Public table connection failed."));
            }
          });

          socket.addEventListener("message", (event) => {
            try {
              const message = JSON.parse(event.data);
              const pending = message.requestId ? pendingRequestsRef.current.get(message.requestId) : null;

              if (pending) {
                pendingRequestsRef.current.delete(message.requestId);
                if (message.status === "ok") {
                  pending.resolve(message.data);
                } else {
                  const err = new Error(message.message || "Request failed.");
                  if (message.code) {
                    err.code = message.code;
                  }
                  pending.reject(err);
                }
                return;
              }

              if (message.type === "public_table:snapshot" && message.payload) {
                applyState(message.payload);
                setError("");
                return;
              }

              if (message.type === "public_table:session_closed") {
                manualCloseRef.current = true;
                socketReadyRef.current = false;
                clearReconnectTimer();
                writeStoredSession(variant, null);
                sessionRef.current = null;
                setError(message.message || "Public table session expired.");
                startTransition(() => {
                  setTableState(null);
                });
                setActing(false);
                socket.close();
                return;
              }

              if (message.type === "public_table:error") {
                setError(message.message || "Public table action failed.");
                setErrorCode(message.code || "");
              }
            } catch {
              if (!cancelled) {
                setError("Unable to process live table updates.");
              }
            }
          });

          socket.addEventListener("close", () => {
            if (socketRef.current !== socket) {
              return;
            }

            socketRef.current = null;
            socketReadyRef.current = false;
            clearHeartbeat();
            rejectPendingRequests("Public table connection closed.");
            setActing(false);

            if (cancelled || manualCloseRef.current || !sessionRef.current) {
              settle(reject, new Error("Public table connection closed."));
              return;
            }

            if (!settled) {
              settle(reject, new Error("Public table connection closed."));
            }

            reconnectAttemptRef.current += 1;
            if (reconnectAttemptRef.current > SOCKET_RECONNECT_MAX_ATTEMPTS) {
              setError("Live connection lost. Refresh the page to rejoin the table.");
              return;
            }

            const delay = getReconnectDelay(reconnectAttemptRef.current);
            setError("Live connection interrupted. Reconnecting...");
            clearReconnectTimer();
            reconnectTimeoutRef.current = window.setTimeout(async () => {
              try {
                const latest = await fetchPublicSession(
                  sessionRef.current.playerId,
                  sessionRef.current.playerToken,
                  variant
                );
                if (cancelled || manualCloseRef.current || !sessionRef.current) {
                  return;
                }
                applyState({
                  ...latest,
                  clientSeed: sessionRef.current.clientSeed
                });
                await connectSocket({
                  playerId: latest.playerId,
                  playerToken: latest.playerToken,
                  clientSeed: sessionRef.current.clientSeed
                });
              } catch (nextError) {
                if (cancelled || manualCloseRef.current) {
                  return;
                }
                // Keep the session and keep retrying so controls can still use HTTP.
                setError(nextError.message || "Live connection interrupted. Reconnecting...");
                reconnectAttemptRef.current += 1;
                if (reconnectAttemptRef.current <= SOCKET_RECONNECT_MAX_ATTEMPTS && sessionRef.current) {
                  clearReconnectTimer();
                  reconnectTimeoutRef.current = window.setTimeout(() => {
                    if (!cancelled && !manualCloseRef.current && sessionRef.current) {
                      connectSocket({
                        playerId: sessionRef.current.playerId,
                        playerToken: sessionRef.current.playerToken,
                        clientSeed: sessionRef.current.clientSeed
                      }).catch(() => {});
                    }
                  }, getReconnectDelay(reconnectAttemptRef.current));
                }
              }
            }, delay);
          });

          socket.addEventListener("error", () => {
            if (!cancelled && !manualCloseRef.current && socketRef.current === socket) {
              setError("Public table websocket connection failed.");
            }
          });
        });
      } finally {
        connectingSocketRef.current = false;
      }
    }

    async function bootstrap() {
      const loadingStartedAt = Date.now();

      try {
        let session = readStoredSession(variant);
        let data;
        let reusedStoredSession = false;

        if (session?.playerId && session?.playerToken && session?.clientSeed) {
          try {
            const fetched = await fetchPublicSession(session.playerId, session.playerToken, variant);
            const fetchedBoot = fetched?.table?.config?.bootAmount;
            const bootMismatch =
              typeof bootAmount === "number" &&
              bootAmount > 0 &&
              typeof fetchedBoot === "number" &&
              fetchedBoot !== bootAmount;
            if (
              !fetched ||
              fetched.playerStatus === "left" ||
              bootMismatch ||
              (!fetched.table && fetched.playerStatus !== "matchmaking")
            ) {
              writeStoredSession(variant, null);
              sessionRef.current = null;
            } else {
              data = {
                ...fetched,
                clientSeed: session.clientSeed,
              };
              reusedStoredSession = true;
            }
          } catch {
            writeStoredSession(variant, null);
            sessionRef.current = null;
          }
        }

        const activePlatformToken = getCurrentPlatformToken();
        let retriedWithFreshSession = false;

        while (!cancelled) {
          if (!data) {
            data = await createPublicSessionOnce(variant, bootAmount);
            reusedStoredSession = false;
          }

          let consecutivePollErrors = 0;
          const matchmakingStartedAt = Date.now();
          while (!cancelled && data?.playerStatus === "matchmaking" && !data?.table) {
            if (Date.now() - matchmakingStartedAt > 30000) {
              writeStoredSession(variant, null);
              sessionRef.current = null;
              throw new Error("Matchmaking timed out. Please try joining the table again.");
            }
            const clientSeed = data.clientSeed || session?.clientSeed;
            sessionRef.current = {
              playerId: data.playerId,
              playerToken: data.playerToken,
              clientSeed,
              platformToken: activePlatformToken,
            };
            writeStoredSession(variant, sessionRef.current);
            setError("Teen Patti matchmaking is finding the right table. Please wait.");
            await new Promise((resolve) => window.setTimeout(resolve, 500));
            if (cancelled) {
              return;
            }
            try {
              const polled = await fetchPublicSession(data.playerId, data.playerToken, variant);
              data = { ...polled, clientSeed, platformToken: activePlatformToken };
              consecutivePollErrors = 0;
            } catch (pollError) {
              consecutivePollErrors += 1;
              if (consecutivePollErrors >= 6) {
                writeStoredSession(variant, null);
                sessionRef.current = null;
                throw pollError;
              }
            }
          }

          if (cancelled) {
            return;
          }

          if (data?.table && data?.playerStatus !== "left") {
            break;
          }

          // If a resumed stored session turned stale/left, seamlessly join once with a fresh session.
          writeStoredSession(variant, null);
          sessionRef.current = null;
          if (reusedStoredSession && !retriedWithFreshSession) {
            retriedWithFreshSession = true;
            session = null;
            data = null;
            continue;
          }
          throw new Error("Unable to assign a table for this session. Please try again.");
        }

        if (cancelled) {
          return;
        }

        await waitForInitialLoadingDelay(loadingStartedAt);

        if (cancelled) {
          return;
        }

        applyState(data);
        setError("");
        try {
          await connectSocket(data);
        } catch (socketError) {
          if (!cancelled) {
            setError(socketError.message || "Live connection interrupted. Reconnecting...");
          }
        }
      } catch (nextError) {
        if (!cancelled) {
          await waitForInitialLoadingDelay(loadingStartedAt);

          if (cancelled) {
            return;
          }

          setError(nextError.message);
          setErrorCode(nextError?.code || "");
          setLoading(false);
        }
      }
    }

    bootstrap();

    return () => {
      cancelled = true;
      manualCloseRef.current = true;
      socketReadyRef.current = false;
      connectingSocketRef.current = false;
      clearReconnectTimer();
      clearHeartbeat();
      rejectPendingRequests("Public table connection closed.");
      socketRef.current?.close();
      socketRef.current = null;
    };
  }, [variant, enabled, applyState, bootAmount]);

  async function runAction(actionType, payload) {
    if (acting || !sessionRef.current) {
      return;
    }

    setActing(true);
    setError("");
    setErrorCode("");

    try {
      const data = await runTransportAction(actionType, payload || {});
      applyState(data);
    } catch (nextError) {
      const message = nextError.message || "Request failed";
      const code = nextError.code || "";
      setErrorCode(code);

      const isPlatformError =
        Boolean(getPlatformLaunchContext()?.token) ||
        code === "platform_operator_refusal" ||
        code === "platform_session_expired" ||
        code === "platform_balance_failed" ||
        code === "platform_balance_timeout";

      if (!isPlatformError && message.includes("Insufficient balance") && packableActionsRef.current.has(actionType)) {
        try {
          const packed = await runTransportAction("pack", {});
          applyState(packed);
          setError("You don't have enough chips to place that bet. Your cards were packed.");
        } catch {
          setError("You don't have enough chips to place that bet.");
        }
      } else {
        setError(message);
      }
    } finally {
      setActing(false);
    }
  }

  async function startRound() {
    if (acting || !sessionRef.current) {
      return;
    }

    setActing(true);
    setError("");

    try {
      const data = await fetchPublicSession(
        sessionRef.current.playerId,
        sessionRef.current.playerToken,
        variant
      );
      applyState(data);
    } catch (nextError) {
      setError(nextError.message);
    } finally {
      setActing(false);
    }
  }

  async function readyNextRound() {
    if (acting || !sessionRef.current) {
      return;
    }

    setActing(true);
    setError("");

    try {
      const data = await runTransportAction("ready_next_round", {});
      applyState(data);
    } catch (nextError) {
      setError(nextError.message);
    } finally {
      setActing(false);
    }
  }

  async function leaveTable() {
    const session = sessionRef.current;
    if (!session) {
      return;
    }

    const canLeaveOverSocket =
      socketRef.current?.readyState === WebSocket.OPEN && socketReadyRef.current;

    try {
      if (canLeaveOverSocket) {
        try {
          await emitWithAck("public_table:leave");
        } catch {
          await apiLeavePublicTable(session.playerId, session.playerToken, variant);
        }
      } else {
        await apiLeavePublicTable(
          session.playerId,
          session.playerToken,
          variant
        );
      }
    } catch (nextError) {
      setError(nextError?.message || "Unable to leave the table. Please try again.");
      throw nextError;
    }

    manualCloseRef.current = true;
    clearReconnectTimer();
    clearHeartbeat();
    socketReadyRef.current = false;

    writeStoredSession(variant, null);
    sessionRef.current = null;
    rejectPendingRequests("Public table connection closed.");
    socketRef.current?.close();
    socketRef.current = null;
    startTransition(() => {
      setTableState(null);
    });
  }

  async function startAutoplay() {
    setError("Autoplay is not available in public multiplayer.");
  }

  async function stopAutoplay() {
    setError("Autoplay is not available in public multiplayer.");
  }

  return {
    tableState,
    loading,
    acting,
    error,
    errorCode,
    runAction,
    startRound,
    readyNextRound,
    startAutoplay,
    stopAutoplay,
    leaveTable
  };
}

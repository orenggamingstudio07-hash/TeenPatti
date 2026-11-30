import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import CasinoTable from "./CasinoTable";
import TableControls from "./TableControls";
import {
  buildTournamentWebSocketUrl,
  fetchPlatformProfile,
  fetchTournamentDetail,
  fetchTournaments,
  fetchTournamentSession,
  performTournamentAction,
  registerForTournament,
  unregisterFromTournament,
} from "../lib/api";
import { createClientSeed } from "../lib/clientSeed";
import {
  exitGame,
  formatCurrencyAmount,
  getPlatformLaunchContext,
} from "../lib/platformLaunch";
import { buildStakeControlState } from "../lib/stakeControl";

const STORAGE_KEY = "tp_tournament_sessions_v1";
const GUEST_NAME_STORAGE_KEY = "tp_guest_display_name_v1";

function readOrCreateGuestName() {
  if (typeof window === "undefined") return "Player";
  try {
    const existing = window.localStorage.getItem(GUEST_NAME_STORAGE_KEY);
    if (existing && existing.trim()) return existing.trim();
    const generated = `Guest_${Math.floor(100000 + Math.random() * 900000)}`;
    window.localStorage.setItem(GUEST_NAME_STORAGE_KEY, generated);
    return generated;
  } catch {
    return "Player";
  }
}

function readStoredTournamentSessions() {
  if (typeof window === "undefined") return {};
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    return raw ? JSON.parse(raw) : {};
  } catch {
    return {};
  }
}

function writeStoredTournamentSession(tournamentId, session) {
  if (typeof window === "undefined") return;
  try {
    const all = readStoredTournamentSessions();
    if (!session) {
      delete all[tournamentId];
    } else {
      all[tournamentId] = session;
    }
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(all));
  } catch {}
}

function formatStatusLabel(status) {
  return String(status || "").replaceAll("_", " ").replace(/\b\w/g, (c) => c.toUpperCase());
}

function formatScheduleTime(iso) {
  if (!iso) return "—";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString("en-IN", {
    day: "2-digit",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function formatCountdown(iso, nowMs) {
  if (!iso) return null;
  const targetMs = Date.parse(iso);
  if (!Number.isFinite(targetMs)) return null;
  const remainingSec = Math.max(0, Math.ceil((targetMs - nowMs) / 1000));
  const mins = Math.floor(remainingSec / 60);
  const secs = remainingSec % 60;
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
}

export default function TournamentsScreen({
  variantId = null,
  variantLabel = "Teen Patti",
  initialTournamentId = null,
  onBack,
}) {
  const [platformLaunchContext] = useState(() => getPlatformLaunchContext());
  const [platformProfile, setPlatformProfile] = useState(null);
  const [guestName] = useState(() => readOrCreateGuestName());
  const [tournaments, setTournaments] = useState([]);
  const [loadingList, setLoadingList] = useState(true);
  const [activeTournamentId, setActiveTournamentId] = useState(initialTournamentId || null);
  const [activeTab, setActiveTab] = useState("overview");
  const [sessionState, setSessionState] = useState(null);
  const [publicDetail, setPublicDetail] = useState(null);
  const [storedSessions, setStoredSessions] = useState(() => readStoredTournamentSessions());
  const [busy, setBusy] = useState(false);
  const [acting, setActing] = useState(false);
  const [error, setError] = useState("");
  const [nowMs, setNowMs] = useState(() => Date.now());
  const socketRef = useRef(null);

  const currency = platformProfile?.currency || platformLaunchContext?.currency || "INR";
  const lang = platformLaunchContext?.lang || "en";
  const playerName = platformProfile?.username || platformLaunchContext?.username || guestName || "Player";
  const closeUrl = platformLaunchContext?.closeUrl || null;

  const syncProfile = useCallback(async () => {
    if (!platformLaunchContext?.token || (!platformLaunchContext?.gameId && !platformLaunchContext?.gid)) {
      return;
    }
    try {
      const profile = await fetchPlatformProfile(platformLaunchContext, platformLaunchContext.gameId);
      setPlatformProfile(profile);
    } catch {}
  }, [platformLaunchContext]);

  const loadTournamentList = useCallback(async () => {
    setLoadingList(true);
    setError("");
    try {
      const data = await fetchTournaments(variantId);
      setTournaments(Array.isArray(data?.items) ? data.items : []);
    } catch (err) {
      setError(err?.message || "Unable to load tournaments.");
    } finally {
      setLoadingList(false);
    }
  }, [variantId]);

  useEffect(() => {
    setStoredSessions(readStoredTournamentSessions());
    void syncProfile();
    void loadTournamentList();
    const timer = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [syncProfile, loadTournamentList]);

  const activeCreds = activeTournamentId ? storedSessions[activeTournamentId] : null;

  const refreshActiveTournament = useCallback(async () => {
    if (!activeTournamentId) return;
    try {
      if (activeCreds?.playerId && activeCreds?.playerToken) {
        const nextSession = await fetchTournamentSession(
          activeTournamentId,
          activeCreds.playerId,
          activeCreds.playerToken,
        );
        setSessionState(nextSession);
        setPublicDetail(nextSession.tournament || null);
      } else {
        const detail = await fetchTournamentDetail(activeTournamentId, null);
        setPublicDetail(detail);
        setSessionState(null);
      }
    } catch (err) {
      if (err?.code === "tournament_session_invalid") {
        writeStoredTournamentSession(activeTournamentId, null);
        setStoredSessions(readStoredTournamentSessions());
        setSessionState(null);
      } else {
        setError(err?.message || "Unable to refresh tournament.");
      }
    }
  }, [activeTournamentId, activeCreds?.playerId, activeCreds?.playerToken]);

  useEffect(() => {
    if (!activeTournamentId) {
      if (socketRef.current) {
        try {
          socketRef.current.close();
        } catch {}
        socketRef.current = null;
      }
      return undefined;
    }

    void refreshActiveTournament();
    let cancelled = false;
    let pollTimer = null;

    try {
      const ws = new WebSocket(buildTournamentWebSocketUrl());
      socketRef.current = ws;

      ws.addEventListener("open", () => {
        ws.send(
          JSON.stringify({
            type: "tournament:subscribe",
            tournamentId: activeTournamentId,
            playerId: activeCreds?.playerId || null,
            playerToken: activeCreds?.playerToken || null,
          }),
        );
      });

      ws.addEventListener("message", (event) => {
        if (cancelled) return;
        try {
          const msg = JSON.parse(event.data);
          if (
            msg.type === "tournament:subscribed" ||
            msg.type === "tournament:state" ||
            msg.type === "tournament:action_ack"
          ) {
            const data = msg.data;
            if (data?.playerId) {
              setSessionState(data);
              setPublicDetail(data.tournament || null);
            } else if (data?.tournament) {
              setPublicDetail(data.tournament);
            }
          } else if (msg.type === "tournament:error") {
            setError(msg.error?.message || "Tournament error.");
          }
        } catch {}
      });
    } catch {}

    pollTimer = window.setInterval(() => {
      if (!cancelled) {
        void refreshActiveTournament();
      }
    }, 4000);

    return () => {
      cancelled = true;
      if (pollTimer) window.clearInterval(pollTimer);
      if (socketRef.current) {
        try {
          socketRef.current.close();
        } catch {}
        socketRef.current = null;
      }
    };
  }, [activeTournamentId, activeCreds?.playerId, activeCreds?.playerToken, refreshActiveTournament]);

  const activeTable = sessionState?.table || null;
  const activeRound = activeTable?.round || null;
  const isPlayingLiveTable = Boolean(
    sessionState?.playerStatus === "playing" &&
      activeTable &&
      activeTable.tableStatus === "live" &&
      activeRound,
  );

  useEffect(() => {
    if (isPlayingLiveTable) {
      setActiveTab("table");
    }
  }, [isPlayingLiveTable]);

  const handleRegister = async (tournamentId) => {
    setBusy(true);
    setError("");
    try {
      const clientSeed = createClientSeed();
      const result = await registerForTournament(tournamentId, {
        playerName,
        clientSeed,
        platformSession: platformLaunchContext,
      });
      writeStoredTournamentSession(tournamentId, {
        playerId: result.playerId,
        playerToken: result.playerToken,
      });
      setStoredSessions(readStoredTournamentSessions());
      setActiveTournamentId(tournamentId);
      setSessionState(result.session || null);
      setPublicDetail(result.session?.tournament || null);
      setActiveTab("overview");
      void syncProfile();
      void loadTournamentList();
    } catch (err) {
      setError(err?.message || "Failed to register for tournament.");
    } finally {
      setBusy(false);
    }
  };

  const handleUnregister = async () => {
    if (!activeTournamentId || !activeCreds) return;
    setBusy(true);
    setError("");
    try {
      await unregisterFromTournament(activeTournamentId, activeCreds.playerId, activeCreds.playerToken);
      writeStoredTournamentSession(activeTournamentId, null);
      setStoredSessions(readStoredTournamentSessions());
      setSessionState(null);
      setActiveTournamentId(null);
      void syncProfile();
      await loadTournamentList();
    } catch (err) {
      setError(err?.message || "Failed to unregister.");
    } finally {
      setBusy(false);
    }
  };

  const handleTableAction = useCallback(
    async (actionType, payload = {}) => {
      if (!activeTournamentId || !activeCreds) return;
      setActing(true);
      setError("");
      try {
        const nextSession = await performTournamentAction(
          activeTournamentId,
          activeCreds.playerId,
          activeCreds.playerToken,
          actionType,
          payload,
        );
        setSessionState(nextSession);
        setPublicDetail(nextSession.tournament || null);
        void syncProfile();
      } catch (err) {
        setError(err?.message || "Action failed.");
      } finally {
        setActing(false);
      }
    },
    [activeTournamentId, activeCreds, syncProfile],
  );

  const tableSeats = useMemo(() => {
    if (!activeRound?.seats) return [];
    const viewerId = sessionState?.playerId;
    return activeRound.seats.map((seat) => ({
      ...seat,
      isUser: seat.id === viewerId,
    }));
  }, [activeRound?.seats, sessionState?.playerId]);

  const userSeat = useMemo(() => tableSeats.find((s) => s.isUser) || null, [tableSeats]);

  const stakeControlState = useMemo(
    () =>
      buildStakeControlState({
        round: activeRound,
        userSeat,
        acting,
      }),
    [activeRound, userSeat, acting],
  );

  const turnClock = useMemo(() => {
    if (!activeRound?.turnDeadline) return null;
    const deadlineMs = Date.parse(activeRound.turnDeadline);
    if (!Number.isFinite(deadlineMs)) return null;
    const durationMs = activeTable?.config?.turnDurationMs || 20000;
    const remainingMs = Math.max(0, deadlineMs - nowMs);
    return {
      deadlineMs,
      durationMs,
      remainingMs,
      secondsRemaining: Math.ceil(remainingMs / 1000),
      progress: Math.min(1, remainingMs / Math.max(1, durationMs)),
    };
  }, [activeRound?.turnDeadline, activeTable?.config?.turnDurationMs, nowMs]);

  const roundStartClock = useMemo(() => {
    if (!activeRound?.startCountdownEndsAt) return null;
    const deadlineMs = Date.parse(activeRound.startCountdownEndsAt);
    if (!Number.isFinite(deadlineMs)) return null;
    const remainingMs = Math.max(0, deadlineMs - nowMs);
    return {
      deadlineMs,
      remainingMs,
      secondsRemaining: Math.ceil(remainingMs / 1000),
    };
  }, [activeRound?.startCountdownEndsAt, nowMs]);

  const detail = sessionState?.tournament || publicDetail;
  const leaderboard = Array.isArray(detail?.leaderboard) ? detail.leaderboard : [];
  const nextCountdown = detail?.nextScheduledAt ? formatCountdown(detail.nextScheduledAt, nowMs) : null;
  const displayedBalance =
    typeof platformProfile?.balance === "number"
      ? platformProfile.balance
      : typeof sessionState?.playerBalance === "number"
        ? sessionState.playerBalance
        : null;

  // Full-screen Live Tournament Table page when seated and playing
  if (activeTournamentId && activeTab === "table" && isPlayingLiveTable) {
    return (
      <main className="min-h-screen bg-[#080506] text-white">
        <div className="pointer-events-none fixed inset-x-0 top-2 z-[130] flex justify-center px-2 sm:px-3">
          <div className="pointer-events-auto flex items-center gap-1.5 rounded-full border border-[#efc24e]/45 bg-[#1a0d07]/90 px-2.5 py-1 text-[10px] font-bold text-[#ffe6a4] shadow-lg backdrop-blur sm:gap-2 sm:px-3.5 sm:py-1.5 sm:text-xs">
            <span className="truncate max-w-[65vw] sm:max-w-none">
              🏆 {detail?.name} ·{" "}
              {activeTable.stageNumber === 3 ? "FINAL" : `Round ${activeTable.stageNumber}`} · Table #
              {activeTable.tableNumber}
            </span>
            <button
              type="button"
              onClick={() => setActiveTab("leaderboard")}
              className="shrink-0 rounded-full bg-[#efc24e]/20 px-2 py-0.5 text-[10px] text-[#ffd973] hover:bg-[#efc24e]/35 sm:px-2.5 sm:text-[11px]"
            >
              Leaderboard
            </button>
          </div>
        </div>

        <CasinoTable
          round={activeRound}
          seats={tableSeats}
          onAction={handleTableAction}
          acting={acting}
          onExitTable={() => setActiveTab("overview")}
          turnClock={turnClock}
          roundStartClock={roundStartClock}
          nowMs={nowMs}
          waitingForSeat={false}
          variant={activeTable?.config?.variant || { id: detail?.variantId || "classic", label: variantLabel }}
          variantState={activeRound?.variantState || null}
          chipBalance={sessionState?.playerBalance ?? 0}
          currency={currency}
          lang={lang}
          maxPotAmount={activeTable?.config?.maxPotAmount || 0}
          isPublicTable={false}
          isPrivateMode={false}
        />

        {activeRound?.status === "active" && userSeat ? (
          <TableControls
            round={activeRound}
            seats={tableSeats}
            userSeat={userSeat}
            acting={acting}
            onAction={handleTableAction}
            stakeState={stakeControlState}
          />
        ) : null}

        {error ? (
          <div className="fixed bottom-20 left-1/2 z-[140] -translate-x-1/2 rounded-xl border border-rose-400/50 bg-rose-950/90 px-4 py-2 text-xs font-semibold text-rose-100 shadow-lg">
            {error}
          </div>
        ) : null}
      </main>
    );
  }

  return (
    <main className="min-h-screen bg-[radial-gradient(circle_at_top,#2a100c_0%,#130705_48%,#080302_100%)] text-[#fff6e3]">
      {/* Sticky Top Page Header */}
      <header className="sticky top-0 z-30 border-b border-[#efc24e]/20 bg-[#120705]/90 backdrop-blur-md">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-2 px-3 py-2.5 sm:gap-3 sm:px-6 sm:py-3.5">
          <div className="flex min-w-0 items-center gap-2 sm:gap-3">
            {activeTournamentId ? (
              <button
                type="button"
                onClick={() => {
                  setActiveTournamentId(null);
                  setSessionState(null);
                  setPublicDetail(null);
                  setActiveTab("overview");
                  void loadTournamentList();
                }}
                className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-[11px] font-bold text-[#ffe6a4] transition hover:bg-white/10 sm:rounded-xl sm:px-3 sm:py-2 sm:text-xs"
              >
                ← All
              </button>
            ) : (
              <button
                type="button"
                onClick={onBack}
                className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-[11px] font-bold text-[#ffe6a4] transition hover:bg-white/10 sm:rounded-xl sm:px-3 sm:py-2 sm:text-xs"
              >
                ← Lobby
              </button>
            )}
            <div className="min-w-0">
              <p className="truncate text-[8px] font-bold uppercase tracking-[0.16em] text-[#efc24e] sm:text-[10px] sm:tracking-[0.22em]">
                3-Round Knockout · 5 Seats / Table
              </p>
              <h1 className="truncate text-sm font-extrabold tracking-wide text-white sm:text-xl">
                {activeTournamentId && detail ? detail.name : `${variantLabel} Tournaments`}
              </h1>
            </div>
          </div>

          <div className="flex items-center gap-1.5 sm:gap-2.5">
            <div className="rounded-lg border border-[#efc24e]/30 bg-black/40 px-2.5 py-1 text-right sm:rounded-xl sm:px-3 sm:py-1.5">
              <p className="max-w-[96px] truncate text-[9px] font-semibold text-white/60 sm:max-w-none sm:text-[10px]">
                {playerName}
              </p>
              {displayedBalance != null ? (
                <p className="text-[11px] font-extrabold tabular-nums text-[#ffd973] sm:text-xs">
                  {formatCurrencyAmount(displayedBalance, currency, lang)}
                </p>
              ) : null}
            </div>
            {closeUrl ? (
              <button
                type="button"
                onClick={() => exitGame(closeUrl)}
                className="rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-[11px] font-bold text-white/80 hover:bg-white/15 sm:rounded-xl sm:px-3 sm:py-2 sm:text-xs"
              >
                Exit
              </button>
            ) : null}
          </div>
        </div>
      </header>

      {/* Page Body */}
      <div className="mx-auto max-w-6xl px-3 py-4 sm:px-6 sm:py-8">
        {error ? (
          <div className="mb-4 rounded-xl border border-rose-400/40 bg-rose-950/70 px-3.5 py-2.5 text-[11px] font-semibold text-rose-100 sm:mb-5 sm:rounded-2xl sm:px-4 sm:py-3 sm:text-xs">
            {error}
          </div>
        ) : null}

        {!activeTournamentId ? (
          /* Tournaments Lobby Page */
          <div className="space-y-4 sm:space-y-6">
            <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-xl border border-[#efc24e]/25 bg-gradient-to-r from-[#2c1309]/80 via-[#1b0c07]/80 to-[#2c1309]/80 p-3.5 sm:rounded-2xl sm:p-5">
              <div>
                <h2 className="text-xs font-extrabold text-[#ffe6a4] sm:text-lg">
                  How 3-Round Tournaments Work
                </h2>
                <p className="mt-1 max-w-2xl text-[11px] leading-relaxed text-white/75 sm:text-xs">
                  Win your Round 1 table (5 players/table) to advance to the scheduled Round 2 → win your
                  Round 2 table to reach the Final Table → win the Final Table to claim the separate
                  Tournament Winning Prize!
                </p>
              </div>
              <button
                type="button"
                onClick={() => void loadTournamentList()}
                className="shrink-0 rounded-lg border border-[#efc24e]/40 bg-[#efc24e]/15 px-3 py-1.5 text-[11px] font-extrabold text-[#ffd973] hover:bg-[#efc24e]/25 sm:rounded-xl sm:px-4 sm:py-2 sm:text-xs"
              >
                Refresh List
              </button>
            </div>

            {loadingList ? (
              <div className="rounded-xl border border-white/10 bg-white/5 py-12 text-center text-xs text-white/60 sm:rounded-2xl sm:py-16 sm:text-sm">
                Loading tournaments…
              </div>
            ) : tournaments.length === 0 ? (
              <div className="rounded-xl border border-white/10 bg-white/5 px-4 py-12 text-center sm:rounded-2xl sm:py-16">
                <p className="text-sm font-bold text-[#ffe6a4] sm:text-lg">No tournaments available right now</p>
                <p className="mt-1 text-[11px] text-white/60 sm:mt-1.5 sm:text-xs">
                  Check back soon — new scheduled 3-round tournaments appear here automatically.
                </p>
              </div>
            ) : (
              <div className="grid gap-3.5 sm:gap-5 md:grid-cols-2 lg:grid-cols-3">
                {tournaments.map((item) => {
                  const isRegistered = Boolean(storedSessions[item.id]);
                  const isFull = item.registeredCount >= item.maxPlayers;
                  const canRegister = item.status === "registration_open" && !isFull && !isRegistered;
                  return (
                    <div
                      key={item.id}
                      className="flex flex-col justify-between rounded-xl border border-[#efc24e]/25 bg-gradient-to-br from-white/[0.07] to-white/[0.02] p-3.5 shadow-[0_14px_40px_rgba(0,0,0,0.35)] sm:rounded-2xl sm:p-5"
                    >
                      <div>
                        <div className="flex items-start justify-between gap-2">
                          <div className="min-w-0">
                            <span className="inline-block rounded bg-[#efc24e]/15 px-1.5 py-0.5 text-[9px] font-bold uppercase tracking-wider text-[#ffd973] sm:rounded-md sm:px-2 sm:text-[10px]">
                              {item.variantId}
                            </span>
                            <h3 className="mt-1 text-sm font-extrabold text-white sm:mt-1.5 sm:text-base">
                              {item.name}
                            </h3>
                          </div>
                          <span className="shrink-0 rounded-full border border-emerald-400/35 bg-emerald-500/15 px-2 py-0.5 text-[9px] font-bold uppercase text-emerald-200 sm:px-2.5 sm:text-[10px]">
                            {formatStatusLabel(item.status)}
                          </span>
                        </div>

                        <div className="mt-3 grid grid-cols-3 gap-1.5 rounded-xl bg-black/35 p-2.5 text-[11px] sm:mt-4 sm:gap-2 sm:p-3 sm:text-xs">
                          <div>
                            <p className="text-[9px] uppercase text-white/50 sm:text-[10px]">Entry Fee</p>
                            <p className="mt-0.5 font-bold text-white">
                              {formatCurrencyAmount(item.entryFee, currency, lang)}
                            </p>
                          </div>
                          <div>
                            <p className="text-[9px] uppercase text-white/50 sm:text-[10px]">Prize</p>
                            <p className="mt-0.5 font-extrabold text-[#ffd973]">
                              {formatCurrencyAmount(item.prizePool, currency, lang)}
                            </p>
                          </div>
                          <div>
                            <p className="text-[9px] uppercase text-white/50 sm:text-[10px]">Players</p>
                            <p className="mt-0.5 font-bold text-white">
                              {item.registeredCount}/{item.maxPlayers}
                            </p>
                          </div>
                        </div>

                        <div className="mt-2.5 grid grid-cols-3 gap-1.5 text-[10px] text-white/75 sm:mt-3 sm:text-[11px]">
                          <div className="rounded-lg bg-white/5 px-2 py-1 sm:py-1.5">
                            <span className="block text-[8px] uppercase text-white/45 sm:text-[9px]">Round 1</span>
                            {formatScheduleTime(item.round1StartAt)}
                          </div>
                          <div className="rounded-lg bg-white/5 px-2 py-1 sm:py-1.5">
                            <span className="block text-[8px] uppercase text-white/45 sm:text-[9px]">Round 2</span>
                            {formatScheduleTime(item.round2StartAt)}
                          </div>
                          <div className="rounded-lg bg-white/5 px-2 py-1 sm:py-1.5">
                            <span className="block text-[8px] uppercase text-white/45 sm:text-[9px]">Final</span>
                            {formatScheduleTime(item.finalStartAt)}
                          </div>
                        </div>
                      </div>

                      <div className="mt-3.5 flex items-center gap-2 sm:mt-5">
                        {isRegistered ? (
                          <button
                            type="button"
                            onClick={() => {
                              setActiveTournamentId(item.id);
                              setActiveTab("overview");
                            }}
                            className="flex-1 rounded-lg bg-gradient-to-b from-[#ffd973] to-[#c98e1f] px-3 py-2 text-[11px] font-extrabold text-[#2a1300] shadow hover:brightness-105 sm:rounded-xl sm:px-3.5 sm:py-2.5 sm:text-xs"
                          >
                            Enter Tournament
                          </button>
                        ) : canRegister ? (
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => void handleRegister(item.id)}
                            className="flex-1 rounded-lg bg-gradient-to-b from-[#ffd973] to-[#c98e1f] px-3 py-2 text-[11px] font-extrabold text-[#2a1300] shadow hover:brightness-105 disabled:opacity-50 sm:rounded-xl sm:px-3.5 sm:py-2.5 sm:text-xs"
                          >
                            {busy ? "Registering…" : `Register (${formatCurrencyAmount(item.entryFee, currency, lang)})`}
                          </button>
                        ) : (
                          <button
                            type="button"
                            onClick={() => {
                              setActiveTournamentId(item.id);
                              setActiveTab("overview");
                            }}
                            className="flex-1 rounded-lg border border-white/15 bg-white/10 px-3 py-2 text-[11px] font-bold text-white hover:bg-white/15 sm:rounded-xl sm:px-3.5 sm:py-2.5 sm:text-xs"
                          >
                            View Bracket
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={() => {
                            setActiveTournamentId(item.id);
                            setActiveTab("leaderboard");
                          }}
                          className="rounded-lg border border-[#efc24e]/35 bg-[#efc24e]/10 px-3 py-2 text-[11px] font-bold text-[#ffd973] hover:bg-[#efc24e]/20 sm:rounded-xl sm:px-3.5 sm:py-2.5 sm:text-xs"
                        >
                          Leaderboard
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        ) : (
          /* Single Tournament Detail Page (Bracket + Leaderboard + Live Table Trigger) */
          <div className="space-y-4 sm:space-y-6">
            <div className="rounded-xl border border-[#efc24e]/30 bg-gradient-to-r from-[#2c1509] via-[#1f1008] to-[#2c1509] p-3.5 sm:rounded-2xl sm:p-5">
              <div className="flex flex-wrap items-center justify-between gap-3 sm:gap-4">
                <div>
                  <p className="text-[10px] font-bold uppercase tracking-wider text-[#efc24e] sm:text-[11px]">
                    {formatStatusLabel(detail?.status)} · Winning Prize{" "}
                    {formatCurrencyAmount(detail?.prizePool || 0, currency, lang)}
                  </p>
                  {sessionState ? (
                    <p className="mt-1 text-xs font-bold text-white sm:text-base">
                      {sessionState.playerStatus === "champion"
                        ? `🏆 Congratulations! You won the tournament & ${formatCurrencyAmount(sessionState.prizeWon || detail?.prizePool || 0, currency, lang)}!`
                        : sessionState.playerStatus === "playing"
                          ? "Your tournament table is LIVE! Join your seat now."
                          : sessionState.playerStatus === "qualified"
                            ? "You won your table and qualified for the next round!"
                            : sessionState.playerStatus === "eliminated"
                              ? "You were eliminated from this tournament. View your ranking on the Leaderboard."
                              : "You are registered. Waiting for Round 1 to begin."}
                    </p>
                  ) : (
                    <p className="mt-1 text-xs font-semibold text-white/80 sm:text-sm">
                      Viewing tournament bracket &amp; live leaderboard.
                    </p>
                  )}
                </div>

                <div className="flex flex-wrap items-center gap-2 sm:gap-2.5">
                  {nextCountdown ? (
                    <div className="rounded-lg border border-[#efc24e]/40 bg-black/45 px-2.5 py-1.5 text-center sm:rounded-xl sm:px-4 sm:py-2">
                      <span className="block text-[8px] font-bold uppercase tracking-wider text-[#efc24e] sm:text-[9px]">
                        Next Round In
                      </span>
                      <span className="text-xs font-extrabold tabular-nums text-white sm:text-base">{nextCountdown}</span>
                    </div>
                  ) : null}

                  {sessionState?.playerRank ? (
                    <div className="rounded-lg border border-emerald-400/35 bg-emerald-950/50 px-2.5 py-1.5 text-center sm:rounded-xl sm:px-4 sm:py-2">
                      <span className="block text-[8px] font-bold uppercase tracking-wider text-emerald-300 sm:text-[9px]">
                        Your Rank
                      </span>
                      <span className="text-xs font-extrabold tabular-nums text-white sm:text-base">
                        #{sessionState.playerRank}
                      </span>
                    </div>
                  ) : null}

                  {isPlayingLiveTable ? (
                    <button
                      type="button"
                      onClick={() => setActiveTab("table")}
                      className="rounded-lg bg-gradient-to-b from-[#ffd973] to-[#c98e1f] px-3 py-2 text-[11px] font-extrabold text-[#2a1300] shadow sm:rounded-xl sm:px-4 sm:py-2.5 sm:text-xs"
                    >
                      Play Live Table
                    </button>
                  ) : null}

                  {!sessionState && detail?.status === "registration_open" && detail.registeredCount < detail.maxPlayers ? (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => void handleRegister(activeTournamentId)}
                      className="rounded-lg bg-gradient-to-b from-[#ffd973] to-[#c98e1f] px-3 py-2 text-[11px] font-extrabold text-[#2a1300] shadow disabled:opacity-50 sm:rounded-xl sm:px-4 sm:py-2.5 sm:text-xs"
                    >
                      {busy ? "Registering…" : `Register (${formatCurrencyAmount(detail.entryFee, currency, lang)})`}
                    </button>
                  ) : null}

                  {sessionState && detail?.status === "registration_open" ? (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => void handleUnregister()}
                      className="rounded-lg border border-rose-400/40 bg-rose-500/15 px-3 py-1.5 text-[11px] font-bold text-rose-200 hover:bg-rose-500/25 sm:rounded-xl sm:px-3.5 sm:py-2 sm:text-xs"
                    >
                      Unregister
                    </button>
                  ) : null}
                </div>
              </div>
            </div>

            {/* Tabs */}
            <div className="flex flex-wrap gap-1.5 border-b border-white/10 pb-2.5 sm:gap-2 sm:pb-3">
              {[
                { id: "overview", label: "3-Round Bracket" },
                { id: "leaderboard", label: `Leaderboard (${leaderboard.length})` },
                ...(isPlayingLiveTable ? [{ id: "table", label: "Live Table" }] : []),
              ].map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setActiveTab(tab.id)}
                  className={`rounded-lg px-3 py-1.5 text-[11px] font-extrabold transition sm:rounded-xl sm:px-4 sm:py-2 sm:text-xs ${
                    activeTab === tab.id
                      ? "bg-gradient-to-b from-[#ffd973] to-[#c98e1f] text-[#2a1300]"
                      : "border border-white/15 bg-white/5 text-white/80 hover:bg-white/10"
                  }`}
                >
                  {tab.label}
                </button>
              ))}
            </div>

            {activeTab === "leaderboard" ? (
              <div className="overflow-x-auto rounded-xl border border-white/10 bg-black/35 sm:rounded-2xl">
                <table className="w-full text-left text-[11px] sm:text-sm">
                  <thead>
                    <tr className="border-b border-white/10 text-[9px] font-bold uppercase tracking-wider text-[#efc24e] sm:text-[10px]">
                      <th className="px-2.5 py-2.5 sm:px-4 sm:py-3.5">Rank</th>
                      <th className="px-2.5 py-2.5 sm:px-4 sm:py-3.5">Player</th>
                      <th className="px-2.5 py-2.5 sm:px-4 sm:py-3.5">Status</th>
                      <th className="px-2.5 py-2.5 sm:px-4 sm:py-3.5">Round</th>
                      <th className="px-2.5 py-2.5 text-right sm:px-4 sm:py-3.5">Wins</th>
                      <th className="px-2.5 py-2.5 text-right sm:px-4 sm:py-3.5">Pot Won</th>
                      <th className="px-2.5 py-2.5 text-right sm:px-4 sm:py-3.5">Prize</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-white/10">
                    {leaderboard.length === 0 ? (
                      <tr>
                        <td colSpan={7} className="px-3 py-8 text-center text-white/55 sm:px-4 sm:py-10">
                          No players registered yet.
                        </td>
                      </tr>
                    ) : (
                      leaderboard.map((row) => {
                        const isMe = row.isViewer || (sessionState?.playerId && row.playerId === sessionState.playerId);
                        return (
                          <tr
                            key={row.playerId}
                            className={
                              isMe
                                ? "bg-[#efc24e]/15"
                                : row.rank === 1 && row.status === "champion"
                                  ? "bg-emerald-500/10"
                                  : ""
                            }
                          >
                            <td className="px-2.5 py-2 font-extrabold text-[#ffd973] sm:px-4 sm:py-3">#{row.rank}</td>
                            <td className="px-2.5 py-2 font-bold text-white sm:px-4 sm:py-3">
                              {row.name}{" "}
                              {isMe ? (
                                <span className="ml-1 rounded bg-[#efc24e] px-1 py-0.5 text-[8px] font-black text-[#2a1300] sm:ml-1.5 sm:px-1.5 sm:text-[9px]">
                                  YOU
                                </span>
                              ) : null}
                            </td>
                            <td className="px-2.5 py-2 capitalize text-white/80 sm:px-4 sm:py-3">{row.status}</td>
                            <td className="px-2.5 py-2 text-white/80 sm:px-4 sm:py-3">
                              {row.highestRoundReached === 3
                                ? "Final"
                                : row.highestRoundReached > 0
                                  ? `R${row.highestRoundReached}`
                                  : "Reg."}
                            </td>
                            <td className="px-2.5 py-2 text-right tabular-nums text-white/85 sm:px-4 sm:py-3">{row.tablesWon}</td>
                            <td className="px-2.5 py-2 text-right tabular-nums text-white/85 sm:px-4 sm:py-3">
                              {formatCurrencyAmount(row.totalPotWon, currency, lang)}
                            </td>
                            <td className="px-2.5 py-2 text-right font-extrabold tabular-nums text-[#ffd973] sm:px-4 sm:py-3">
                              {row.prizeWon > 0 ? formatCurrencyAmount(row.prizeWon, currency, lang) : "—"}
                            </td>
                          </tr>
                        );
                      })
                    )}
                  </tbody>
                </table>
              </div>
            ) : (
              <div className="space-y-4 sm:space-y-5">
                <div className="grid gap-3 sm:grid-cols-3 sm:gap-4">
                  {[
                    { num: 1, title: "Round 1", time: detail?.round1StartAt },
                    { num: 2, title: "Round 2", time: detail?.round2StartAt },
                    { num: 3, title: "Final Round", time: detail?.finalStartAt },
                  ].map((s) => {
                    const stageData = (detail?.stages || []).find((st) => st.stageNumber === s.num);
                    return (
                      <div
                        key={s.num}
                        className={`rounded-xl border p-3 sm:rounded-2xl sm:p-4 ${
                          detail?.currentStage === s.num
                            ? "border-[#efc24e] bg-[#efc24e]/10"
                            : "border-white/10 bg-white/5"
                        }`}
                      >
                        <p className="text-[9px] font-bold uppercase tracking-wider text-[#efc24e] sm:text-[10px]">
                          Stage {s.num}
                        </p>
                        <h4 className="mt-0.5 text-xs font-extrabold text-white sm:text-base">{s.title}</h4>
                        <p className="mt-0.5 text-[11px] text-white/65 sm:mt-1 sm:text-xs">{formatScheduleTime(s.time)}</p>
                        <p className="mt-1.5 text-[11px] font-bold text-emerald-300 sm:mt-2 sm:text-xs">
                          {stageData
                            ? `${stageData.tables?.length || 0} table(s) · ${stageData.winnerCount} winner(s)`
                            : "Scheduled"}
                        </p>
                      </div>
                    );
                  })}
                </div>

                {(detail?.stages || []).map((stage) => (
                  <div key={stage.stageNumber} className="rounded-xl border border-white/10 bg-black/30 p-3.5 sm:rounded-2xl sm:p-5">
                    <div className="flex items-center justify-between">
                      <h4 className="text-xs font-extrabold text-[#ffd973] sm:text-sm">
                        {stage.name} ({stage.tables?.length || 0} tables)
                      </h4>
                      <span className="text-[11px] text-white/60 sm:text-xs">
                        {stage.winnerCount}/{stage.tables?.length || 0} completed
                      </span>
                    </div>
                    <div className="mt-2.5 grid gap-2.5 sm:mt-3 sm:grid-cols-2 sm:gap-3 lg:grid-cols-3">
                      {(stage.tables || []).map((table) => (
                        <div
                          key={table.tableId}
                          className="rounded-lg border border-white/10 bg-white/[0.04] p-2.5 text-[11px] sm:rounded-xl sm:p-3 sm:text-xs"
                        >
                          <div className="flex items-center justify-between">
                            <span className="font-bold text-white">Table #{table.tableNumber}</span>
                            <span
                              className={`rounded-full px-2 py-0.5 text-[9px] font-bold uppercase sm:text-[10px] ${
                                table.status === "completed"
                                  ? "bg-emerald-500/20 text-emerald-200"
                                  : "bg-amber-500/20 text-amber-200"
                              }`}
                            >
                              {table.status}
                            </span>
                          </div>
                          <div className="mt-1.5 flex flex-wrap gap-1 sm:mt-2">
                            {(table.players || []).map((p) => (
                              <span
                                key={p.id}
                                className={`rounded px-1.5 py-0.5 text-[10px] sm:px-2 sm:text-[11px] ${
                                  p.isWinner
                                    ? "bg-[#efc24e] font-extrabold text-[#2a1300]"
                                    : "bg-white/10 text-white/80"
                                }`}
                              >
                                {p.name} {p.isWinner ? "★" : ""}
                              </span>
                            ))}
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </div>
    </main>
  );
}

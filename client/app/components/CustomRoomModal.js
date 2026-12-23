"use client";

import { useState } from "react";
import Image from "next/image";
import { VARIANT_OPTIONS } from "../lib/variants";
import { formatCurrencyAmount } from "../lib/platformLaunch";

function CustomRoomModalDialog({
  onClose,
  onCreateRoom,
  onJoinRoom,
  onStartGame,
  onLeaveRoom,
  roomState = null,
  roomCode = "",
  isHost = false,
  globalBootAmount = null,
  bootPotTiers = [],
  currency = "INR",
  lang = "en",
  initialRoomCode = "",
  initialMode = "create",
  busy = false,
  error = "",
}) {
  const normalizedTiers = Array.isArray(bootPotTiers) && bootPotTiers.length > 0
    ? bootPotTiers
    : [
        { bootAmount: 5, maxPotAmount: 500 },
        { bootAmount: 10, maxPotAmount: 1000 },
        { bootAmount: 25, maxPotAmount: 2500 },
        { bootAmount: 50, maxPotAmount: 5000 },
        { bootAmount: 100, maxPotAmount: 10000 },
      ];
  const defaultBoot =
    normalizedTiers.find((tier) => tier.bootAmount === globalBootAmount)?.bootAmount ??
    normalizedTiers[normalizedTiers.length - 1].bootAmount;
  const [mode, setMode] = useState(initialMode); // "create" | "join"
  const [inputRoomCode, setInputRoomCode] = useState(() => initialRoomCode || "");
  const [variant, setVariant] = useState("classic");
  const [selectedBootAmount, setSelectedBootAmount] = useState(() => defaultBoot);
  const [localError, setLocalError] = useState("");
  const [copied, setCopied] = useState(false);

  const activeError = error || localError;
  const activeRoomCode = (roomCode || roomState?.roomCode || "").toUpperCase();
  const isInLobby = Boolean(
    activeRoomCode &&
    roomState &&
    (!roomState.round ||
      roomState.status === "lobby" ||
      roomState.status === "between_rounds" ||
      roomState.round?.status === "complete")
  );
  const lastRoundResult = roomState?.round?.status === "complete" ? roomState.round.result : null;
  const lastRoundWinAmount =
    typeof roomState?.round?.potAmount === "number" && roomState.round.potAmount > 0
      ? roomState.round.potAmount
      : typeof lastRoundResult?.payout === "number"
        ? lastRoundResult.payout
        : 0;

  const players = roomState?.players || [];
  const variantObj = typeof roomState?.config?.variant === "object"
    ? roomState.config.variant
    : VARIANT_OPTIONS.find((v) => v.id === (roomState?.config?.variant || variant));
  const variantLabel = variantObj?.label || (typeof roomState?.config?.variant === "string" ? roomState.config.variant : "Classic");
  const tableBootAmount = roomState?.config?.bootAmount ?? globalBootAmount ?? 100;
  const canStartGame = isHost && players.length >= 2;

  async function handleCopy() {
    if (!activeRoomCode) return;
    try {
      if (navigator?.clipboard?.writeText) {
        await navigator.clipboard.writeText(activeRoomCode);
      } else {
        const input = document.createElement("input");
        input.value = activeRoomCode;
        document.body.appendChild(input);
        input.select();
        document.execCommand("copy");
        document.body.removeChild(input);
      }
      setCopied(true);
      window.setTimeout(() => setCopied(false), 2000);
    } catch {}
  }

  const resolvedSelectedBoot =
    normalizedTiers.find((tier) => tier.bootAmount === selectedBootAmount)?.bootAmount ?? defaultBoot;

  async function handleCreateSubmit(e) {
    e.preventDefault();
    setLocalError("");
    try {
      await onCreateRoom({ variant, bootAmount: resolvedSelectedBoot });
    } catch (err) {
      setLocalError(err?.message || "Failed to create custom room.");
    }
  }

  async function handleJoinSubmit(e) {
    e.preventDefault();
    setLocalError("");
    const trimmedCode = inputRoomCode.trim().toUpperCase().replace(/[^A-Z0-9]/g, "");

    if (!trimmedCode) {
      setLocalError("Please enter a 6-character room code.");
      return;
    }

    try {
      await onJoinRoom({ roomCode: trimmedCode });
    } catch (err) {
      setLocalError(err?.message || "Failed to join custom room.");
    }
  }

  return (
    <div
      className="fixed inset-0 z-[80] flex items-end justify-center overflow-y-auto bg-[radial-gradient(circle_at_top,rgba(255,186,83,0.14),transparent_26%),rgba(20,3,8,0.82)] p-3 backdrop-blur-[10px] md:items-center md:p-[clamp(16px,3vw,32px)]"
      role="presentation"
    >
      <div
        className="relative m-auto max-h-[calc(100dvh-24px)] w-full overflow-y-auto rounded-t-[26px] rounded-b-[18px] border-[3px] border-[rgba(242,199,92,0.92)] bg-[radial-gradient(circle_at_top_right,rgba(255,210,112,0.12),transparent_28%),linear-gradient(180deg,rgba(118,10,18,0.96),rgba(49,6,11,0.98))] p-[clamp(22px,3vw,30px)] shadow-[inset_0_1px_0_rgba(255,255,255,0.16),0_30px_64px_rgba(0,0,0,0.44)] md:max-h-[min(760px,calc(100dvh-32px))] md:max-w-[560px] md:rounded-[28px]"
        role="dialog"
        aria-modal="true"
        aria-label={isInLobby ? "Custom Room Lobby" : mode === "create" ? "Create Custom Room" : "Join Custom Room"}
      >
        <button
          className="absolute right-[14px] top-[14px] flex h-[42px] w-[42px] cursor-pointer items-center justify-center rounded-full border-2 border-[rgba(255,231,176,0.28)] bg-white/8 text-[26px] leading-none text-white transition hover:bg-white/15 disabled:opacity-50"
          type="button"
          onClick={isInLobby && typeof onLeaveRoom === "function" ? onLeaveRoom : onClose}
          disabled={busy}
          aria-label="Close dialog"
        >
          ×
        </button>

        {isInLobby ? (
          /* ========================================================== */
          /*                    ROOM LOBBY VIEW                         */
          /* ========================================================== */
          <div className="flex flex-col gap-4">
            <div className="mb-2 flex flex-col gap-1.5 pr-[42px]">
              <div className="flex items-center gap-2">
                <p className="m-0 text-xs font-semibold uppercase tracking-[0.16em] text-[#ffd66d] md:font-extrabold">Custom Room Lobby</p>
                <span className="rounded-full bg-[#33d552]/20 px-2 py-0.5 text-[10px] font-semibold sm:font-extrabold uppercase tracking-wider text-[#96f2a5]">
                  No Bots
                </span>
              </div>
              <h2 className="m-0 text-[26px] font-semibold leading-[0.95] text-white md:text-[clamp(28px,3.2vw,40px)] md:font-bold">{roomState?.roomName || "Custom Room"}</h2>
              <span className="text-[15px] text-[rgba(255,244,221,0.84)]">
                Share this room code with friends. The game will start when the host clicks Start Game.
              </span>
            </div>

            {lastRoundResult ? (
              <div className="rounded-xl border border-[#65f27c]/35 bg-[#33d552]/12 px-3.5 py-2.5 text-center text-xs font-medium sm:font-bold text-[#c7ffd0]">
                🏆 Last Round: <strong className="font-semibold sm:font-black text-white">{lastRoundResult.winnerName || "Winner"}</strong> won
                {lastRoundWinAmount > 0 ? ` ${formatCurrencyAmount(lastRoundWinAmount, currency, lang)}` : ""}
                {lastRoundResult.winningHand ? ` with ${lastRoundResult.winningHand}` : ""}.
              </div>
            ) : null}

            {/* Room Code Card */}
            <div className="rounded-2xl border-2 border-[#efc24e]/70 bg-gradient-to-b from-[#3a080e] to-[#1e0407] p-4 text-center shadow-[0_12px_28px_rgba(0,0,0,0.38)]">
              <span className="block text-[11px] font-semibold sm:font-extrabold uppercase tracking-[0.2em] text-[#ffd778]">
                Room Code
              </span>
              <div className="my-2.5 flex items-center justify-center gap-3">
                <span className="font-mono text-3xl sm:text-4xl font-bold sm:font-black tracking-[0.28em] text-white select-all">
                  {activeRoomCode}
                </span>
                <button
                  type="button"
                  onClick={handleCopy}
                  className="rounded-xl border border-[#ffe46d]/40 bg-gradient-to-b from-[#ffd973] to-[#c98e1f] px-3.5 py-2 text-xs font-semibold sm:font-black text-[#2e1304] shadow-md transition hover:scale-105 active:scale-95"
                >
                  {copied ? "Copied!" : "Copy Code"}
                </button>
              </div>
              <div className="flex items-center justify-center gap-4 text-xs font-medium sm:font-semibold text-white/70">
                <span>
                  Variant: <strong className="font-semibold sm:font-bold text-[#ffe6a0]">{variantLabel}</strong>
                </span>
                <span>•</span>
                <span>
                  Boot: <strong className="font-semibold sm:font-bold text-[#ffe46d]">{formatCurrencyAmount(tableBootAmount, currency, lang)}</strong>
                </span>
              </div>
            </div>

            {/* Players in Lobby */}
            <div>
              <div className="mb-2.5 flex items-center justify-between">
                <span className="text-xs font-semibold sm:font-black uppercase tracking-wider text-[#ffe7a2]">
                  Players in Lobby ({players.length}/6)
                </span>
                {players.length < 2 ? (
                  <span className="text-[11px] font-medium sm:font-bold text-[#ffbe76]">
                    Waiting for at least 1 more player...
                  </span>
                ) : (
                  <span className="text-[11px] font-medium sm:font-bold text-[#96f2a5]">
                    ✓ Ready to start
                  </span>
                )}
              </div>

              <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                {players.map((p, idx) => (
                  <div
                    key={p.id || idx}
                    className="flex items-center gap-2.5 rounded-xl border border-[#ffe46d]/25 bg-black/40 p-2.5 shadow-sm"
                  >
                    <div className="relative flex h-10 w-10 shrink-0 items-center justify-center rounded-full border border-[#ffe46d]/40 bg-gradient-to-br from-[#ffd973]/25 to-black/70 text-lg">
                      {p.avatar ? (
                        <Image
                          src={p.avatar === "you" ? "/newAssets/avatars/avatar2.webp" : "/newAssets/avatars/avatar1.webp"}
                          alt=""
                          width={32}
                          height={32}
                          className="rounded-full object-cover"
                        />
                      ) : (
                        <span>{p.isHost ? "👑" : "👤"}</span>
                      )}
                    </div>
                    <div className="min-w-0 flex-1">
                      <strong className="block truncate text-xs font-semibold sm:font-black text-white">
                        {p.name || (p.isHost ? "Host" : "Player")}
                      </strong>
                      <span className="block truncate text-[10px] font-medium sm:font-bold text-[#ffe7a2]/75">
                        {p.isHost ? "👑 Host" : p.isViewer ? "You" : "Connected"}
                      </span>
                    </div>
                  </div>
                ))}

                {/* Empty waiting slots */}
                {Array.from({ length: Math.max(0, Math.min(6 - players.length, 6 - players.length)) }).map((_, i) => (
                  <div
                    key={`empty-${i}`}
                    className="flex items-center gap-2 rounded-xl border border-dashed border-white/15 bg-white/[0.02] p-2.5 text-white/40"
                  >
                    <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full border border-dashed border-white/20 text-xs">
                      ⌛
                    </div>
                    <span className="text-[11px] font-normal sm:font-medium italic">Waiting for friend...</span>
                  </div>
                ))}
              </div>
            </div>

            {activeError ? (
              <div className="min-h-[22px] text-center text-sm font-bold text-[#ff9e8d]" role="alert">
                {activeError}
              </div>
            ) : null}

            {/* Lobby Action Controls */}
            <div className="flex flex-col gap-2 pt-1">
              {isHost ? (
                <button
                  type="button"
                  onClick={onStartGame}
                  disabled={busy || !canStartGame}
                  className={[
                    "min-h-[54px] w-full rounded-2xl border-2 text-base font-semibold sm:font-black shadow-lg transition",
                    canStartGame
                      ? "border-[#65f27c] bg-gradient-to-b from-[#33d552] to-[#168122] text-white hover:scale-[1.01] active:scale-[0.99] cursor-pointer"
                      : "border-white/10 bg-white/10 text-white/40 cursor-not-allowed",
                  ].join(" ")}
                >
                  {busy ? "Starting Round..." : canStartGame ? "Start Game" : "Waiting for Players (Min 2)"}
                </button>
              ) : (
                <div className="rounded-xl border border-[#ffe46d]/20 bg-black/35 p-3 text-center text-xs font-medium sm:font-semibold text-white/80">
                  Waiting for the host to start the game...
                </div>
              )}

              <button
                type="button"
                onClick={typeof onLeaveRoom === "function" ? onLeaveRoom : onClose}
                disabled={busy}
                className="min-h-[42px] w-full rounded-xl border border-white/15 bg-white/5 text-xs font-medium sm:font-bold text-white/70 hover:bg-white/10 transition"
              >
                Leave Lobby
              </button>
            </div>
          </div>
        ) : (
          /* ========================================================== */
          /*               CREATE / JOIN FORM TABS                      */
          /* ========================================================== */
          <div>
            <div className="mb-[22px] flex flex-col gap-1.5 pr-[42px]">
              <p className="m-0 text-xs font-semibold uppercase tracking-[0.16em] text-[#ffd66d] md:font-extrabold">Custom Room</p>
              <h2 className="m-0 text-[26px] font-semibold leading-[0.95] text-white md:text-[clamp(28px,3.2vw,40px)] md:font-bold">{mode === "create" ? "Create Room" : "Join with Code"}</h2>
              <span className="text-[15px] text-[rgba(255,244,221,0.84)]">
                Play privately with friends. No bots, strict room code access only.
              </span>
            </div>

            <div className="mb-[18px] grid grid-cols-1 gap-2.5 md:grid-cols-2" role="tablist" aria-label="Room mode">
              <button
                type="button"
                role="tab"
                aria-selected={mode === "create"}
                className={[
                  "min-h-[52px] cursor-pointer rounded-[18px] border-2 text-[15px] font-bold transition",
                  mode === "create"
                    ? "border-[rgba(243,198,86,0.94)] bg-[linear-gradient(180deg,rgba(243,196,85,0.28),rgba(162,87,18,0.22))] text-white"
                    : "border-[rgba(255,232,175,0.18)] bg-white/[0.06] text-[rgba(255,245,227,0.88)] hover:bg-white/10",
                ].join(" ")}
                onClick={() => {
                  setMode("create");
                  setLocalError("");
                }}
                disabled={busy}
              >
                Create Room
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={mode === "join"}
                className={[
                  "min-h-[52px] cursor-pointer rounded-[18px] border-2 text-[15px] font-bold transition",
                  mode === "join"
                    ? "border-[rgba(243,198,86,0.94)] bg-[linear-gradient(180deg,rgba(243,196,85,0.28),rgba(162,87,18,0.22))] text-white"
                    : "border-[rgba(255,232,175,0.18)] bg-white/[0.06] text-[rgba(255,245,227,0.88)] hover:bg-white/10",
                ].join(" ")}
                onClick={() => {
                  setMode("join");
                  setLocalError("");
                }}
                disabled={busy}
              >
                Join Room
              </button>
            </div>

            {mode === "create" ? (
              <form className="flex flex-col gap-3.5" onSubmit={handleCreateSubmit}>
                <div className="flex flex-col gap-2">
                  <span className="text-sm font-bold text-[#ffe7a2]">Game Variant</span>
                  <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                    {VARIANT_OPTIONS.map((opt) => {
                      const isSelected = variant === opt.id;
                      return (
                        <button
                          key={opt.id}
                          type="button"
                          onClick={() => setVariant(opt.id)}
                          disabled={busy}
                          className={[
                            "flex cursor-pointer flex-col items-start rounded-[14px] border px-3 py-2 text-left transition",
                            isSelected
                              ? "border-[#ffd778] bg-[linear-gradient(180deg,rgba(162,87,18,0.4),rgba(70,25,12,0.6))] shadow-[0_4px_12px_rgba(0,0,0,0.3)] text-white"
                              : "border-white/10 bg-black/25 text-white/70 hover:border-white/30",
                          ].join(" ")}
                        >
                          <strong className="text-xs font-semibold sm:font-black uppercase tracking-wider text-[#ffe7a2]">
                            {opt.label}
                          </strong>
                          <span className="mt-0.5 line-clamp-1 text-[11px] font-normal text-white/60">
                            {opt.summary}
                          </span>
                        </button>
                      );
                    })}
                  </div>
                </div>

                <div className="flex flex-col gap-2">
                  <span className="text-sm font-bold text-[#ffe7a2]">Table Stakes (Boot / Max Pot)</span>
                  <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                    {normalizedTiers.map((tier) => {
                      const isSelected = resolvedSelectedBoot === tier.bootAmount;
                      return (
                        <button
                          key={`${tier.bootAmount}-${tier.maxPotAmount}`}
                          type="button"
                          onClick={() => setSelectedBootAmount(tier.bootAmount)}
                          disabled={busy}
                          className={[
                            "flex cursor-pointer flex-col items-start rounded-[14px] border px-3 py-2 text-left transition",
                            isSelected
                              ? "border-[#ffd778] bg-[linear-gradient(180deg,rgba(162,87,18,0.45),rgba(70,25,12,0.68))] shadow-[0_4px_12px_rgba(0,0,0,0.3)] text-white"
                              : "border-white/10 bg-black/25 text-white/70 hover:border-white/30",
                          ].join(" ")}
                        >
                          <strong className="font-mono text-xs font-black text-[#ffe46d]">
                            Boot {formatCurrencyAmount(tier.bootAmount, currency, lang)}
                          </strong>
                          <span className="mt-0.5 text-[11px] font-medium text-white/62">
                            Pot {formatCurrencyAmount(tier.maxPotAmount, currency, lang)}
                          </span>
                        </button>
                      );
                    })}
                  </div>
                </div>

                <div className="rounded-[14px] border border-white/10 bg-black/25 p-3 text-xs text-white/70">
                  <strong className="block font-semibold sm:font-bold text-[#ffe7a2]">Private & Protected</strong>
                  Only friends who enter your room code can join. Throughout all rounds, no bots are ever added.
                </div>

                {activeError ? (
                  <div className="min-h-[22px] text-sm font-bold text-[#ff9e8d]" role="alert">
                    {activeError}
                  </div>
                ) : null}

                <button
                  type="submit"
                  className="min-h-[58px] cursor-pointer rounded-[18px] border-[3px] border-[rgba(255,239,199,0.16)] bg-[linear-gradient(180deg,#efbb50,#9f621a)] text-[17px] font-extrabold text-[#2e1304] shadow-[inset_0_1px_0_rgba(255,255,255,0.34),0_18px_24px_rgba(0,0,0,0.24)] transition hover:brightness-105 active:translate-y-[1px] disabled:cursor-not-allowed disabled:opacity-50"
                  disabled={busy}
                >
                  {busy ? "Creating Custom Room..." : "Create Custom Room"}
                </button>
              </form>
            ) : (
              <form className="flex flex-col gap-3.5" onSubmit={handleJoinSubmit}>
                <label className="flex flex-col gap-2">
                  <span className="text-sm font-bold text-[#ffe7a2]">Room Code</span>
                  <input
                    type="text"
                    value={inputRoomCode}
                    onChange={(e) =>
                      setInputRoomCode(
                        e.target.value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 8)
                      )
                    }
                    placeholder="e.g. ABCDEF"
                    className="min-h-[56px] w-full rounded-[16px] border-2 border-[rgba(255,231,171,0.14)] bg-[rgba(27,7,10,0.66)] px-4 text-center font-mono text-2xl font-semibold uppercase tracking-[0.3em] text-white outline-none placeholder:text-[rgba(255,240,214,0.44)] sm:font-black"
                    disabled={busy}
                    autoFocus
                    required
                  />
                </label>

                <div className="rounded-[14px] border border-white/10 bg-black/25 p-3 text-xs text-white/70">
                  <strong className="block font-semibold sm:font-bold text-[#ffe7a2]">Invite-Only Table</strong>
                  Only players who enter this exact room code can join. Bots and random users cannot enter this room.
                </div>

                {activeError ? (
                  <div className="min-h-[22px] text-sm font-bold text-[#ff9e8d]" role="alert">
                    {activeError}
                  </div>
                ) : null}

                <button
                  type="submit"
                  className="min-h-[58px] cursor-pointer rounded-[18px] border-[3px] border-[rgba(255,239,199,0.16)] bg-[linear-gradient(180deg,#efbb50,#9f621a)] text-[17px] font-extrabold text-[#2e1304] shadow-[inset_0_1px_0_rgba(255,255,255,0.34),0_18px_24px_rgba(0,0,0,0.24)] transition hover:brightness-105 active:translate-y-[1px] disabled:cursor-not-allowed disabled:opacity-50"
                  disabled={busy || !inputRoomCode.trim()}
                >
                  {busy ? "Joining Room..." : "Join Custom Room"}
                </button>
              </form>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

export default function CustomRoomModal(props) {
  if (!props.open) {
    return null;
  }
  return <CustomRoomModalDialog {...props} />;
}

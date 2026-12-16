"use client";

import { useEffect, useMemo, useState } from "react";
import Image from "next/image";
import PlayingCard from "./PlayingCard";

const AVATAR_MAP = {
  you: "/newAssets/avatars/avatar1.webp",
  raj: "/newAssets/avatars/avatar2.webp",
  captain: "/newAssets/avatars/avatar3.webp",
  maya: "/newAssets/avatars/avatar4.webp",
  ace: "/newAssets/avatars/avatar5.webp",
};

const FALLBACK_AVATARS = [
  "/newAssets/avatars/avatar1.webp",
  "/newAssets/avatars/avatar2.webp",
  "/newAssets/avatars/avatar3.webp",
  "/newAssets/avatars/avatar4.webp",
  "/newAssets/avatars/avatar5.webp",
  "/newAssets/avatars/avatar6.webp",
];

function cleanPlayerName(name) {
  return String(name || "Player").replace(/\s*[\[(]bot[\])]\s*$/i, "").trim() || "Player";
}

function resolveAvatar(avatar, seatIndex = 0) {
  if (avatar && AVATAR_MAP[avatar]) {
    return AVATAR_MAP[avatar];
  }
  const safeIndex = Number.isInteger(seatIndex) && seatIndex >= 0 ? seatIndex : 0;
  return FALLBACK_AVATARS[safeIndex % FALLBACK_AVATARS.length];
}

function getCardFanRotation(index, total) {
  if (total <= 1) return 0;
  const maxAngle = total >= 4 ? 10 : 8;
  const ratio = index / (total - 1);
  return -maxAngle + ratio * maxAngle * 2;
}

function DuelistCard({
  duelist,
  side,
  cardsRevealed,
  showOutcome,
  isWinner,
  isViewer,
}) {
  const slideAnim =
    side === "left"
      ? "motion-safe:animate-[sideshow-slide-left_340ms_cubic-bezier(0.22,0.86,0.3,1)_both]"
      : "motion-safe:animate-[sideshow-slide-right_340ms_cubic-bezier(0.22,0.86,0.3,1)_both]";

  const panelTone = !showOutcome
    ? "border-[#f5d37a]/22 bg-[linear-gradient(180deg,rgba(255,255,255,0.06),rgba(0,0,0,0.34))]"
    : isWinner
      ? "border-[#ffe182]/85 bg-[radial-gradient(circle_at_50%_18%,rgba(255,216,102,0.26),transparent_68%),linear-gradient(180deg,rgba(98,66,12,0.46),rgba(24,14,5,0.84))] shadow-[0_0_32px_rgba(255,204,72,0.3),inset_0_1px_0_rgba(255,244,196,0.36)] sm:scale-[1.03]"
      : "border-white/10 bg-black/42 opacity-60 saturate-[0.65]";

  const cards = duelist.cards;

  return (
    <div
      className={`relative flex flex-col items-center rounded-[18px] border px-2 pb-3 pt-3.5 text-center transition-all duration-500 sm:rounded-[22px] sm:px-3.5 sm:pb-4 sm:pt-4 ${slideAnim} ${panelTone}`}
    >
      {showOutcome && isWinner ? (
        <div
          className="pointer-events-none absolute -top-3 left-1/2 z-[4] -translate-x-1/2 whitespace-nowrap rounded-full border border-[#fff2b8]/85 bg-[linear-gradient(180deg,#ffea92_0%,#d4961a_100%)] px-2.5 py-0.5 text-[9px] font-black uppercase tracking-[0.16em] text-[#3f2200] shadow-[0_8px_18px_rgba(255,198,64,0.45)] sm:px-3 sm:text-[10px] motion-safe:animate-[sideshow-badge-pop_360ms_cubic-bezier(0.22,0.86,0.3,1)_both]"
        >
          ★ Winner
        </div>
      ) : null}

      {showOutcome && !isWinner ? (
        <div
          className="pointer-events-none absolute -top-3 left-1/2 z-[4] -translate-x-1/2 whitespace-nowrap rounded-full border border-[#ff8b8b]/45 bg-[linear-gradient(180deg,#8f1822_0%,#4b0910_100%)] px-2.5 py-0.5 text-[9px] font-black uppercase tracking-[0.16em] text-[#ffd4d4] shadow-[0_6px_14px_rgba(0,0,0,0.4)] sm:px-3 sm:text-[10px] motion-safe:animate-[sideshow-badge-pop_320ms_cubic-bezier(0.22,0.86,0.3,1)_both]"
        >
          Packed
        </div>
      ) : null}

      <div
        className={`relative h-[54px] w-[54px] rounded-full p-[2.5px] transition-all duration-500 sm:h-[70px] sm:w-[70px] ${
          showOutcome && isWinner
            ? "border-2 border-[#ffe899] bg-[linear-gradient(180deg,#fff0a8_0%,#cc8d14_100%)] shadow-[0_0_24px_rgba(255,214,94,0.68)]"
            : isViewer
              ? "border-2 border-[#39e3d5] bg-[linear-gradient(180deg,#5ff3e6_0%,#0f6f70_100%)] shadow-[0_0_16px_rgba(57,227,213,0.32)]"
              : "border-2 border-[#f2d07e]/75 bg-[linear-gradient(180deg,#efc068_0%,#7d4c12_100%)]"
        }`}
      >
        <div className="relative h-full w-full overflow-hidden rounded-full border border-white/40 bg-black">
          <Image
            src={duelist.avatarSrc}
            alt={`${duelist.name} avatar`}
            fill
            className="object-cover"
            sizes="72px"
          />
        </div>
      </div>

      <div className="mt-2 flex max-w-full items-center justify-center gap-1">
        <strong className="truncate text-[12px] font-black tracking-[0.02em] text-[#fff6df] sm:text-[15px]">
          {duelist.name}
        </strong>
        {isViewer ? (
          <span className="shrink-0 rounded-full border border-[#42e6d8]/45 bg-[#0a3c40]/90 px-1.5 py-0.5 text-[8px] font-black uppercase tracking-[0.12em] text-[#a6fff6]">
            You
          </span>
        ) : null}
      </div>

      <div className="mt-3 flex min-h-[70px] items-center justify-center sm:mt-4 sm:min-h-[94px]">
        <div className="flex items-end justify-center">
          {cards.map((card, index) => {
            const angle = getCardFanRotation(index, cards.length);
            const yOffset = Math.abs(angle) * 0.45;
            const overlapClass =
              index === 0
                ? "ml-0"
                : cards.length >= 4
                  ? "-ml-3.5 sm:-ml-4"
                  : "-ml-2.5 sm:-ml-3";

            return (
              <div
                key={`${duelist.playerId}-${card.id || index}-${cardsRevealed ? "open" : "back"}`}
                className={`relative shrink-0 ${overlapClass} ${
                  cardsRevealed
                    ? "motion-safe:animate-[sideshow-card-flip_380ms_cubic-bezier(0.22,0.86,0.3,1)_both]"
                    : ""
                }`}
                style={{
                  zIndex: index + 1,
                  animationDelay: cardsRevealed ? `${index * 110}ms` : undefined,
                }}
              >
                <div
                  style={{
                    transform: `rotate(${angle.toFixed(1)}deg) translateY(${yOffset.toFixed(1)}px)`,
                    transformOrigin: "50% 100%",
                  }}
                >
                  <PlayingCard
                    card={cardsRevealed ? card : { ...card, hidden: true }}
                    revealed={cardsRevealed && !card.hidden}
                    sizeVariant="showdown"
                    className="shadow-[0_10px_20px_rgba(0,0,0,0.45)]"
                  />
                </div>
              </div>
            );
          })}
        </div>
      </div>

      <div className="mt-2.5 flex min-h-[22px] items-center justify-center sm:mt-3">
        {cardsRevealed && duelist.handLabel ? (
          <span
            className={`inline-block max-w-full truncate rounded-full border px-2.5 py-0.5 text-[9px] font-black uppercase tracking-[0.12em] sm:px-3 sm:text-[10px] motion-safe:animate-[sideshow-badge-pop_260ms_ease-out_both] ${
              showOutcome && isWinner
                ? "border-[#ffe182]/70 bg-[#4b3105]/95 text-[#ffefad]"
                : "border-white/18 bg-black/55 text-[#f2dfb0]"
            }`}
          >
            {duelist.handLabel}
          </span>
        ) : (
          <span className="inline-block rounded-full border border-white/10 bg-white/5 px-2.5 py-0.5 text-[9px] font-bold uppercase tracking-[0.14em] text-white/45 sm:text-[10px]">
            {cardsRevealed ? "Revealed" : "Ready"}
          </span>
        )}
      </div>
    </div>
  );
}

export default function SideShowShowdown({
  sideShowResult,
  seats = [],
  viewerId = null,
  isRoundComplete = false,
  onComplete,
}) {
  const resolvedAt = sideShowResult?.resolvedAt || "";
  const rawDuration = Number(sideShowResult?.showdownDurationMs) || 10000;
  const durationMs = Math.max(3200, Math.min(15000, rawDuration));

  const prefersReducedMotion =
    typeof window !== "undefined" &&
    Boolean(window.matchMedia?.("(prefers-reduced-motion: reduce)")?.matches);

  const [phase, setPhase] = useState(() => (prefersReducedMotion ? "winner" : "versus"));

  useEffect(() => {
    if (!resolvedAt) {
      return undefined;
    }

    if (prefersReducedMotion) {
      const doneTimer = window.setTimeout(() => {
        onComplete?.(resolvedAt);
      }, durationMs);
      return () => window.clearTimeout(doneTimer);
    }

    const revealTimer = window.setTimeout(() => {
      setPhase("reveal");
    }, 580);
    const winnerTimer = window.setTimeout(() => {
      setPhase("winner");
    }, 1450);
    const doneTimer = window.setTimeout(() => {
      onComplete?.(resolvedAt);
    }, durationMs);

    return () => {
      window.clearTimeout(revealTimer);
      window.clearTimeout(winnerTimer);
      window.clearTimeout(doneTimer);
    };
  }, [durationMs, onComplete, prefersReducedMotion, resolvedAt]);

  const { leftDuelist, rightDuelist, winnerName } = useMemo(() => {
    const seatById = new Map((seats || []).map((seat) => [seat.id, seat]));
    const reveals = Array.isArray(sideShowResult?.reveals) ? sideShowResult.reveals : [];

    const buildDuelist = (playerId, fallbackName, fallbackIndex) => {
      const reveal = reveals.find((item) => item?.playerId === playerId) || null;
      const seat = seatById.get(playerId) || null;
      const baseCards =
        Array.isArray(reveal?.cards) && reveal.cards.length > 0
          ? reveal.cards
          : Array.isArray(seat?.cards) && seat.cards.length > 0
            ? seat.cards
            : [
                { id: `${playerId}-slot-0`, hidden: true },
                { id: `${playerId}-slot-1`, hidden: true },
                { id: `${playerId}-slot-2`, hidden: true },
              ];
      const cards = reveal?.flipperCard
        ? [...baseCards, { ...reveal.flipperCard, cardAccent: "flipper" }]
        : baseCards;

      return {
        playerId,
        name: cleanPlayerName(reveal?.playerName || seat?.name || fallbackName),
        avatarSrc: resolveAvatar(reveal?.avatar || seat?.avatar, seat?.seatIndex ?? fallbackIndex),
        handLabel: reveal?.handLabel || seat?.handLabel || "",
        cards,
      };
    };

    const left = buildDuelist(sideShowResult?.requesterId, sideShowResult?.requesterName || "Player 1", 0);
    const right = buildDuelist(sideShowResult?.targetId, sideShowResult?.targetName || "Player 2", 1);
    const winner =
      sideShowResult?.winnerId === left.playerId
        ? left.name
        : sideShowResult?.winnerId === right.playerId
          ? right.name
          : cleanPlayerName(sideShowResult?.targetName || sideShowResult?.requesterName);

    return { leftDuelist: left, rightDuelist: right, winnerName: winner };
  }, [seats, sideShowResult]);

  if (!sideShowResult) {
    return null;
  }

  const cardsRevealed = phase === "reveal" || phase === "winner";
  const showOutcome = phase === "winner";

  const statusLine =
    phase === "versus"
      ? "Side show accepted · Comparing hands..."
      : phase === "reveal"
        ? "Hands revealed!"
        : `${winnerName} wins the Side Show · ${isRoundComplete ? "Finishing round..." : "Resuming table..."}`;

  return (
    <div
      className="fixed inset-0 z-[52] flex items-center justify-center bg-black/72 px-3 py-4 backdrop-blur-[6px] motion-safe:animate-[sideshow-backdrop-in_200ms_ease-out_both]"
      role="dialog"
      aria-modal="true"
      aria-label="Side show showdown"
    >
      <div className="relative w-full max-w-[38rem] overflow-hidden rounded-[24px] border border-[#f5d37a]/40 bg-[radial-gradient(circle_at_50%_0%,rgba(164,24,42,0.44),transparent_60%),linear-gradient(180deg,rgba(28,8,14,0.97)_0%,rgba(10,5,8,0.99)_100%)] px-3 pb-4 pt-4 shadow-[0_28px_72px_rgba(0,0,0,0.78),inset_0_1px_0_rgba(255,234,170,0.24)] sm:rounded-[28px] sm:px-6 sm:pb-5 sm:pt-5 motion-safe:animate-[sideshow-panel-in_280ms_cubic-bezier(0.22,0.86,0.3,1)_both]">
        <div className="pointer-events-none absolute inset-x-10 top-0 h-[1px] bg-[linear-gradient(90deg,transparent,rgba(255,224,130,0.85),transparent)]" />

        <div className="relative flex items-center justify-center">
          <div className="inline-flex items-center gap-2 rounded-full border border-[#f5d37a]/35 bg-black/45 px-3.5 py-1 shadow-[0_6px_16px_rgba(0,0,0,0.35)]">
            <span className="h-1.5 w-1.5 rounded-full bg-[#ffd86b] shadow-[0_0_8px_#ffd86b]" />
            <span className="text-[10px] font-black uppercase tracking-[0.22em] text-[#ffe59e] sm:text-[11px]">
              Side Show
            </span>
            <span className="h-1.5 w-1.5 rounded-full bg-[#ffd86b] shadow-[0_0_8px_#ffd86b]" />
          </div>

          <button
            type="button"
            onClick={() => onComplete?.(resolvedAt)}
            aria-label="Dismiss side show animation"
            className="absolute right-0 top-1/2 flex h-7 w-7 -translate-y-1/2 cursor-pointer items-center justify-center rounded-full border border-white/14 bg-white/8 text-sm font-bold text-white/75 transition hover:border-white/30 hover:bg-white/14 hover:text-white"
          >
            ×
          </button>
        </div>

        <div className="relative mt-4 grid grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)] items-stretch gap-2 sm:mt-5 sm:gap-4">
          <DuelistCard
            duelist={leftDuelist}
            side="left"
            cardsRevealed={cardsRevealed}
            showOutcome={showOutcome}
            isWinner={sideShowResult.winnerId === leftDuelist.playerId}
            isViewer={Boolean(viewerId && viewerId === leftDuelist.playerId)}
          />

          <div className="relative flex flex-col items-center justify-center px-0.5 sm:px-1">
            <div className="pointer-events-none absolute inset-y-4 left-1/2 w-[1px] -translate-x-1/2 bg-[linear-gradient(180deg,transparent,rgba(255,216,112,0.5),transparent)]" />
            <div
              className="relative z-[2] flex h-11 w-11 items-center justify-center rounded-full border-2 border-[#ffe48c] bg-[radial-gradient(circle_at_35%_28%,#d92638_0%,#7a0c19_65%,#3b040b_100%)] shadow-[0_0_26px_rgba(255,196,68,0.45),inset_0_1px_0_rgba(255,244,200,0.45)] sm:h-14 sm:w-14 motion-safe:animate-[sideshow-vs-slam_420ms_cubic-bezier(0.22,0.86,0.3,1)_120ms_both]"
            >
              <span className="bg-[linear-gradient(180deg,#fff7cf_0%,#f2b638_100%)] bg-clip-text text-[15px] font-black italic tracking-[0.06em] text-transparent sm:text-[20px]">
                VS
              </span>
            </div>
          </div>

          <DuelistCard
            duelist={rightDuelist}
            side="right"
            cardsRevealed={cardsRevealed}
            showOutcome={showOutcome}
            isWinner={sideShowResult.winnerId === rightDuelist.playerId}
            isViewer={Boolean(viewerId && viewerId === rightDuelist.playerId)}
          />
        </div>

        <div className="mt-4 rounded-[14px] border border-white/10 bg-black/45 px-3 py-2.5 text-center sm:mt-5">
          <p className="text-[11px] font-bold tracking-[0.03em] text-[#ffefc2] sm:text-[13px]">
            {statusLine}
          </p>
          <div className="mt-2 h-[4px] w-full overflow-hidden rounded-full bg-white/10">
            <div
              key={resolvedAt}
              className="h-full w-full origin-left rounded-full bg-[linear-gradient(90deg,#ffd86b_0%,#f0a020_55%,#44e6c7_100%)] motion-safe:animate-[sideshow-progress_linear_forwards]"
              style={{ animationDuration: `${durationMs}ms` }}
            />
          </div>
        </div>
      </div>
    </div>
  );
}

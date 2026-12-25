import Image from "./AppImage";
import { useCallback, useEffect, useRef, useState } from "react";
import { formatCurrencyAmount, formatLocalizedNumber } from "../lib/platformLaunch";
import PlayingCard from "./PlayingCard";
import Seat from "./Seat";
import SideShowShowdown from "./SideShowShowdown";
import TableCelebration from "./TableCelebration";

const FALLBACK_DEALING_WINDOW_MS = 1800;
const POT_PAYOUT_DURATION_MS = 2800;
const POT_CHIP_COUNT = 8;
const CHIP_TRANSFER_COUNT = 5;
const CHIP_TRANSFER_DURATION_MS = 1800;
const CELEBRATION_DURATION_MS = 5000;

function HiddenDealCard({ className = "" }) {
  return (
    <div className={className}>
      <PlayingCard
        card={{ id: "deal-card-back", hidden: true }}
        revealed={false}
        compact
        sizeVariant="deck"
      />
    </div>
  );
}

function getRelativeCenter(rect, surfaceRect) {
  return {
    x: rect.left - surfaceRect.left + (rect.width / 2),
    y: rect.top - surfaceRect.top + (rect.height / 2),
  };
}

function buildChipFlightsBetweenPoints(startCenter, targetCenter, idPrefix, amount, amountPrefix = "+") {
  return Array.from({ length: CHIP_TRANSFER_COUNT }, (_, index) => {
    const spread = (index - (CHIP_TRANSFER_COUNT - 1) / 2) * 10;
    const deltaX = targetCenter.x - startCenter.x + spread;
    const deltaY = targetCenter.y - startCenter.y + (index % 2 === 0 ? -6 : 6);

    return {
      id: `${idPrefix}-${index}`,
      startX: startCenter.x,
      startY: startCenter.y,
      deltaX,
      deltaY,
      midX: deltaX * 0.45,
      midY: deltaY * 0.35 - 40,
      delayMs: index * 100,
      durationMs: CHIP_TRANSFER_DURATION_MS,
      showAmount: index === Math.floor(CHIP_TRANSFER_COUNT / 2),
      amount,
      amountPrefix,
    };
  });
}

function getClockwiseSeatOrder(seats = []) {
  return [...seats].sort((left, right) => left.seatIndex - right.seatIndex);
}

function ActionPillButton({ children, tone = "dark", disabled, onClick, compact = false }) {
  const toneClass = tone === "green"
    ? "border-[#3be7de]/34 bg-[linear-gradient(180deg,#0d7576_0%,#083a3d_100%)] text-white"
    : "border-[#ffffff14] bg-[linear-gradient(180deg,rgba(15,74,78,0.9),rgba(7,30,33,0.95))] text-white";
  const sizeClass = compact
    ? "rounded-[10px] px-2.5 py-1 text-[9px] tracking-[0.12em] shadow-[0_8px_14px_rgba(0,0,0,0.2)]"
    : "rounded-full px-4 py-2 text-[12px] tracking-[0.14em] shadow-[0_14px_26px_rgba(0,0,0,0.24)]";

  return (
    <button
      type="button"
      className={`border font-black uppercase transition ${sizeClass} ${toneClass} ${
        disabled ? "cursor-not-allowed opacity-45" : "cursor-pointer active:translate-y-[1px]"
      }`}
      disabled={disabled}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

function TopHudButton({ children, label, onClick, active }) {
  return (
    <button
      type="button"
      aria-label={label}
      aria-pressed={active}
      onClick={onClick}
      className={`flex h-9 w-9 items-center justify-center rounded-[12px] border border-white/15 bg-black shadow-[0_8px_18px_rgba(0,0,0,0.65)] transition active:translate-y-[1px] sm:h-[46px] sm:w-[46px] sm:rounded-[14px] ${
        active
          ? "border-[#ffe888]/55 opacity-100"
          : "opacity-95 hover:border-white/30"
      }`}
    >
      {children}
    </button>
  );
}

function SettingsPanel({
  open,
  onExitTable,
}) {
  if (!open) {
    return null;
  }

  return (
    <div className="absolute left-0 top-[calc(100%+10px)] z-[44] w-[12.5rem] rounded-[18px] border border-white/15 bg-black/95 p-2 shadow-[0_20px_38px_rgba(0,0,0,0.55)] backdrop-blur-md">
      <button
        type="button"
        className="flex w-full items-center justify-between rounded-[12px] px-3 py-2 text-left text-[12px] font-black uppercase tracking-[0.1em] text-white/88 transition hover:bg-white/6"
        onClick={onExitTable}
      >
        <span>Leave Table</span>
        <span className="text-[#ffcf99]">Exit</span>
      </button>
    </div>
  );
}

function SharedJokersTray({ sharedJokers = [], desktopInline = false }) {
  if (!sharedJokers.length) {
    return null;
  }

  return (
    <div
      className={
        desktopInline
          ? "hidden items-center gap-2 rounded-[10px] border border-[#ffffff14] bg-[linear-gradient(180deg,rgba(7,49,54,0.92),rgba(4,23,27,0.96))] px-2.5 py-1 shadow-[0_10px_18px_rgba(0,0,0,0.28)] backdrop-blur-md desktop-landscape:flex"
          : "absolute left-1/2 top-[18%] z-[30] flex -translate-x-1/2 flex-col items-center gap-1 rounded-[10px] border border-[#ffffff14] bg-[linear-gradient(180deg,rgba(7,49,54,0.92),rgba(4,23,27,0.96))] px-2 py-1.5 shadow-[0_10px_18px_rgba(0,0,0,0.28)] backdrop-blur-md desktop-landscape:hidden"
      }
    >
      <span className="text-[6px] font-black uppercase tracking-[0.14em] text-white/72">
        Shared Jokers
      </span>
      <div className="flex gap-1">
        {sharedJokers.map((card, index) => (
          <PlayingCard
            key={card.id || `shared-${index}`}
            card={card}
            revealed={!card.hidden}
            compact
            sizeVariant="joker"
            centerSuitOnly
          />
        ))}
      </div>
    </div>
  );
}

function InfoBadge({ label, value, align = "left", tone = "default" }) {
  const toneClass = tone === "red"
    ? "border-[#e8b53c]/35 bg-black"
    : "border-white/15 bg-black";

  return (
    <div className={`rounded-[12px] border px-2.5 py-1 shadow-[0_12px_22px_rgba(0,0,0,0.28)] backdrop-blur-sm sm:rounded-[16px] sm:px-3 sm:py-2 sm:shadow-[0_16px_28px_rgba(0,0,0,0.3)] ${toneClass} ${align === "right" ? "text-right" : ""}`}>
      <span className={`block text-[7px] font-black uppercase tracking-[0.16em] sm:text-[8px] sm:tracking-[0.18em] ${tone === "red" ? "text-[#ffe6a0]/78" : "text-white/60"}`}>
        {label}
      </span>
      <strong className={`mt-0.5 block text-[11px] font-black sm:mt-1 sm:text-[14px] ${tone === "red" ? "text-[#fff4d4]" : "text-white"}`}>
        {value}
      </strong>
    </div>
  );
}

function ChipBalanceDisplay({ chipBalance, currency = "INR", lang = "en" }) {
  return (
    <div className="relative flex h-[32px] min-w-[78px] items-center pl-[10px] pr-[5px] sm:h-[40px] sm:min-w-[114px] sm:pl-[14px] sm:pr-[8px]">
      <div className="absolute inset-y-[3px] left-[10px] right-0 rounded-full border border-white/15 bg-black shadow-[0_10px_18px_rgba(0,0,0,0.45)] sm:inset-y-[4px] sm:left-[14px] sm:shadow-[0_12px_22px_rgba(0,0,0,0.5)]" />
      <div className="relative z-[1] mr-[-4px] flex h-[24px] w-[24px] shrink-0 items-center justify-center rounded-full border border-white/15 bg-black shadow-[0_8px_14px_rgba(0,0,0,0.45)] sm:mr-[-5px] sm:h-[32px] sm:w-[32px]">
        <Image
          src="/newAssets/chip.webp"
          alt=""
          width={32}
          height={29}
          aria-hidden="true"
          className="object-contain"
          style={{ width: 22, height: "auto" }}
        />
      </div>
      <div className="relative z-[1] ml-1 flex min-w-0 flex-1 items-center justify-end pr-1 sm:ml-1.5 sm:pr-2">
        <strong className="truncate text-[10px] font-black tracking-[0.03em] text-white sm:text-[13px] sm:tracking-[0.05em]">
          {formatCurrencyAmount(chipBalance || 0, currency, lang)}
        </strong>
      </div>
    </div>
  );
}

export default function CasinoTable({
  round,
  seats,
  onAction,
  onExitTable,
  onStartNextRound,
  onDeclineNextRound,
  nextRoundDecision,
  nextRoundState,
  acting,
  turnClock,
  roundStartClock,
  nowMs,
  waitingForSeat = false,
  waitingMessage = "",
  onDealCard,
  variantState,
  variant,
  chipBalance = 0,
  currency = "INR",
  lang = "en",
  maxPotAmount = 0,
  roomCode = "",
  roomName = "",
  isPrivateMode = false,
  isHost = false,
  canStartNextRound = true,
  isPublicTable = false,
}) {
  const [dismissedSideShowResultAt, setDismissedSideShowResultAt] = useState(null);
  const [dismissedSideShowOutcomeAt, setDismissedSideShowOutcomeAt] = useState(null);
  const [midGameTipAmount, setMidGameTipAmount] = useState(10);
  const [midGameTipSending, setMidGameTipSending] = useState(false);
  const [dealFlightCards, setDealFlightCards] = useState([]);
  const [dealtCounts, setDealtCounts] = useState({});
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [revealedCompleteRoundId, setRevealedCompleteRoundId] = useState(null);
  const [potPayoutFlights, setPotPayoutFlights] = useState([]);
  const [chipTransferFlights, setChipTransferFlights] = useState([]);
  const [potCollected, setPotCollected] = useState(false);
  const [potTransferring, setPotTransferring] = useState(false);
  const [celebrateWin, setCelebrateWin] = useState(false);
  const [seatActionNotice, setSeatActionNotice] = useState(null);
  const [bootPotReadyRoundId, setBootPotReadyRoundId] = useState("");
  const bootTransferRoundIdRef = useRef("");
  const bootPotRevealTimerRef = useRef(null);
  const surfaceRef = useRef(null);
  const potRef = useRef(null);
  const deckAnchorRef = useRef(null);
  const seatAnchorRef = useRef(new Map());
  const dealTimersRef = useRef([]);
  const potPayoutRoundIdRef = useRef("");
  const celebrationRoundIdRef = useRef("");
  const chipTransferKeyRef = useRef("");
  const activeDealAnimationKeyRef = useRef("");
  const lastNotifiedActionRef = useRef("");
  const isStarting = round?.status === "starting";
  const isDealing = round?.status === "dealing";
  const isComplete = round?.status === "complete";
  const tableSeats = seats ?? round?.seats;
  const isBootPotPending =
    Boolean(round?.id) &&
    (isStarting || isDealing) &&
    bootPotReadyRoundId !== round?.id;
  const displayedPotAmount = isBootPotPending ? 0 : (round?.potAmount || 0);
  const result = round?.result || null;
  const viewerSeat = tableSeats?.find((seat) => seat.isUser) || null;
  const isWinningViewer = Boolean(result?.winnerId && viewerSeat?.id === result.winnerId);
  const pendingSideShow = round?.pendingSideShow || null;
  const autoAcceptSideshow = Boolean(variantState?.autoAcceptSideshow);
  const sideShowResult = round?.sideShowResult || null;
  const sideShowOutcome = round?.sideShowOutcome || null;
  const sideShowPause = round?.sideShowPause || null;
  const sideShowPauseEndsAtMs = sideShowPause?.endsAt
    ? new Date(sideShowPause.endsAt).getTime()
    : 0;
  const isSideShowPauseActive = Boolean(
    sideShowPause?.active && sideShowPauseEndsAtMs > nowMs,
  );
  const viewerIsSideShowParticipant = Boolean(
    (sideShowResult &&
      viewerSeat?.id &&
      (viewerSeat.id === sideShowResult.requesterId ||
        viewerSeat.id === sideShowResult.targetId)) ||
      sideShowPause?.viewerIsParticipant,
  );
  const showOpponentSideShowPause = isSideShowPauseActive && !viewerIsSideShowParticipant;
  const showOpponentSideShowOutcome = Boolean(
    sideShowOutcome &&
      !viewerIsSideShowParticipant &&
      !isSideShowPauseActive &&
      sideShowOutcome.resolvedAt &&
      sideShowOutcome.resolvedAt !== dismissedSideShowOutcomeAt &&
      (!sideShowOutcome.showdownEndsAt ||
        nowMs - new Date(sideShowOutcome.showdownEndsAt).getTime() < 4500),
  );
  const visibleSideShowResult =
    sideShowResult &&
    viewerIsSideShowParticipant &&
    sideShowResult.resolvedAt !== dismissedSideShowResultAt
      ? sideShowResult
      : null;
  const handleDismissSideShow = useCallback((resolvedAt) => {
    if (resolvedAt) {
      setDismissedSideShowResultAt(resolvedAt);
    }
  }, []);
  const isTargetPrompt = pendingSideShow?.viewerRole === "target";
  const isRequesterWaiting = pendingSideShow?.viewerRole === "requester";
  const viewerReady = Boolean(nextRoundState?.viewerAccepted);
  const isQueuedSpectator = waitingForSeat;
  const showHostStartAction = isPrivateMode && isHost && !isQueuedSpectator;
  const potLimitReachedFromResult = Boolean(result?.potLimitReached);
  const potLimitReachedFromPot =
    isComplete &&
    maxPotAmount > 0 &&
    typeof round?.potAmount === "number" &&
    round.potAmount >= maxPotAmount;
  const potLimitReachedFromMessage = /maximum pot amount reached/i.test(
    `${result?.reason || ""} ${round?.message || ""}`,
  );
  const potLimitReached =
    potLimitReachedFromResult || potLimitReachedFromPot || potLimitReachedFromMessage;
  const isHoldingRoundCompleteOverlay =
    isComplete &&
    revealedCompleteRoundId !== round?.id;
  const showRoundCompleteOverlay =
    !isPrivateMode &&
    isComplete &&
    !visibleSideShowResult &&
    !isSideShowPauseActive &&
    (result || isQueuedSpectator) &&
    !isHoldingRoundCompleteOverlay &&
    !(viewerReady && nextRoundDecision?.expired);
  const finalPayout = typeof result?.payout === "number" ? result.payout : 0;
  const roundPotAmount = typeof round?.potAmount === "number" ? round.potAmount : 0;
  const winnerDisplayName =
    tableSeats?.find((seat) => seat.id === result?.winnerId)?.name ||
    result?.winnerName ||
    "Winner";
  const displayPotWinAmount = roundPotAmount > 0 ? roundPotAmount : finalPayout;
  const roundWinSummary = result
    ? displayPotWinAmount > 0
      ? `${winnerDisplayName} won ${formatCurrencyAmount(displayPotWinAmount, currency, lang)} with ${result.winningHand}.`
      : `${winnerDisplayName} won with ${result.winningHand}.`
    : "";
  const pendingSideShowSeconds = pendingSideShow?.expiresAt
    ? Math.max(0, Math.ceil((new Date(pendingSideShow.expiresAt).getTime() - nowMs) / 1000))
    : 0;
  const dealingProgress = isDealing && round?.dealingStartedAt && round?.dealingEndsAt
    ? Math.min(
        1,
        Math.max(
          0,
          (nowMs - new Date(round.dealingStartedAt).getTime()) /
            Math.max(new Date(round.dealingEndsAt).getTime() - new Date(round.dealingStartedAt).getTime(), 1),
        ),
      )
    : 0;
  const roundStatusProgress = isStarting
    ? Math.min(1, Math.max(0, (roundStartClock?.progress ?? 0) / 100))
    : dealingProgress;
  // The server sends all joker slots including hidden (not-yet-revealed) ones.
  // Only show jokers that have actually been revealed (hidden !== true).
  const sharedJokers = (variantState?.sharedJokers || []).filter((c) => !c.hidden);
  const cardsPerSeat = Math.max(3, Number(variant?.cardsPerSeat) || 3);
  const showSharedJokersTray = sharedJokers.length > 0 && variant?.publicCardMode !== "third_card_rank_joker" && variant?.publicCardMode !== "flipper_blue_card";

  const processedChipKeysRef = useRef(new Set());
  const chipTransferClearTimerRef = useRef(null);
  const chipTransferRetryTimerRef = useRef(null);
  const tableSeatsRef = useRef(tableSeats);
  useEffect(() => {
    tableSeatsRef.current = tableSeats;
  }, [tableSeats]);

  useEffect(() => {
    processedChipKeysRef.current.clear();
    bootTransferRoundIdRef.current = "";
    if (bootPotRevealTimerRef.current) {
      window.clearTimeout(bootPotRevealTimerRef.current);
      bootPotRevealTimerRef.current = null;
    }
    if (chipTransferClearTimerRef.current) {
      window.clearTimeout(chipTransferClearTimerRef.current);
      chipTransferClearTimerRef.current = null;
    }
    if (chipTransferRetryTimerRef.current) {
      window.clearTimeout(chipTransferRetryTimerRef.current);
      chipTransferRetryTimerRef.current = null;
    }
    setBootPotReadyRoundId("");
    setChipTransferFlights([]);
  }, [round?.id]);

  useEffect(() => () => {
    if (bootPotRevealTimerRef.current) {
      window.clearTimeout(bootPotRevealTimerRef.current);
      bootPotRevealTimerRef.current = null;
    }
    if (chipTransferClearTimerRef.current) {
      window.clearTimeout(chipTransferClearTimerRef.current);
      chipTransferClearTimerRef.current = null;
    }
    if (chipTransferRetryTimerRef.current) {
      window.clearTimeout(chipTransferRetryTimerRef.current);
      chipTransferRetryTimerRef.current = null;
    }
  }, []);

  const clearDealTimers = useCallback(() => {
    dealTimersRef.current.forEach((timerId) => {
      window.clearTimeout(timerId);
    });
    dealTimersRef.current = [];
  }, []);

  const registerCardAnchor = useCallback((seatId, node) => {
    if (!seatId) {
      return;
    }

    if (node) {
      seatAnchorRef.current.set(seatId, node);
    }
  }, []);

  const findSeatAnchorNode = useCallback((fromSeatId) => {
    if (!fromSeatId) {
      return null;
    }
    const seats = tableSeatsRef.current || [];
    const seatIdStr = String(fromSeatId).toLowerCase();
    const match = seats.find((s) => {
      if (!s) return false;
      const sId = String(s.id || "").toLowerCase();
      const sPlayerId = String(s.playerId || "").toLowerCase();
      const sIndex = String(s.seatIndex);
      return (
        sId === seatIdStr ||
        sPlayerId === seatIdStr ||
        sIndex === seatIdStr ||
        (sId && (sId.includes(seatIdStr) || seatIdStr.includes(sId))) ||
        (sPlayerId && (sPlayerId.includes(seatIdStr) || seatIdStr.includes(sPlayerId)))
      );
    });

    if (typeof document !== "undefined" && surfaceRef.current) {
      const avatarNode =
        surfaceRef.current.querySelector(`[data-seat-avatar="${fromSeatId}"]`) ||
        (match ? surfaceRef.current.querySelector(`[data-seat-avatar="${match.id || match.playerId}"]`) : null) ||
        (match ? surfaceRef.current.querySelector(`[data-seat-avatar-index="${match.seatIndex}"]`) : null);
      if (avatarNode) {
        return avatarNode;
      }
    }

    const map = seatAnchorRef.current;
    if (map.has(fromSeatId)) {
      const node = map.get(fromSeatId);
      if (node && typeof document !== "undefined" && document.body.contains(node)) {
        return node;
      }
    }

    if (match) {
      const candidates = [
        match.id,
        match.playerId,
        `index-${match.seatIndex}`,
        match.seatIndex,
      ];
      for (const cand of candidates) {
        if (cand !== undefined && cand !== null && map.has(cand)) {
          const node = map.get(cand);
          if (node && typeof document !== "undefined" && document.body.contains(node)) {
            return node;
          }
        }
      }
    }

    if (typeof document !== "undefined" && surfaceRef.current) {
      const domNode =
        surfaceRef.current.querySelector(`[data-seat-id="${fromSeatId}"]`) ||
        (match ? surfaceRef.current.querySelector(`[data-seat-index="${match.seatIndex}"]`) : null);
      if (domNode) {
        return domNode;
      }
    }

    if (typeof document !== "undefined") {
      const domNode =
        document.querySelector(`[data-seat-id="${fromSeatId}"]`) ||
        (match ? document.querySelector(`[data-seat-index="${match.seatIndex}"]`) : null);
      if (domNode) {
        return domNode;
      }
    }

    return null;
  }, []);

  const scheduleChipTransferCleanup = useCallback((flights) => {
    if (chipTransferClearTimerRef.current) {
      window.clearTimeout(chipTransferClearTimerRef.current);
      chipTransferClearTimerRef.current = null;
    }
    const maxFlightMs = flights.reduce(
      (max, flight) => Math.max(max, (flight.delayMs || 0) + (flight.durationMs || CHIP_TRANSFER_DURATION_MS)),
      CHIP_TRANSFER_DURATION_MS,
    );
    const flightIds = new Set(flights.map((flight) => flight.id));
    chipTransferClearTimerRef.current = window.setTimeout(() => {
      setChipTransferFlights((current) => current.filter((flight) => !flightIds.has(flight.id)));
      chipTransferClearTimerRef.current = null;
    }, maxFlightMs + 120);
  }, []);

  const launchChipTransferToPot = useCallback((fromSeatId, amount, dedupeKey) => {
    if (!fromSeatId) {
      return undefined;
    }

    if (dedupeKey) {
      if (processedChipKeysRef.current.has(dedupeKey)) {
        return undefined;
      }
      processedChipKeysRef.current.add(dedupeKey);
    }

    if (chipTransferRetryTimerRef.current) {
      window.clearTimeout(chipTransferRetryTimerRef.current);
      chipTransferRetryTimerRef.current = null;
    }

    const startFlight = (attempt = 0) => {
      const surface = surfaceRef.current;
      const potNode = potRef.current;
      const fromNode = findSeatAnchorNode(fromSeatId);

      if (!surface || !potNode || !fromNode) {
        if (attempt < 30) {
          chipTransferRetryTimerRef.current = window.setTimeout(() => startFlight(attempt + 1), 50);
        }
        return;
      }

      const surfaceRect = surface.getBoundingClientRect();
      const fromCenter = getRelativeCenter(fromNode.getBoundingClientRect(), surfaceRect);
      const potCenter = getRelativeCenter(potNode.getBoundingClientRect(), surfaceRect);
      const flights = buildChipFlightsBetweenPoints(
        fromCenter,
        potCenter,
        dedupeKey || `chip-${Date.now()}`,
        amount,
        "-",
      );

      setChipTransferFlights(flights);
      scheduleChipTransferCleanup(flights);
    };

    startFlight();
    return undefined;
  }, [findSeatAnchorNode, scheduleChipTransferCleanup]);

  const launchMultiSeatBootTransfer = useCallback((bootAmount, dedupeKey) => {
    if (!bootAmount) {
      return undefined;
    }

    if (dedupeKey) {
      if (processedChipKeysRef.current.has(dedupeKey)) {
        return undefined;
      }
      processedChipKeysRef.current.add(dedupeKey);
    }

    if (chipTransferRetryTimerRef.current) {
      window.clearTimeout(chipTransferRetryTimerRef.current);
      chipTransferRetryTimerRef.current = null;
    }

    const startFlight = (attempt = 0) => {
      const surface = surfaceRef.current;
      const potNode = potRef.current;
      const seats = tableSeatsRef.current || [];

      if (!surface || !potNode || !seats.length) {
        if (attempt < 30) {
          chipTransferRetryTimerRef.current = window.setTimeout(() => startFlight(attempt + 1), 50);
        }
        return;
      }

      const surfaceRect = surface.getBoundingClientRect();
      const potCenter = getRelativeCenter(potNode.getBoundingClientRect(), surfaceRect);

      const allFlights = [];
      seats.forEach((seat, seatIdx) => {
        if (!seat) return;
        const fromNode = findSeatAnchorNode(seat.id || seat.playerId || seat.seatIndex);
        if (!fromNode) return;
        const fromCenter = getRelativeCenter(fromNode.getBoundingClientRect(), surfaceRect);
        const seatFlights = buildChipFlightsBetweenPoints(
          fromCenter,
          potCenter,
          `${dedupeKey}-seat-${seat.id || seatIdx}`,
          bootAmount,
          "-",
        );
        allFlights.push(...seatFlights);
      });

      if (allFlights.length > 0) {
        setChipTransferFlights(allFlights);
        scheduleChipTransferCleanup(allFlights);
      }
    };

    startFlight();
    return undefined;
  }, [findSeatAnchorNode, scheduleChipTransferCleanup]);

  useEffect(() => () => {
    clearDealTimers();
  }, [clearDealTimers]);

  useEffect(() => {
    if (round?.status !== "active") {
      setSeatActionNotice(null);
      lastNotifiedActionRef.current = "";
      return undefined;
    }

    const actionLog = Array.isArray(round?.actionLog) ? round.actionLog : [];
    const lastAction =
      round?.lastAction ||
      (actionLog.length > 0 ? actionLog[actionLog.length - 1] : null);
    const actionType = String(
      lastAction?.actionType || lastAction?.type || ""
    ).toLowerCase();
    if (!lastAction?.playerId || actionType === "boot") {
      return undefined;
    }

    const actionSeq =
      lastAction.id ||
      lastAction.timestamp ||
      (actionLog.length ? `seq-${actionLog.length}` : "") ||
      Date.now();
    const actionKey = `${round.id}:${actionSeq}:${lastAction.playerId}:${actionType}`;
    if (lastNotifiedActionRef.current === actionKey) {
      return undefined;
    }

    const shortLabelByType = {
      see: "Seen",
      blind: "Blind",
      chaal: "Chaal",
      raise: "Raised",
      pack: "Packed",
      timeout: "Timed out",
      "sideshow-requested": "Side show",
      "sideshow-denied": "Denied",
      "sideshow-accepted": "Accepted",
      "sideshow-loss": "Lost side",
      show: "Show",
      "dealer_tip": "Tipped!",
    };

    let label = shortLabelByType[actionType];
    if (!label) {
      return undefined;
    }

    lastNotifiedActionRef.current = actionKey;
    setSeatActionNotice({
      seatId: lastAction.playerId,
      text: label,
      key: actionKey,
    });

    const timer = window.setTimeout(() => {
      setSeatActionNotice((current) => (current?.key === actionKey ? null : current));
    }, 2400);

    return () => {
      window.clearTimeout(timer);
    };
  }, [round?.id, round?.lastAction, round?.actionLog, round?.status, viewerSeat?.id]);

  useEffect(() => {
    if (round?.status !== "active") {
      return undefined;
    }

    const actionLog = Array.isArray(round?.actionLog) ? round.actionLog : [];
    const lastAction =
      round?.lastAction ||
      (actionLog.length > 0 ? actionLog[actionLog.length - 1] : null);

    if (!lastAction?.playerId) {
      return undefined;
    }

    const actionType = String(
      lastAction.actionType || lastAction.type || ""
    ).toLowerCase();
    if (!["blind", "chaal", "raise", "dealer_tip"].includes(actionType)) {
      return undefined;
    }

    const amount = typeof lastAction.amount === "number" ? lastAction.amount : 0;
    const actionSeq =
      lastAction.id ||
      lastAction.timestamp ||
      (actionLog.length ? `seq-${actionLog.length}` : "") ||
      Date.now();
    const actionKey = `${round.id}:${actionSeq}:${lastAction.playerId}:${actionType}:${amount}:chip-transfer`;

    return launchChipTransferToPot(lastAction.playerId, amount, actionKey);
  }, [
    launchChipTransferToPot,
    round?.id,
    round?.lastAction,
    round?.actionLog,
    round?.status,
  ]);

  useEffect(() => {
    if (!round?.id) {
      return undefined;
    }

    if (round.status === "starting" || round.status === "dealing") {
      if (bootTransferRoundIdRef.current === round.id) {
        return undefined;
      }
      bootTransferRoundIdRef.current = round.id;

      const bootAmount =
        typeof round.bootAmount === "number" && round.bootAmount > 0
          ? round.bootAmount
          : Math.max(
              10,
              Math.round((round.potAmount || 0) / Math.max(1, tableSeats?.length || 1)),
            );

      launchMultiSeatBootTransfer(
        bootAmount,
        `boot-transfer-${round.id}`,
      );

      if (bootPotRevealTimerRef.current) {
        window.clearTimeout(bootPotRevealTimerRef.current);
      }
      bootPotRevealTimerRef.current = window.setTimeout(() => {
        setBootPotReadyRoundId(round.id);
        setChipTransferFlights([]);
        bootPotRevealTimerRef.current = null;
      }, Math.min(1200, CHIP_TRANSFER_DURATION_MS));

      return undefined;
    }

    if (round.status === "active" && bootPotReadyRoundId !== round.id) {
      setBootPotReadyRoundId(round.id);
    }

    return undefined;
  }, [
    round?.id,
    round?.status,
    round?.bootAmount,
    tableSeats?.length,
    launchMultiSeatBootTransfer,
    bootPotReadyRoundId,
  ]);

  useEffect(() => {
    if (!isComplete) {
      setPotPayoutFlights([]);
      // NOTE: Do NOT clear chipTransferFlights here — it is managed by
      // launchChipTransferToPot's own timeout. Clearing here was cancelling
      // every chip-flight animation because potAmount changes on every action.
      setPotCollected(false);
      setPotTransferring(false);
      setCelebrateWin(false);
      potPayoutRoundIdRef.current = "";
      celebrationRoundIdRef.current = "";
      return undefined;
    }

    if (!result?.winnerId || !round?.id) {
      return undefined;
    }

    if (potPayoutRoundIdRef.current === round.id) {
      return undefined;
    }

    let cancelled = false;
    let retryTimer = null;
    let clearTimer = null;
    let fadeTimer = null;

    const startPayoutFlight = (attempt = 0) => {
      if (cancelled) {
        return;
      }

      const surface = surfaceRef.current;
      const potNode = potRef.current;
      const winnerNode = findSeatAnchorNode(result.winnerId);

      if (!surface || !potNode || !winnerNode) {
        if (attempt < 40) {
          retryTimer = window.setTimeout(() => startPayoutFlight(attempt + 1), 100);
        }
        return;
      }

      potPayoutRoundIdRef.current = round.id;
      const surfaceRect = surface.getBoundingClientRect();
      const potCenter = getRelativeCenter(potNode.getBoundingClientRect(), surfaceRect);
      const winnerCenter = getRelativeCenter(winnerNode.getBoundingClientRect(), surfaceRect);
      const potAmount = typeof round.potAmount === "number"
        ? round.potAmount
        : (typeof result?.payout === "number" ? result.payout : 0);

      const flights = Array.from({ length: POT_CHIP_COUNT }, (_, index) => {
        const spread = (index - (POT_CHIP_COUNT - 1) / 2) * 14;
        const deltaX = winnerCenter.x - potCenter.x + spread;
        const deltaY = winnerCenter.y - potCenter.y + (index % 2 === 0 ? -8 : 8);
        return {
          id: `pot-chip-${round.id}-${index}`,
          startX: potCenter.x,
          startY: potCenter.y,
          deltaX,
          deltaY,
          midX: deltaX * 0.45,
          midY: deltaY * 0.35 - 56,
          delayMs: index * 140,
          durationMs: POT_PAYOUT_DURATION_MS,
          showAmount: index === Math.floor(POT_CHIP_COUNT / 2),
          amount: potAmount,
        };
      });

      setPotPayoutFlights(flights);
      setChipTransferFlights([]);   // clear any lingering chip-transfer flights
      setPotTransferring(true);
      setPotCollected(false);

      fadeTimer = window.setTimeout(() => {
        if (!cancelled) {
          setPotCollected(true);
        }
      }, Math.floor(POT_PAYOUT_DURATION_MS * 0.55));

      clearTimer = window.setTimeout(() => {
        if (cancelled) {
          return;
        }
        setPotPayoutFlights([]);
        setPotTransferring(false);
      }, POT_PAYOUT_DURATION_MS + POT_CHIP_COUNT * 140 + 320);
    };

    startPayoutFlight();

    return () => {
      cancelled = true;
      if (retryTimer) {
        window.clearTimeout(retryTimer);
      }
      if (clearTimer) {
        window.clearTimeout(clearTimer);
      }
      if (fadeTimer) {
        window.clearTimeout(fadeTimer);
      }
    };
  }, [isComplete, result?.winnerId, result?.payout, round?.id, round?.potAmount]);

  useEffect(() => {
    if (!isComplete || !isWinningViewer || !round?.id) {
      return undefined;
    }

    if (celebrationRoundIdRef.current === round.id) {
      return undefined;
    }

    let cancelled = false;
    const startTimer = window.setTimeout(() => {
      if (cancelled) {
        return;
      }
      celebrationRoundIdRef.current = round.id;
      setCelebrateWin(true);
    }, 280);
    const endTimer = window.setTimeout(() => {
      if (cancelled) {
        return;
      }
      setCelebrateWin(false);
    }, 280 + CELEBRATION_DURATION_MS);

    return () => {
      cancelled = true;
      window.clearTimeout(startTimer);
      window.clearTimeout(endTimer);
    };
  }, [isComplete, isWinningViewer, round?.id]);

  useEffect(() => {
    if (!isComplete || !round?.id) {
      return undefined;
    }

    if (revealedCompleteRoundId === round.id) {
      return undefined;
    }

    const ROUND_COMPLETE_OVERLAY_DELAY_MS = 5000;
    const decisionDeadlineMs = round?.nextRoundDecisionExpiresAt
      ? Math.max(0, new Date(round.nextRoundDecisionExpiresAt).getTime() - Date.now())
      : ROUND_COMPLETE_OVERLAY_DELAY_MS;
    // Show the next-round popup after 5s, but never later than the decision window.
    const delayMs = Math.min(ROUND_COMPLETE_OVERLAY_DELAY_MS, Math.max(decisionDeadlineMs - 400, 0));
    const timer = window.setTimeout(() => {
      setRevealedCompleteRoundId(round.id);
    }, delayMs);

    return () => {
      window.clearTimeout(timer);
    };
  }, [isComplete, revealedCompleteRoundId, round?.id, round?.nextRoundDecisionExpiresAt]);

  useEffect(() => {
    if (!showOpponentSideShowOutcome || !sideShowOutcome?.resolvedAt) {
      return undefined;
    }
    const targetResolvedAt = sideShowOutcome.resolvedAt;
    const timer = window.setTimeout(() => {
      setDismissedSideShowOutcomeAt(targetResolvedAt);
    }, 3500);
    return () => window.clearTimeout(timer);
  }, [showOpponentSideShowOutcome, sideShowOutcome?.resolvedAt]);

  useEffect(() => {
    clearDealTimers();
    activeDealAnimationKeyRef.current = "";
    setDealFlightCards([]);
    setDealtCounts({});
  }, [clearDealTimers, round?.id]);

  useEffect(() => {
    if (isDealing) {
      return undefined;
    }

    clearDealTimers();
    activeDealAnimationKeyRef.current = "";
    setDealFlightCards([]);
    setDealtCounts({});
    return undefined;
  }, [clearDealTimers, isDealing]);

  useEffect(() => {
    if (!isDealing || !round?.id || !round?.dealingStartedAt || !round?.dealingEndsAt) {
      return undefined;
    }

    if (round.startCountdownEndsAt) {
      const countdownEndsMs = new Date(round.startCountdownEndsAt).getTime();
      if (nowMs < countdownEndsMs) {
        return undefined;
      }
    }

    const animationKey = `${round.id}:${round.dealingStartedAt}`;

    if (activeDealAnimationKeyRef.current === animationKey) {
      return undefined;
    }

    let cancelled = false;
    let retryTimer = null;
    let attempts = 0;

    const startAnimation = () => {
      if (cancelled || activeDealAnimationKeyRef.current === animationKey) {
        return;
      }

      const orderedSeats = getClockwiseSeatOrder(tableSeats || []);
      const surfaceNode = surfaceRef.current;
      const deckNode = deckAnchorRef.current;
      const anchorsReady = orderedSeats.every((seat) => seatAnchorRef.current.get(seat.id));

      if (!surfaceNode || !deckNode || !orderedSeats.length || !anchorsReady) {
        if (attempts >= 20) {
          return;
        }

        attempts += 1;
        retryTimer = window.setTimeout(startAnimation, 32);
        return;
      }

      const dealingStartedMs = new Date(round.dealingStartedAt).getTime();
      const dealingEndsMs = new Date(round.dealingEndsAt).getTime();
      const dealingWindowMs = Math.max(dealingEndsMs - dealingStartedMs, FALLBACK_DEALING_WINDOW_MS);
      const elapsedMs = Math.max(0, Math.min(dealingWindowMs, nowMs - dealingStartedMs));
      const prefersReducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
      const totalCards = orderedSeats.length * cardsPerSeat;
      const baseTravelMs = prefersReducedMotion ? 140 : Math.max(260, Math.min(380, Math.round(dealingWindowMs / 4.6)));
      const slotGapMs = totalCards > 1
        ? Math.max(48, Math.floor(Math.max(dealingWindowMs - baseTravelMs, 0) / (totalCards - 1)))
        : 0;
      const surfaceRect = surfaceNode.getBoundingClientRect();
      const deckCenter = getRelativeCenter(deckNode.getBoundingClientRect(), surfaceRect);
      const initialCounts = Object.fromEntries(orderedSeats.map((seat) => [seat.id, 0]));
      const nextFlightCards = [];
      let finalAnimationMs = 0;

      clearDealTimers();

      orderedSeats.forEach((seat) => {
        initialCounts[seat.id] = 0;
      });

      orderedSeats.forEach((seat, seatOrderIndex) => {
        const anchorNode = seatAnchorRef.current.get(seat.id);
        const targetCenter = getRelativeCenter(anchorNode.getBoundingClientRect(), surfaceRect);

        for (let passIndex = 0; passIndex < cardsPerSeat; passIndex += 1) {
          const cardOrder = (passIndex * orderedSeats.length) + seatOrderIndex;
          const delayMs = cardOrder * slotGapMs;
          const durationMs = prefersReducedMotion ? 140 : baseTravelMs + (seat.isUser ? 30 : 0);
          const animationEndMs = delayMs + durationMs;
          const landingMs = animationEndMs;
          const flightRotation = ((passIndex - 1) * 7) + ((seat.seatIndex - 2) * 4);

          if (landingMs <= elapsedMs) {
            initialCounts[seat.id] += 1;
          } else {
            const timerId = window.setTimeout(() => {
              setDealtCounts((current) => ({
                ...current,
                [seat.id]: Math.min(cardsPerSeat, (current[seat.id] || 0) + 1),
              }));
              onDealCard?.();
            }, landingMs - elapsedMs);

            dealTimersRef.current.push(timerId);
          }

          if (animationEndMs > elapsedMs) {
            nextFlightCards.push({
              id: `${animationKey}-${seat.id}-${passIndex}`,
              passIndex,
              startX: deckCenter.x,
              startY: deckCenter.y,
              deltaX: targetCenter.x - deckCenter.x,
              deltaY: targetCenter.y - deckCenter.y,
              midX: (targetCenter.x - deckCenter.x) * 0.45,
              midY: ((targetCenter.y - deckCenter.y) * 0.45) - 42,
              midRotation: flightRotation * 0.5,
              delayMs: delayMs - elapsedMs,
              durationMs,
              rotation: flightRotation,
              zIndex: 18 + passIndex,
            });
          }

          finalAnimationMs = Math.max(finalAnimationMs, animationEndMs);
        }
      });

      setDealtCounts(initialCounts);
      setDealFlightCards(nextFlightCards);
      activeDealAnimationKeyRef.current = animationKey;

      if (finalAnimationMs > elapsedMs) {
        const cleanupTimer = window.setTimeout(() => {
          setDealFlightCards([]);
        }, finalAnimationMs - elapsedMs + 40);

        dealTimersRef.current.push(cleanupTimer);
      } else {
        setDealFlightCards([]);
      }
    };

    startAnimation();

    return () => {
      cancelled = true;
      if (retryTimer) {
        window.clearTimeout(retryTimer);
      }
    };
  }, [
    cardsPerSeat,
    clearDealTimers,
    isDealing,
    nowMs,
    onDealCard,
    round?.dealingEndsAt,
    round?.dealingStartedAt,
    round?.id,
    round?.startCountdownEndsAt,
    tableSeats,
  ]);

  useEffect(() => {
    if (!settingsOpen) {
      return undefined;
    }

    const close = () => setSettingsOpen(false);
    window.addEventListener("pointerdown", close, { once: true });

    return () => {
      window.removeEventListener("pointerdown", close);
    };
  }, [settingsOpen]);

  async function handleNextRoundAccept() {
    await onStartNextRound();
  }

  async function handleNextRoundDecline() {
    await onDeclineNextRound();
  }

  async function handleSendTip() {
    if (midGameTipSending) {
      return;
    }

    setMidGameTipSending(true);
    try {
      // The server now logs dealer_tip into lastAction/actionLog.
      // The chip transfer animation is triggered for ALL players (including
      // the tipper) via the chip-transfer useEffect watching round.lastAction.
      await onAction("dealer_tip", { amount: midGameTipAmount });
    } catch (error) {
      console.error(error);
    } finally {
      setMidGameTipSending(false);
    }
  }

  return (
    <section className="relative h-dvh overflow-hidden bg-black text-white">
      <div className="pointer-events-none absolute inset-0" aria-hidden="true">
        <Image
          src="/newAssets/table_desktop_v2.webp"
          alt=""
          fill
          priority
          aria-hidden="true"
          className="hidden object-cover desktop-landscape:block desktop-landscape:scale-[1.12] desktop-landscape:blur-[28px] desktop-landscape:brightness-[0.32] desktop-landscape:saturate-[1.1]"
        />
        <div className="absolute inset-0 bg-[linear-gradient(180deg,rgba(0,15,16,0.06),rgba(0,6,8,0.18)_68%,rgba(0,0,0,0.62))]" />
      </div>

      {celebrateWin ? (
        <TableCelebration title="You Win!" tone="win" />
      ) : null}

      <div className="relative z-[20] mx-auto h-dvh w-full max-w-none overflow-hidden">
        <div className="relative m-0 flex h-dvh w-full max-w-none flex-col px-0 pb-[calc(var(--board-controls)+env(safe-area-inset-bottom))]">
          <div className="pointer-events-none absolute inset-x-0 top-0 z-[40] m-0 px-2 pb-0 pt-[max(8px,env(safe-area-inset-top))] sm:px-4 sm:pt-3.5 desktop-landscape:px-5 [&>div>*]:pointer-events-auto">
            <div className="relative flex items-center justify-between gap-1 sm:gap-2">
              <div className="flex min-w-0 items-center gap-2 sm:gap-2.5">
                <div className="relative shrink-0" onPointerDown={(event) => event.stopPropagation()}>
                  <TopHudButton
                    label="Open settings"
                    onClick={() => setSettingsOpen((current) => !current)}
                    active={settingsOpen}
                  >
                    <Image
                      src="/newAssets/settingsButton.webp"
                      alt=""
                      width={22}
                      height={22}
                      aria-hidden="true"
                      className="sm:h-[26px] sm:w-[26px]"
                    />
                  </TopHudButton>
                  <SettingsPanel
                    open={settingsOpen}
                    onExitTable={() => {
                      setSettingsOpen(false);
                      onExitTable?.();
                    }}
                  />
                </div>

                <div
                  className="pointer-events-auto z-[2] shrink-0 sm:absolute sm:left-1/2 sm:top-1/2 sm:-translate-x-1/2 sm:-translate-y-1/2 lg:static lg:left-auto lg:top-auto lg:translate-x-0 lg:translate-y-0"
                  onPointerDown={(event) => event.stopPropagation()}
                >
                  <div className="flex items-center gap-0.5 rounded-full border border-[#ffe888]/55 bg-black p-0.5 text-white shadow-[0_6px_18px_rgba(0,0,0,0.65)] sm:gap-1 sm:p-1">
                    <button
                      type="button"
                      onClick={() => setMidGameTipAmount((prev) => Math.max(10, prev - 10))}
                      disabled={midGameTipAmount <= 10 || midGameTipSending}
                      className="flex h-6 w-6 shrink-0 items-center justify-center rounded-full border border-white/12 bg-white/8 text-xs font-black text-white transition-transform active:scale-90 disabled:opacity-40 sm:h-7 sm:w-7 sm:text-sm"
                      aria-label="Decrease tip amount"
                    >
                      −
                    </button>

                    <button
                      type="button"
                      onClick={() => {
                        void handleSendTip();
                      }}
                      disabled={midGameTipSending}
                      className="group flex items-center justify-center gap-1 rounded-full px-1.5 py-0.5 transition-all duration-200 hover:bg-white/6 active:scale-95 disabled:opacity-70 sm:gap-1.5 sm:px-2 sm:py-1"
                      title="Tip Dealer"
                    >
                      <div className="hidden h-5 w-5 shrink-0 items-center justify-center rounded-full border border-[#ffe888]/80 bg-[linear-gradient(180deg,#fff2a8_0%,#d0a22e_100%)] text-[10px] shadow-sm sm:flex">
                        🪙
                      </div>
                      <div className="flex flex-col text-center sm:text-left">
                        <span className="whitespace-nowrap text-[6.5px] font-black uppercase leading-tight tracking-[0.08em] text-[#ffe888] sm:text-[7.5px] sm:tracking-[0.12em]">
                          {midGameTipSending ? "Sending..." : "Tip Dealer"}
                        </span>
                        <span className="whitespace-nowrap text-[8.5px] font-extrabold leading-tight text-[#fff7d6] sm:text-[10px]">
                          {formatCurrencyAmount(midGameTipAmount, currency, lang)}
                        </span>
                      </div>
                    </button>

                    <button
                      type="button"
                      onClick={() => setMidGameTipAmount((prev) => prev + 10)}
                      disabled={midGameTipSending}
                      className="flex h-6 w-6 shrink-0 items-center justify-center rounded-full border border-[#ffe888]/40 bg-[linear-gradient(180deg,#fff2a8_0%,#d0a22e_100%)] text-xs font-black text-[#4a2e00] shadow-sm transition-transform active:scale-90 disabled:opacity-40 sm:h-7 sm:w-7 sm:text-sm"
                      aria-label="Increase tip amount"
                    >
                      +
                    </button>
                  </div>
                </div>
              </div>

              <div className="flex shrink-0 items-center gap-1.5 sm:gap-2">
                {isPrivateMode && (roomCode || roomName) ? (
                  <InfoBadge
                    label={roomCode ? "Room" : "Private"}
                    value={roomCode || roomName}
                    align="right"
                  />
                ) : null}
                <ChipBalanceDisplay chipBalance={chipBalance} currency={currency} lang={lang} />
              </div>
            </div>

          </div>

          <div className="relative mx-auto flex h-full min-h-0 w-full flex-auto items-stretch justify-center desktop-landscape:mt-0 desktop-landscape:h-[var(--board-avail-h)] desktop-landscape:items-center">
          <div className="relative mx-auto aspect-auto h-full max-h-full min-h-0 w-[min(100%,var(--board-max))] max-w-full desktop-landscape:aspect-[16/9] desktop-landscape:h-[min(var(--board-avail-h),calc(100vw*9/16))] desktop-landscape:min-h-0 desktop-landscape:w-[min(100vw,calc(var(--board-avail-h)*16/9))] desktop-landscape:flex-none desktop-landscape:rounded-[28px] desktop-landscape:shadow-[0_0_70px_rgba(0,0,0,0.72)]">
            <div ref={surfaceRef} className="relative aspect-auto h-full w-full [container-type:size]">
              <Image
                src="/newAssets/portraitTable.webp"
                alt="Teen Patti table"
                fill
                className="object-fill drop-shadow-[0_30px_50px_rgba(0,0,0,0.46)] desktop-landscape:hidden"
                priority
              />
              <div className="pointer-events-none absolute inset-0 hidden overflow-hidden rounded-[28px] desktop-landscape:block">
                <Image
                  src="/newAssets/table_desktop_v2.webp"
                  alt=""
                  fill
                  priority
                  aria-hidden="true"
                  className="object-cover"
                />
              </div>

              {showSharedJokersTray ? <SharedJokersTray sharedJokers={sharedJokers} /> : null}

              {isStarting ? (
                <div className="pointer-events-none absolute inset-0 z-[25]">
                  <div className="absolute left-1/2 top-[18.5%] -translate-x-1/2 desktop-landscape:top-[49%] desktop-landscape:-translate-y-1/2">
                    <div ref={deckAnchorRef} className="relative h-[50px] w-[36px] desktop-landscape:h-[42px] desktop-landscape:w-[30px]">
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-[0.58] [transform:translate3d(-2px,2px,0)_rotate(-6deg)] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-[0.78] [transform:translate3d(0,0,0)_rotate(-2deg)] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-100 [transform:translate3d(2px,-1px,0)_rotate(4deg)] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                    </div>
                  </div>
                </div>
              ) : null}

              {isDealing ? (
                <div className="pointer-events-none absolute inset-0 z-[25]">
                  <div className="absolute left-1/2 top-[18.5%] -translate-x-1/2 desktop-landscape:top-[49%] desktop-landscape:-translate-y-1/2">
                    <div ref={deckAnchorRef} className="relative h-[50px] w-[36px] desktop-landscape:h-[42px] desktop-landscape:w-[30px]">
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-[0.58] [transform:translate3d(-1px,2px,0)_rotate(-5deg)] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-[0.78] [transform:translate3d(0,1px,0)_rotate(-2deg)] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                      <HiddenDealCard className="absolute left-1/2 top-1/2 origin-center opacity-100 [transform:translate3d(2px,-1px,0)_rotate(4deg)] motion-safe:animate-[deck-top-ready_1.1s_cubic-bezier(0.28,0.04,0.2,1)_infinite] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2" />
                    </div>
                  </div>

                  {dealFlightCards.map((card) => (
                    <div
                      key={card.id}
                      className="absolute left-0 top-0 opacity-0 will-change-[transform,opacity] animate-[deal-flight_380ms_cubic-bezier(0.22,0.64,0.2,1)_forwards] [&>div]:-translate-x-1/2 [&>div]:-translate-y-1/2 [&>div]:drop-shadow-[0_10px_16px_rgba(0,0,0,0.22)]"
                      style={{
                        left: `${card.startX}px`,
                        top: `${card.startY}px`,
                        animationDelay: `${card.delayMs}ms`,
                        animationDuration: `${card.durationMs}ms`,
                        zIndex: card.zIndex,
                        "--deal-x": `${card.deltaX}px`,
                        "--deal-y": `${card.deltaY}px`,
                        "--deal-mid-x": `${card.midX}px`,
                        "--deal-mid-y": `${card.midY}px`,
                        "--deal-mid-rotation": `${card.midRotation}deg`,
                        "--deal-rotation": `${card.rotation}deg`,
                      }}
                    >
                      <HiddenDealCard />
                    </div>
                  ))}
                </div>
              ) : null}

              {(tableSeats || []).map((seat) => (
                <Seat
                  key={seat.id}
                  seat={seat}
                  isUser={seat.isUser}
                  isRoundComplete={round?.status === "complete"}
                  turnClock={seat.isTurn && !isSideShowPauseActive ? turnClock : null}
                  roundStatus={round?.status}
                  winnerId={result?.winnerId || null}
                  sideShowResult={visibleSideShowResult}
                  dealtCount={isDealing ? (dealtCounts[seat.id] || 0) : 0}
                  cardsPerSeat={cardsPerSeat}
                  publicCardMode={variant?.publicCardMode || "none"}
                  registerCardAnchor={registerCardAnchor}
                  actionNotice={
                    seatActionNotice?.seatId === seat.id ? seatActionNotice.text : null
                  }
                />
              ))}

              <div
                className={`pointer-events-none absolute left-1/2 top-[48.6%] z-[29] flex -translate-x-1/2 -translate-y-1/2 flex-col items-center gap-1.5 ${
                  showSharedJokersTray ? "desktop-landscape:top-[56.5%]" : "desktop-landscape:top-[58%]"
                }`}
              >
                {showSharedJokersTray ? <SharedJokersTray sharedJokers={sharedJokers} desktopInline /> : null}
                <div
                  ref={potRef}
                  className={`text-center transition-opacity duration-[1200ms] ease-out ${
                    potCollected ? "opacity-0" : potTransferring ? "opacity-35" : "opacity-100"
                  }`}
                >
                  <span className="block text-[8px] font-black uppercase tracking-[0.16em] text-white/54">
                    Table Pot
                  </span>
                  <strong className={`mt-1 block font-black leading-none text-[#ffde83] transition-transform duration-300 ${
                    showSharedJokersTray
                      ? "text-[28px] sm:text-[32px] desktop-landscape:text-[24px]"
                      : "text-[28px] sm:text-[32px]"
                  }`}>
                    {formatLocalizedNumber(displayedPotAmount, currency, lang)}
                  </strong>
                </div>
              </div>

              {(potPayoutFlights.length > 0 || chipTransferFlights.length > 0) ? (
                <div className="pointer-events-none absolute inset-0 z-[35]">
                  {[...chipTransferFlights, ...potPayoutFlights].map((flight) => (
                    <div
                      key={flight.id}
                      className="absolute flex flex-col items-center gap-1 opacity-0 will-change-[transform,opacity] animate-[pot-flight_1800ms_cubic-bezier(0.33,0.08,0.18,1)_forwards]"
                      onAnimationEnd={() => {
                        setChipTransferFlights((current) =>
                          current.some((item) => item.id === flight.id)
                            ? current.filter((item) => item.id !== flight.id)
                            : current,
                        );
                        setPotPayoutFlights((current) =>
                          current.some((item) => item.id === flight.id)
                            ? current.filter((item) => item.id !== flight.id)
                            : current,
                        );
                      }}
                      style={{
                        left: `${flight.startX}px`,
                        top: `${flight.startY}px`,
                        animationDelay: `${flight.delayMs}ms`,
                        animationDuration: `${flight.durationMs}ms`,
                        "--pot-x": `${flight.deltaX}px`,
                        "--pot-y": `${flight.deltaY}px`,
                        "--pot-mid-x": `${flight.midX}px`,
                        "--pot-mid-y": `${flight.midY}px`,
                      }}
                    >
                      <Image
                        src="/newAssets/chip.webp"
                        alt=""
                        width={34}
                        height={30}
                        aria-hidden="true"
                        className="object-contain drop-shadow-[0_10px_16px_rgba(0,0,0,0.35)]"
                        style={{ width: flight.amountPrefix === "-" ? 28 : 34, height: "auto" }}
                      />
                      {flight.showAmount && flight.amount > 0 ? (
                        <strong className="whitespace-nowrap rounded-full border border-[rgba(255,222,131,0.45)] bg-[linear-gradient(180deg,rgba(40,24,8,0.92),rgba(18,10,4,0.96))] px-2.5 py-[3px] text-xs font-black tracking-[0.04em] text-[#ffde83] shadow-[0_10px_18px_rgba(0,0,0,0.28)]">
                          {flight.amountPrefix || "+"}{flight.amount.toLocaleString("en-IN")}
                        </strong>
                      ) : null}
                    </div>
                  ))}
                </div>
              ) : null}

              {showRoundCompleteOverlay ? (
                <div className="pointer-events-none fixed inset-x-0 bottom-0 z-[34] flex justify-center px-3 pb-[calc(env(safe-area-inset-bottom)+10px)] sm:px-4 sm:pb-4">
                  <div className="pointer-events-auto relative w-full max-w-[26rem] overflow-hidden rounded-[14px] border border-[#d8b15a]/38 bg-[#120709] text-left shadow-[0_18px_42px_rgba(0,0,0,0.78)]">
                    {/* Crisp top countdown bar */}
                    {!isPrivateMode ? (
                      <div className="h-[3px] w-full bg-white/8">
                        <div
                          className={`h-full transition-[width] duration-300 ease-linear ${
                            (nextRoundDecision?.secondsRemaining ?? 0) <= 3
                              ? "bg-[#e5534b]"
                              : "bg-[#d8a73c]"
                          }`}
                          style={{
                            width: `${Math.min(
                              100,
                              Math.max(0, ((nextRoundDecision?.millisecondsRemaining ?? 0) / 15000) * 100),
                            ).toFixed(1)}%`,
                          }}
                        />
                      </div>
                    ) : null}

                    <div className="px-4 py-3.5">
                      {potLimitReached && !isQueuedSpectator ? (
                        <div className="mb-2 text-[10px] font-bold uppercase tracking-[0.12em] text-[#f0c060]">
                          Pot limit reached
                        </div>
                      ) : null}

                      {/* Header row: title + compact numeric timer */}
                      <div className="flex items-start justify-between gap-3">
                        <div className="min-w-0">
                          <strong className="block text-[15px] font-extrabold leading-tight tracking-[-0.01em] text-[#fff6e3] sm:text-[16px]">
                            {isQueuedSpectator
                              ? (isPrivateMode ? "Waiting for next round" : "Joined for next round")
                              : isWinningViewer
                                ? (isPrivateMode && isHost ? "Start next round?" : "Play next round?")
                                : isPrivateMode && isHost
                                  ? "Start another round?"
                                  : "Play another round?"}
                          </strong>
                          <span className="mt-1 block text-[12.5px] font-medium leading-snug text-white/70">
                            {isQueuedSpectator
                              ? `You will be seated when the ${isPrivateMode ? "host starts" : "next"} round begins.`
                              : viewerReady
                                ? (isPrivateMode
                                    ? (isHost
                                        ? (canStartNextRound
                                            ? "Everyone is ready. Start when you want."
                                            : "Waiting for another player to join or get ready.")
                                        : "Ready. Waiting for the host to start.")
                                    : "You're in for the next round.")
                                : roundWinSummary}
                          </span>
                        </div>

                        <div
                          className={`shrink-0 rounded-[8px] border px-2.5 py-1 text-center tabular-nums ${
                            !isPrivateMode && (nextRoundDecision?.secondsRemaining ?? 0) <= 3
                              ? "border-[#e5534b]/45 bg-[#3d1212] text-[#ffaaa5]"
                              : "border-white/12 bg-white/[0.06] text-[#f5e3b3]"
                          }`}
                        >
                          <span className="block text-[13px] font-black leading-none">
                            {isPrivateMode
                              ? "—"
                              : `${nextRoundDecision?.secondsRemaining ?? 0}s`}
                          </span>
                        </div>
                      </div>

                      {/* Clean payout line (winners only, no nested pill) */}
                      {!isQueuedSpectator && isWinningViewer && finalPayout > 0 ? (
                        <div className="mt-3 flex items-center justify-between gap-2 border-t border-white/10 pt-2.5 text-[12px]">
                          <span className="font-medium text-white/60">
                            {finalPayout !== displayPotWinAmount
                              ? "Net payout (after commission)"
                              : "Final payout"}
                          </span>
                          <strong className="font-extrabold text-[#5ae082] tabular-nums">
                            +{formatCurrencyAmount(finalPayout, currency, lang)}
                          </strong>
                        </div>
                      ) : null}

                      {/* Actions */}
                      {isQueuedSpectator || (viewerReady && !showHostStartAction) ? (
                        <div className="mt-3 border-t border-white/10 pt-2.5 text-[11px] font-semibold text-white/58">
                          {isPrivateMode
                            ? "Waiting for host to start..."
                            : `Next round starts in ${nextRoundDecision?.secondsRemaining ?? 0}s`}
                        </div>
                      ) : (
                        <div className="mt-3.5 grid grid-cols-2 gap-2.5">
                          <button
                            type="button"
                            onClick={() => {
                              void handleNextRoundAccept();
                            }}
                            disabled={acting || (isPrivateMode && isHost && !canStartNextRound)}
                            className="inline-flex h-[42px] cursor-pointer items-center justify-center rounded-[10px] border border-[#5be082]/45 bg-[linear-gradient(180deg,#1f9f49_0%,#147232_100%)] px-4 text-[13px] font-extrabold uppercase tracking-[0.08em] text-white shadow-[inset_0_1px_0_rgba(255,255,255,0.22)] transition hover:brightness-110 active:translate-y-[1px] disabled:cursor-not-allowed disabled:opacity-45"
                          >
                            {isPrivateMode && isHost ? "Start" : "Play"}
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              void handleNextRoundDecline();
                            }}
                            disabled={acting}
                            className="inline-flex h-[42px] cursor-pointer items-center justify-center rounded-[10px] border border-white/14 bg-white/[0.08] px-4 text-[13px] font-extrabold uppercase tracking-[0.08em] text-white/85 transition hover:bg-white/[0.14] active:translate-y-[1px] disabled:cursor-not-allowed disabled:opacity-45"
                          >
                            No
                          </button>
                        </div>
                      )}
                    </div>
                  </div>
                </div>
              ) : null}
            </div>
          </div>
        </div>

        {(isStarting || isDealing) ? (
          <div className="pointer-events-none fixed inset-x-0 bottom-0 z-[32] flex justify-center px-4 pb-[calc(env(safe-area-inset-bottom)+12px)] sm:pb-5">
            <div className="flex w-[min(100%,20rem)] items-center gap-3 rounded-[18px] border border-white/15 bg-black/95 px-3.5 py-2.5 shadow-[0_18px_34px_rgba(0,0,0,0.5)] backdrop-blur-md">
              <div className="min-w-0 flex-1">
                <strong className="block text-[11px] font-black uppercase tracking-[0.18em] text-white/90">
                  {isStarting ? "Shuffling cards" : "Dealing clockwise"}
                </strong>
                <span className="mt-1 block truncate text-[11px] text-white/70">
                  {round?.message}
                </span>
                <div className="mt-2 h-[6px] overflow-hidden rounded-full bg-white/10">
                  <span
                    className="block h-full rounded-full bg-[linear-gradient(90deg,#ffd778_0%,#66f7d1_100%)]"
                    style={{ width: `${roundStatusProgress * 100}%` }}
                  />
                </div>
              </div>
              <div className="rounded-full border border-[#3be7de]/20 bg-black/25 px-2.5 py-1 text-[10px] font-black uppercase tracking-[0.16em] text-[#aafff3]">
                {isStarting ? `${roundStartClock?.secondsRemaining ?? 0}s` : `${Math.round(dealingProgress * 100)}%`}
              </div>
            </div>
          </div>
        ) : null}

        {pendingSideShow ? (
          <div className="fixed inset-x-0 top-[154px] z-[32] flex justify-center px-4 sm:top-[164px]">
            <div className="w-[min(calc(100vw-32px),15.5rem)] rounded-[14px] border border-[#ffffff12] bg-[linear-gradient(180deg,rgba(8,52,57,0.95),rgba(4,19,22,0.98))] px-3 py-2 shadow-[0_12px_22px_rgba(0,0,0,0.28)] backdrop-blur-md">
              <div className="mb-1.5 flex items-center justify-between gap-2">
                <span className="rounded-full border border-[#43d8cc]/22 bg-[#081c1f]/72 px-2 py-0.5 text-[8px] font-black uppercase tracking-[0.14em] text-[#abfff5]">
                  Side Show
                </span>
                {isRequesterWaiting ? (
                  <div className="rounded-full border border-white/12 bg-black/28 px-2 py-0.5 text-[8px] font-black uppercase tracking-[0.12em] text-white/78">
                    {pendingSideShowSeconds}s
                  </div>
                ) : null}
              </div>
              <div className="flex flex-col gap-2">
                <span className="text-[11px] font-semibold leading-snug text-white/82">
                  {isTargetPrompt
                    ? `${pendingSideShow.requesterName} requested a side show. ${autoAcceptSideshow ? "Accept" : "Accept or deny"} in ${pendingSideShowSeconds}s.`
                    : isRequesterWaiting
                      ? `Waiting for ${pendingSideShow.targetName} to respond to your side show request.`
                      : `${pendingSideShow.requesterName} requested a side show with ${pendingSideShow.targetName}.`}
                </span>
                {isTargetPrompt ? (
                  <div className="flex gap-1.5">
                    <ActionPillButton compact tone="green" disabled={acting} onClick={() => onAction("sideshow_accept")}>
                      Accept
                    </ActionPillButton>
                    {autoAcceptSideshow ? null : (
                      <ActionPillButton compact disabled={acting} onClick={() => onAction("sideshow_deny")}>
                        Deny
                      </ActionPillButton>
                    )}
                  </div>
                ) : null}
              </div>
            </div>
          </div>
        ) : visibleSideShowResult ? (
          <SideShowShowdown
            key={visibleSideShowResult.resolvedAt}
            sideShowResult={visibleSideShowResult}
            seats={tableSeats}
            viewerId={viewerSeat?.id || null}
            isRoundComplete={isComplete}
            onComplete={handleDismissSideShow}
          />
        ) : showOpponentSideShowPause ? (
          <div
            className="pointer-events-auto fixed inset-0 z-[52] flex items-center justify-center bg-black/28 px-4"
            role="status"
            aria-live="polite"
            aria-label="Side show in progress. Comparing cards."
          >
            <div className="w-full max-w-[290px] overflow-hidden rounded-[14px] border border-[#d8b15a]/40 bg-[#120709] text-center shadow-[0_18px_44px_rgba(0,0,0,0.72)]">
              <div className="h-[2px] w-full bg-[linear-gradient(90deg,transparent_0%,#d8a73c_50%,transparent_100%)]" />
              <div className="px-5 py-4">
                <div className="text-[10px] font-black uppercase tracking-[0.22em] text-[#e6bd60]">
                  Side Show
                </div>

                <div className="mt-3 flex items-center justify-center gap-3">
                  <span className="min-w-0 flex-1 truncate text-right text-[14px] font-extrabold text-[#fff6e3]">
                    {sideShowPause?.requesterName || "Player 1"}
                  </span>
                  <span className="shrink-0 text-[10px] font-black uppercase tracking-[0.16em] text-[#d8a73c]">
                    vs
                  </span>
                  <span className="min-w-0 flex-1 truncate text-left text-[14px] font-extrabold text-[#fff6e3]">
                    {sideShowPause?.targetName || "Player 2"}
                  </span>
                </div>

                <div className="mt-3 flex items-center justify-center gap-2 border-t border-white/10 pt-2.5 text-[11px] font-semibold text-white/62">
                  <span>Comparing cards</span>
                  <span className="inline-flex items-center gap-1" aria-hidden="true">
                    <span className="h-1 w-1 rounded-full bg-[#e6bd60] animate-pulse" />
                    <span className="h-1 w-1 rounded-full bg-[#e6bd60] animate-pulse [animation-delay:180ms]" />
                    <span className="h-1 w-1 rounded-full bg-[#e6bd60] animate-pulse [animation-delay:360ms]" />
                  </span>
                </div>
              </div>
            </div>
          </div>
        ) : showOpponentSideShowOutcome ? (
          <div
            className="pointer-events-none fixed inset-x-0 top-[20%] z-[51] flex justify-center px-4"
            role="status"
            aria-live="polite"
            aria-label={`${sideShowOutcome.winnerName} won the side show`}
          >
            <div className="w-full max-w-[260px] overflow-hidden rounded-[12px] border border-[#d8b15a]/45 bg-[#120709] text-center shadow-[0_14px_34px_rgba(0,0,0,0.72)]">
              <div className="h-[2px] w-full bg-[linear-gradient(90deg,transparent_0%,#d8a73c_50%,transparent_100%)]" />
              <div className="px-4 py-3">
                <div className="text-[9px] font-black uppercase tracking-[0.22em] text-[#e6bd60]">
                  Side Show
                </div>
                <strong className="mt-1.5 block truncate text-[15px] font-extrabold text-[#fff6e3]">
                  {sideShowOutcome.winnerName} won
                </strong>
                {sideShowOutcome.loserName ? (
                  <span className="mt-0.5 block truncate text-[11px] font-medium text-white/60">
                    {sideShowOutcome.loserName} packed
                  </span>
                ) : null}
              </div>
            </div>
          </div>
        ) : null}
        </div>
      </div>
    </section>
  );
}

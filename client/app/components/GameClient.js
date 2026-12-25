"use client";

import Image from "next/image";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import CasinoTable from "./CasinoTable";
import GameplaySoundController from "./GameplaySoundController";
import HomeIntroSound from "./HomeIntroSound";
import TableControls, { buildStakeControlState } from "./TableControls";
import CustomRoomModal from "./CustomRoomModal";
import { LowBalanceModal, TableStakeModal } from "./BootTierModals";
import { clearStoredPublicSession, useTeenPattiGame } from "../hooks/useTeenPattiGame";
import { clearStoredPrivateSession, readStoredPrivateSession, usePrivateRoom } from "../hooks/usePrivateRoom";
import { fetchPlatformProfile, fetchPublicLobbyConfig } from "../lib/api";
import {
  exitGame,
  formatCurrencyAmount,
  getPlatformLaunchContext,
  isSessionExpiredError,
  PLATFORM_LAUNCH_CONTEXT_STORAGE_KEY,
  PLATFORM_PROFILE_STORAGE_KEY,
  withLaunchQuery,
} from "../lib/platformLaunch";
import { unlockAudioFromGesture } from "../lib/audioUnlock";
import { rewritePlayerNamesInText, withDisplayNames } from "../lib/playerDisplayName";
import { DEFAULT_VARIANT_ID, VARIANT_OPTIONS } from "../lib/variants";

const menuActions = {
  public: "Opening Teen Patti game selection",
  history: "Opening round history",
  lucky: "Opening Lucky Cards",
  mini: "Opening mini games",
  trophy: "Opening rewards",
  settings: "Opening settings",
  buy: "Opening chip store",
};

const emptyTurnClock = {
  millisecondsRemaining: 0,
  secondsRemaining: 0,
  progress: 0,
  isCritical: false,
};

const emptyRoundStartClock = {
  millisecondsRemaining: 0,
  secondsRemaining: 0,
  progress: 0,
};

const emptyNextRoundDecision = {
  millisecondsRemaining: 0,
  secondsRemaining: 0,
  expired: false,
};

function getTurnClock(round, nowMs) {
  if (!round || round.status !== "active" || !round.turnDeadlineAt) {
    return emptyTurnClock;
  }

  const sideShowPauseEndsAtMs = round.sideShowPause?.active && round.sideShowPause?.endsAt
    ? new Date(round.sideShowPause.endsAt).getTime()
    : 0;
  if (sideShowPauseEndsAtMs > nowMs) {
    return emptyTurnClock;
  }

  const deadlineMs = new Date(round.turnDeadlineAt).getTime();
  const startedMs = round.turnStartedAt
    ? new Date(round.turnStartedAt).getTime()
    : deadlineMs - (round.turnDurationMs || 0);
  if (nowMs < startedMs) {
    return emptyTurnClock;
  }
  const totalDuration = Math.max(round.turnDurationMs || deadlineMs - startedMs || 0, 1);
  const millisecondsRemaining = Math.max(0, deadlineMs - nowMs);
  const elapsed = Math.max(0, nowMs - startedMs);

  return {
    millisecondsRemaining,
    secondsRemaining: Math.ceil(millisecondsRemaining / 1000),
    progress: Math.min(100, Math.max(0, (elapsed / totalDuration) * 100)),
    isCritical: millisecondsRemaining > 0 && millisecondsRemaining <= 5000,
  };
}

function getRoundStartClock(round, nowMs) {
  if (!round || round.status !== "starting" || !round.startCountdownEndsAt) {
    return emptyRoundStartClock;
  }

  const deadlineMs = new Date(round.startCountdownEndsAt).getTime();
  const startedMs = round.startCountdownStartedAt
    ? new Date(round.startCountdownStartedAt).getTime()
    : deadlineMs - 5000;
  const totalDuration = Math.max(deadlineMs - startedMs, 1);
  const millisecondsRemaining = Math.max(0, deadlineMs - nowMs);
  const elapsed = Math.max(0, nowMs - startedMs);

  return {
    millisecondsRemaining,
    secondsRemaining: Math.ceil(millisecondsRemaining / 1000),
    progress: Math.min(100, Math.max(0, (elapsed / totalDuration) * 100)),
  };
}

function getNextRoundDecision(round, nowMs) {
  if (!round || round.status !== "complete" || !round.nextRoundDecisionExpiresAt) {
    return emptyNextRoundDecision;
  }

  const deadlineMs = new Date(round.nextRoundDecisionExpiresAt).getTime();
  const millisecondsRemaining = Math.max(0, deadlineMs - nowMs);

  return {
    millisecondsRemaining,
    secondsRemaining: Math.ceil(millisecondsRemaining / 1000),
    expired: millisecondsRemaining === 0,
  };
}

// Visual seat indices follow clockwise seating from the viewer:
// 0 = bottom center (viewer), then 1 = left-lower, 2 = left-upper, 3 = right-upper, 4 = right-lower.
// Balance partial tables across both sides so one side is never left empty while the other has 2 seats.
const BALANCED_SEAT_SLOTS = {
  1: [0],
  2: [0, 2],
  3: [0, 2, 3],
  4: [0, 1, 2, 3],
  5: [0, 1, 2, 3, 4],
};

function rotateSeatsForViewer(seats = []) {
  if (!seats.length) {
    return [];
  }

  const viewerIndex = seats.findIndex((seat) => seat.isUser);
  const ordered =
    viewerIndex <= 0
      ? seats
      : seats.map((_, index) => seats[(viewerIndex + index) % seats.length]);
  const slots = BALANCED_SEAT_SLOTS[ordered.length];

  return ordered.map((seat, index) => ({
    ...seat,
    seatIndex: slots ? slots[index] : index,
  }));
}

function StatusBanner({ title, message, tone = "default", timerLabel = null }) {
  const toneClass = tone === "error"
    ? "border-[#ffb4b4]/24 bg-[linear-gradient(180deg,rgba(88,24,24,0.94),rgba(44,14,14,0.98))]"
    : "border-[#e8b53c]/35 bg-[linear-gradient(180deg,rgba(125,16,25,0.94),rgba(61,7,13,0.98))]";

  return (
    <div className={`mx-auto w-full max-w-xl rounded-[18px] border px-4 py-3 text-white shadow-[0_20px_42px_rgba(0,0,0,0.34)] backdrop-blur-md ${toneClass}`}>
      <div className="flex items-start justify-between gap-3">
        <strong className={`block text-xs font-black uppercase tracking-[0.16em] sm:text-sm ${
          tone === "error" ? "text-[#ffe0d6]" : "text-[#ffe6a0]"
        }`}>
          {title}
        </strong>
        {timerLabel ? (
          <span
            className="shrink-0 font-mono text-sm font-black tracking-[0.06em] text-[#ffe6a0] tabular-nums"
            aria-live="polite"
            aria-atomic="true"
          >
            {timerLabel}
          </span>
        ) : null}
      </div>
      <span className={`mt-1.5 block text-xs sm:text-sm ${
        tone === "error" ? "text-white/78" : "text-white/72"
      }`}>
        {message}
      </span>
    </div>
  );
}

function GameplayBackdrop() {
  return (
    <div className="absolute inset-0 bg-[linear-gradient(180deg,rgba(0,15,16,0.06),rgba(0,6,8,0.18)_68%,rgba(0,0,0,0.62))] md:hidden" />
  );
}

function TableGameplayShellBackdrop() {
  return (
    <div className="pointer-events-none absolute inset-0" aria-hidden="true">
      <div className="absolute inset-0 bg-[linear-gradient(180deg,rgba(0,15,16,0.06),rgba(0,6,8,0.18)_68%,rgba(0,0,0,0.62))]" />
    </div>
  );
}

const SHOW_LOBBY_EXTRA_MODES = false;

const LOBBY_MENU_OPTIONS = [
  ...(SHOW_LOBBY_EXTRA_MODES
    ? [
        {
          id: "custom_room",
          label: "Custom Room",
          hint: "Create or join with code",
        },
      ]
    : []),
  {
    id: "history",
    label: "Transaction History",
    hint: "Rounds, debits & credits",
  },
  {
    id: "rules",
    label: "How to Play",
    hint: "Variant rules overview",
  },
  {
    id: "refresh",
    label: "Refresh Balance",
    hint: "Sync wallet from platform",
  },
];

function LobbyMenuDropdown({ open, anchorRef, onSelect, onClose, hasCloseUrl = false }) {
  const panelRef = useRef(null);
  const [coords, setCoords] = useState({ top: 0, right: 0 });

  const options = hasCloseUrl
    ? [
        ...LOBBY_MENU_OPTIONS,
        {
          id: "exit_lobby",
          label: "Exit to Home",
          hint: "Return to operator lobby",
        },
      ]
    : LOBBY_MENU_OPTIONS;

  useEffect(() => {
    if (!open) {
      return undefined;
    }

    function updatePosition() {
      const anchor = anchorRef?.current;
      if (!anchor) {
        return;
      }
      const rect = anchor.getBoundingClientRect();
      setCoords({
        top: Math.round(rect.bottom + 8),
        right: Math.round(window.innerWidth - rect.right),
      });
    }

    updatePosition();
    window.addEventListener("resize", updatePosition);
    window.addEventListener("scroll", updatePosition, true);
    return () => {
      window.removeEventListener("resize", updatePosition);
      window.removeEventListener("scroll", updatePosition, true);
    };
  }, [open, anchorRef]);

  useEffect(() => {
    if (!open) {
      return undefined;
    }

    function handlePointer(event) {
      const target = event.target;
      if (
        panelRef.current?.contains(target) ||
        anchorRef?.current?.contains(target)
      ) {
        return;
      }
      onClose();
    }

    function handleKey(event) {
      if (event.key === "Escape") {
        onClose();
      }
    }

    // Defer so the opening click doesn't immediately close the menu.
    const timer = window.setTimeout(() => {
      document.addEventListener("pointerdown", handlePointer);
    }, 0);
    document.addEventListener("keydown", handleKey);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener("pointerdown", handlePointer);
      document.removeEventListener("keydown", handleKey);
    };
  }, [open, onClose, anchorRef]);

  if (!open) {
    return null;
  }

  return (
    <div
      className="fixed z-[80] grid min-w-[220px] gap-0.5 rounded-[16px] border border-[rgba(255,214,130,0.28)] bg-[linear-gradient(180deg,rgba(70,12,20,0.94),rgba(28,5,10,0.96))] p-2 shadow-[0_18px_40px_rgba(0,0,0,0.5)] backdrop-blur-[20px]"
      ref={panelRef}
      role="menu"
      aria-label="Lobby menu"
      style={{ top: `${coords.top}px`, right: `${coords.right}px` }}
    >
      {options.map((option) => (
        <button
          key={option.id}
          type="button"
          role="menuitem"
          className="grid w-full cursor-pointer gap-0.5 rounded-[12px] border-0 bg-transparent px-3 py-[11px] text-left text-[#fff4e4] transition-colors duration-150 hover:bg-[rgba(255,214,150,0.1)]"
          onClick={() => onSelect(option.id)}
        >
          <strong className="text-[13px] font-medium tracking-[0.01em] md:font-bold">{option.label}</strong>
          <span className="text-[11px] font-medium text-[rgba(255,236,210,0.68)]">{option.hint}</span>
        </button>
      ))}
    </div>
  );
}

function LobbyRulesModal({ open, onClose }) {
  if (!open) {
    return null;
  }

  return (
    <div className="fixed inset-0 z-40 grid place-items-center p-[clamp(12px,4vw,24px)]" role="dialog" aria-modal="true" aria-label="How to play">
      <button
        type="button"
        className="absolute inset-0 cursor-pointer border-0 bg-[rgba(6,1,3,0.72)] backdrop-blur-[4px]"
        onClick={onClose}
        aria-label="Close rules"
      />
      <div className="relative z-[1] max-h-[min(78dvh,560px)] w-[min(100%,440px)] overflow-auto rounded-[20px] border border-[rgba(255,214,130,0.28)] bg-[linear-gradient(165deg,rgba(90,16,24,0.96),rgba(28,5,10,0.98))] px-[18px] pb-[18px] pt-5 text-[#fff4e4] shadow-[0_28px_56px_rgba(0,0,0,0.55)]">
        <header className="mb-2.5 flex items-center justify-between gap-3">
          <h2 className="m-0 font-[family-name:var(--font-display)] text-[clamp(1.15rem,4vw,1.4rem)] font-extrabold tracking-[-0.02em] text-[#ffe9b0]">
            How to Play
          </h2>
          <button
            type="button"
            className="grid h-[34px] w-[34px] cursor-pointer place-items-center rounded-full border border-[rgba(232,181,60,0.45)] bg-[rgba(12,2,5,0.45)] text-[22px] leading-none text-[#ffe9b0] transition-colors duration-150 hover:bg-[rgba(255,214,150,0.12)]"
            onClick={onClose}
            aria-label="Close"
          >
            ×
          </button>
        </header>
        <p className="mb-3.5 mt-0 text-[13px] leading-normal text-[rgba(255,236,210,0.68)]">
          Pick a table variant below. Classic Teen Patti is the default; others change jokers or win conditions.
        </p>
        <ul className="m-0 grid list-none gap-2 p-0">
          {VARIANT_OPTIONS.map((variant) => (
            <li
              key={variant.id}
              className="grid gap-[3px] rounded-[14px] border border-[rgba(232,181,60,0.18)] bg-[rgba(12,2,5,0.35)] px-3 py-[11px]"
            >
              <strong className="text-sm font-bold text-[#ffe9b0]">{variant.label}</strong>
              <span className="text-xs leading-[1.45] text-[rgba(255,236,210,0.68)]">{variant.summary}</span>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}

function SessionExpiredModal({ open, message, closeUrl }) {
  const dialogRef = useRef(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!open || !dialog) return;
    dialog.showModal();
    return () => {
      if (dialog.open) dialog.close();
    };
  }, [open]);

  if (!open) {
    return null;
  }

  return (
    <dialog
      ref={dialogRef}
      className="fixed inset-0 z-[90] m-0 h-full max-h-none w-full max-w-none overflow-y-auto border-0 bg-transparent p-5 open:grid open:place-items-center backdrop:bg-[rgba(4,8,12,0.72)] backdrop:backdrop-blur-[6px]"
      aria-labelledby="session-expired-title"
      aria-describedby="session-expired-copy"
      onCancel={(event) => {
        event.preventDefault();
      }}
    >
      <div className="relative z-[1] w-[min(100%,360px)] rounded-[22px] border border-[rgba(240,221,179,0.22)] bg-[linear-gradient(180deg,rgba(12,36,40,0.98),rgba(5,16,20,0.99))] px-5 pb-[18px] pt-[22px] text-[#fff6e8] shadow-[0_24px_48px_rgba(0,0,0,0.45)]">
        <header className="mb-2.5">
          <h2 id="session-expired-title" className="m-0 font-[family-name:var(--font-display)] text-[clamp(1.2rem,4vw,1.45rem)] font-extrabold tracking-[0.04em] text-[#ffe9b0]">
            Session Expired
          </h2>
        </header>
        <p id="session-expired-copy" className="mb-[18px] mt-0 text-sm leading-normal text-[rgba(255,244,221,0.82)]">
          {message || "Your game session is invalid or has expired. Wagering has been paused."}
        </p>
        <div className="grid grid-cols-2 gap-2.5">
          <button
            type="button"
            className="min-h-[46px] cursor-pointer rounded-full border border-[rgba(255,180,140,0.34)] bg-[linear-gradient(180deg,rgba(92,24,28,0.94),rgba(42,8,12,0.98))] text-xs font-black uppercase tracking-[0.12em] text-[#ffe6c8] transition duration-150 hover:border-[rgba(255,206,150,0.5)] hover:bg-[linear-gradient(180deg,rgba(112,30,34,0.96),rgba(52,10,14,0.98))] focus-visible:outline-2 focus-visible:outline-offset-[3px] focus-visible:outline-[#ffe9b0] active:translate-y-[1px] disabled:cursor-default disabled:opacity-70"
            onClick={() => exitGame(closeUrl)}
          >
            {closeUrl ? "Return to Lobby" : "Close Game"}
          </button>
        </div>
      </div>
    </dialog>
  );
}

function LeaveTableConfirmModal({ open, onCancel, onConfirm, confirming, error }) {
  const dialogRef = useRef(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!open || !dialog) return;
    const previousFocus = document.activeElement;
    dialog.showModal();
    return () => {
      dialog.close();
      if (previousFocus?.isConnected) previousFocus.focus();
    };
  }, [open]);

  if (!open) {
    return null;
  }

  return (
    <dialog
      ref={dialogRef}
      className="fixed inset-0 z-[90] m-0 h-full max-h-none w-full max-w-none overflow-y-auto border-0 bg-transparent p-5 open:grid open:place-items-center backdrop:bg-[rgba(4,8,12,0.72)] backdrop:backdrop-blur-[6px]"
      aria-labelledby="leave-confirm-title"
      aria-describedby="leave-confirm-copy"
      aria-busy={confirming}
      onCancel={(event) => {
        event.preventDefault();
        if (!confirming) onCancel();
      }}
      onClick={(event) => {
        if (event.target === event.currentTarget && !confirming) onCancel();
      }}
    >
      <div className="relative z-[1] w-[min(100%,360px)] rounded-[22px] border border-[rgba(240,221,179,0.22)] bg-[linear-gradient(180deg,rgba(12,36,40,0.98),rgba(5,16,20,0.99))] px-5 pb-[18px] pt-[22px] text-[#fff6e8] shadow-[0_24px_48px_rgba(0,0,0,0.45)]">
        <header className="mb-2.5">
          <h2 id="leave-confirm-title" className="m-0 font-[family-name:var(--font-display)] text-[clamp(1.2rem,4vw,1.45rem)] font-extrabold tracking-[0.04em] text-[#ffe9b0]">
            Leave Table?
          </h2>
        </header>
        <p id="leave-confirm-copy" className="mb-[18px] mt-0 text-sm leading-normal text-[rgba(255,244,221,0.82)]">
          Going back will leave this table and forfeit the current round. Are you sure you want to exit?
        </p>
        {error ? <p className="mb-[18px] mt-0 text-sm leading-normal text-[#ffb4b4]" role="alert">{error}</p> : null}
        <div className="grid grid-cols-2 gap-2.5">
          <button
            type="button"
            className="min-h-[46px] cursor-pointer rounded-full border border-[rgba(240,221,179,0.28)] bg-[linear-gradient(180deg,rgba(255,255,255,0.1),rgba(255,255,255,0.04))] text-xs font-black uppercase tracking-[0.12em] text-[#ffe9b0] transition duration-150 hover:enabled:border-[rgba(240,221,179,0.46)] hover:enabled:bg-[linear-gradient(180deg,rgba(255,255,255,0.14),rgba(255,255,255,0.06))] focus-visible:outline-2 focus-visible:outline-offset-[3px] focus-visible:outline-[#ffe9b0] active:enabled:translate-y-[1px] disabled:cursor-default disabled:opacity-70"
            onClick={onCancel}
            disabled={confirming}
          >
            Stay
          </button>
          <button
            type="button"
            className="min-h-[46px] cursor-pointer rounded-full border border-[rgba(255,180,140,0.34)] bg-[linear-gradient(180deg,rgba(92,24,28,0.94),rgba(42,8,12,0.98))] text-xs font-black uppercase tracking-[0.12em] text-[#ffe6c8] transition duration-150 hover:enabled:border-[rgba(255,206,150,0.5)] hover:enabled:bg-[linear-gradient(180deg,rgba(112,30,34,0.96),rgba(52,10,14,0.98))] focus-visible:outline-2 focus-visible:outline-offset-[3px] focus-visible:outline-[#ffe9b0] active:enabled:translate-y-[1px] disabled:cursor-default disabled:opacity-70"
            onClick={onConfirm}
            disabled={confirming}
          >
            {confirming ? "Leaving..." : "Leave"}
          </button>
        </div>
      </div>
    </dialog>
  );
}

function TableGameplayBackdrop({ className = "" }) {
  return (
    <div
      className={`pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_50%_18%,rgba(59,231,222,0.1),transparent_46%),linear-gradient(180deg,rgba(0,15,16,0.2),rgba(0,6,8,0.6)_62%,rgba(0,0,0,0.9))] ${className}`}
      aria-hidden="true"
    />
  );
}

function formatMatchmakingTimer(totalSeconds) {
  const safeSeconds = Math.max(0, Math.floor(totalSeconds));
  const minutes = Math.floor(safeSeconds / 60);
  const seconds = safeSeconds % 60;
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`;
}

function useElapsedMatchmakingSeconds() {
  const [elapsedSeconds, setElapsedSeconds] = useState(0);

  useEffect(() => {
    const startedAt = Date.now();
    const timer = window.setInterval(() => {
      setElapsedSeconds(Math.floor((Date.now() - startedAt) / 1000));
    }, 250);
    return () => window.clearInterval(timer);
  }, []);

  return elapsedSeconds;
}

function PublicTableJoiningScreen({ message, mode = "matchmaking", onExitLobby }) {
  const elapsedSeconds = useElapsedMatchmakingSeconds();
  const timerLabel = formatMatchmakingTimer(elapsedSeconds);
  const progressPercent = mode === "matchmaking"
    ? Math.min(92, 18 + elapsedSeconds * 8)
    : 54;
  const isSync = mode === "sync";
  const ring = 2 * Math.PI * 54;

  return (
    <section className="relative z-[1] flex min-h-dvh w-full overflow-hidden bg-[radial-gradient(ellipse_80%_55%_at_50%_-10%,#8b1520_0%,transparent_58%),radial-gradient(ellipse_70%_50%_at_100%_100%,rgba(240,58,45,0.22),transparent_48%),radial-gradient(ellipse_60%_40%_at_0%_80%,rgba(160,20,30,0.35),transparent_45%),linear-gradient(180deg,#2a070c_0%,#140306_55%,#0a0204_100%)] text-[#fff4e8]">
      <div className="relative h-dvh w-full max-w-full overflow-hidden">
        <div className="pointer-events-none absolute inset-0 overflow-hidden" aria-hidden="true">
          <span className="absolute left-[12%] top-[8%] h-[min(42vw,280px)] w-[min(42vw,280px)] rounded-full bg-[rgba(240,58,45,0.45)] opacity-55 blur-[48px] motion-safe:animate-[joining-orb_9s_ease-in-out_infinite]" />
          <span className="absolute bottom-[18%] right-[6%] h-[min(48vw,320px)] w-[min(48vw,320px)] rounded-full bg-[rgba(239,194,78,0.18)] opacity-55 blur-[48px] motion-safe:animate-[joining-orb_9s_ease-in-out_-3s_infinite]" />
          <span className="absolute -bottom-[8%] left-[40%] h-[min(56vw,360px)] w-[min(56vw,360px)] rounded-full bg-[rgba(167,20,19,0.5)] opacity-55 blur-[48px] motion-safe:animate-[joining-orb_9s_ease-in-out_-5.5s_infinite]" />
        </div>

        <div className="relative z-[1] flex h-full items-center justify-center px-[clamp(16px,4vw,32px)] pb-[max(20px,env(safe-area-inset-bottom))] pt-[max(20px,env(safe-area-inset-top))] short-screen:items-start short-screen:overflow-y-auto short-screen:overscroll-y-contain">
          <div className="flex w-full max-w-[36rem] flex-col items-center text-center motion-safe:animate-[joining-rise_0.7s_cubic-bezier(0.22,1,0.36,1)_both] md:max-w-[40rem]">
            <div className="mb-[clamp(18px,4vh,28px)] inline-flex items-center gap-2 rounded-full border border-white/14 bg-white/[0.07] px-3.5 py-2 text-[11px] font-bold uppercase tracking-[0.14em] text-[rgba(255,236,210,0.9)] backdrop-blur-[14px] short-screen:mb-3.5">
              <span className="h-[7px] w-[7px] rounded-full bg-[#ff5a4a] shadow-[0_0_0_4px_rgba(255,90,74,0.18),0_0_16px_rgba(255,90,74,0.7)] motion-safe:animate-[joining-pulse_1.8s_ease-in-out_infinite]" />
              {isSync ? "Syncing session" : "Public table"}
            </div>

            <div className="relative mb-[clamp(18px,4vh,28px)] short-screen:mb-3.5" aria-live="polite" aria-atomic="true">
              <div className="relative h-[clamp(190px,48vw,230px)] w-[clamp(190px,48vw,230px)] short-screen:h-[160px] short-screen:w-[160px]">
                <svg className="pointer-events-none absolute inset-0 z-[2] h-full w-full -rotate-90" viewBox="0 0 140 140" aria-hidden="true">
                  <defs>
                    <linearGradient id="joiningRingGrad" x1="0%" y1="0%" x2="100%" y2="100%">
                      <stop offset="0%" stopColor="#ff8a72" />
                      <stop offset="55%" stopColor="#f03a2d" />
                      <stop offset="100%" stopColor="#efc24e" />
                    </linearGradient>
                  </defs>
                  <circle
                    className="fill-none stroke-[rgba(255,255,255,0.12)] stroke-[5]"
                    cx="70"
                    cy="70"
                    r="54"
                    fill="none"
                  />
                  <circle
                    className="fill-none stroke-[5] [stroke-linecap:round] transition-[stroke-dashoffset] duration-[350ms] ease-out drop-shadow-[0_0_10px_rgba(255,90,74,0.55)]"
                    cx="70"
                    cy="70"
                    r="54"
                    fill="none"
                    stroke="url(#joiningRingGrad)"
                    style={{
                      strokeDasharray: `${ring}`,
                      strokeDashoffset: `${ring * (1 - progressPercent / 100)}`,
                    }}
                  />
                </svg>

                <div className="pointer-events-none absolute inset-[8%] z-[1] rounded-full border-2 border-transparent border-r-[rgba(255,107,90,0.35)] border-t-[rgba(255,214,120,0.85)] motion-safe:animate-[joining-spin_1.15s_linear_infinite]" aria-hidden="true" />

                <div className="absolute inset-[14%] z-[3] flex flex-col items-center justify-center gap-1 rounded-full border border-[rgba(255,220,170,0.18)] bg-[radial-gradient(circle_at_50%_30%,rgba(255,90,74,0.2),transparent_55%),linear-gradient(160deg,rgba(90,14,22,0.95),rgba(28,6,10,0.98))] shadow-[inset_0_1px_0_rgba(255,255,255,0.14),inset_0_-12px_24px_rgba(0,0,0,0.28),0_16px_36px_rgba(0,0,0,0.4)]">
                  <span className="mb-0.5 flex h-[clamp(26px,5.8vw,36px)] items-center justify-center" aria-hidden="true">
                    <Image
                      src="/newAssets/bg-remo-cards-Photoroom.webp"
                      alt=""
                      width={52}
                      height={48}
                      sizes="(max-width: 480px) 40px, 52px"
                      className="h-[clamp(26px,5.8vw,36px)] w-auto max-w-[clamp(54px,14vw,74px)] object-contain drop-shadow-[0_3px_8px_rgba(0,0,0,0.45)]"
                    />
                  </span>
                  <span className="text-[9px] font-bold uppercase tracking-[0.16em] text-[rgba(255,230,200,0.62)]">
                    {isSync ? "Please wait" : "Search time"}
                  </span>
                  <strong className="font-mono text-[clamp(1.7rem,6.5vw,2.15rem)] font-extrabold leading-none tracking-[0.04em] text-[#ffe7b0] tabular-nums [text-shadow:0_0_24px_rgba(239,194,78,0.4)]">
                    {isSync ? "--:--" : timerLabel}
                  </strong>
                  <span className="mt-0.5 text-[11px] font-bold tracking-[0.06em] text-[rgba(255,150,130,0.9)]">{Math.round(progressPercent)}%</span>
                </div>
              </div>
            </div>

            <h1 className="m-0 text-[clamp(1.55rem,5.5vw,2.05rem)] font-extrabold leading-[1.15] tracking-[-0.03em] text-[#fff7ec]">
              {isSync ? "Loading table" : "Finding your table"}
            </h1>
            <p className="mt-3.5 mb-0 w-full max-w-[min(100%,36rem)] text-[clamp(1.2rem,4vw,1.45rem)] font-semibold leading-normal text-[rgba(255,236,214,0.86)]">{message}</p>

            <ol className="mt-[clamp(20px,4vh,28px)] mb-0 flex w-full list-none items-stretch justify-center gap-2 p-0 short-screen:mt-3.5">
              <li className="inline-flex min-w-0 flex-1 items-center justify-center gap-2.5 rounded-[16px] border border-[rgba(255,107,90,0.4)] bg-[rgba(240,58,45,0.16)] px-3 py-3.5 text-[clamp(0.95rem,2.8vw,1.1rem)] font-bold tracking-[0.04em] text-[#ffd2c8] transition-colors duration-[250ms] tiny-phone:flex-col tiny-phone:gap-1.5 tiny-phone:px-1.5 tiny-phone:py-3 tiny-phone:text-[0.9rem]">
                <span className="grid h-[26px] w-[26px] place-items-center rounded-full bg-[linear-gradient(180deg,#ff6b5a,#c61d1a)] text-[0.85rem] font-extrabold text-white shadow-[0_0_12px_rgba(255,107,90,0.45)]">1</span>
                {isSync ? "Recover" : "Seat"}
              </li>
              <li className={`inline-flex min-w-0 flex-1 items-center justify-center gap-2.5 rounded-[16px] border px-3 py-3.5 text-[clamp(0.95rem,2.8vw,1.1rem)] font-bold tracking-[0.04em] transition-colors duration-[250ms] tiny-phone:flex-col tiny-phone:gap-1.5 tiny-phone:px-1.5 tiny-phone:py-3 tiny-phone:text-[0.9rem] ${progressPercent > 40 ? "border-[rgba(255,107,90,0.4)] bg-[rgba(240,58,45,0.16)] text-[#ffd2c8]" : "border-white/10 bg-white/[0.04] text-[rgba(255,236,214,0.42)]"}`}>
                <span className={`grid h-[26px] w-[26px] place-items-center rounded-full text-[0.85rem] font-extrabold ${progressPercent > 40 ? "bg-[linear-gradient(180deg,#ff6b5a,#c61d1a)] text-white shadow-[0_0_12px_rgba(255,107,90,0.45)]" : "bg-white/[0.08] text-[rgba(255,236,214,0.55)]"}`}>2</span>
                {isSync ? "Sync" : "Match"}
              </li>
              <li className={`inline-flex min-w-0 flex-1 items-center justify-center gap-2.5 rounded-[16px] border px-3 py-3.5 text-[clamp(0.95rem,2.8vw,1.1rem)] font-bold tracking-[0.04em] transition-colors duration-[250ms] tiny-phone:flex-col tiny-phone:gap-1.5 tiny-phone:px-1.5 tiny-phone:py-3 tiny-phone:text-[0.9rem] ${progressPercent > 75 ? "border-[rgba(255,107,90,0.4)] bg-[rgba(240,58,45,0.16)] text-[#ffd2c8]" : "border-white/10 bg-white/[0.04] text-[rgba(255,236,214,0.42)]"}`}>
                <span className={`grid h-[26px] w-[26px] place-items-center rounded-full text-[0.85rem] font-extrabold ${progressPercent > 75 ? "bg-[linear-gradient(180deg,#ff6b5a,#c61d1a)] text-white shadow-[0_0_12px_rgba(255,107,90,0.45)]" : "bg-white/[0.08] text-[rgba(255,236,214,0.55)]"}`}>3</span>
                Ready
              </li>
            </ol>

            <p className="mt-[clamp(16px,3vh,22px)] mb-0 text-[clamp(0.75rem,2.3vw,0.84rem)] leading-[1.45] text-[rgba(255,230,180,0.5)]">
              {isSync
                ? "Your table will reopen automatically."
                : `Searching ${timerLabel} · opens when a seat is ready`}
            </p>

            {typeof onExitLobby === "function" ? (
              <div className="mt-[clamp(18px,3.5vh,28px)] flex w-full justify-center">
                <button
                  type="button"
                  className="min-w-[min(100%,220px)] cursor-pointer rounded-full border border-[rgba(255,180,140,0.4)] bg-[linear-gradient(180deg,rgba(92,24,28,0.96),rgba(42,8,12,0.98))] px-[22px] py-3 text-xs font-black uppercase tracking-[0.14em] text-[#ffe6c8] shadow-[0_14px_28px_rgba(0,0,0,0.32)] transition duration-150 hover:border-[rgba(255,206,150,0.55)] hover:bg-[linear-gradient(180deg,rgba(112,30,34,0.98),rgba(52,10,14,0.98))] active:translate-y-[1px]"
                  onClick={onExitLobby}
                >
                  Exit Lobby
                </button>
              </div>
            ) : null}
          </div>
        </div>
      </div>
    </section>
  );
}

function HomeHeaderIcon({ type }) {
  if (type === "bell") {
    return (
      <svg viewBox="0 0 24 24" aria-hidden="true" className="h-7 w-7">
        <path
          d="M12 3.2a4.2 4.2 0 0 0-4.2 4.2v1.3c0 .9-.3 1.8-.8 2.5l-1.5 2a2 2 0 0 0 1.6 3.2h9.8a2 2 0 0 0 1.6-3.2l-1.5-2a4.2 4.2 0 0 1-.8-2.5V7.4A4.2 4.2 0 0 0 12 3.2Z"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
        <path
          d="M10.2 18.3a1.8 1.8 0 0 0 3.6 0"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
        />
      </svg>
    );
  }

  return (
      <Image
        src="/newAssets/settingsButton.webp"
        alt=""
        width={30}
        height={30}
        className="h-7 w-7"
        aria-hidden="true"
      />
    );
  }

const VARIANT_CARD_CONFIG = {
  classic: {
    badge: "Most Popular",
    shortRule: "Classic 3-Card Rules",
    surface:
      "bg-[radial-gradient(circle_at_50%_22%,rgba(255,196,82,0.34)_0%,transparent_54%),linear-gradient(165deg,#a3152a_0%,#630918_50%,#2b030a_100%)]",
    border: "border-[#ffd978]/65 hover:border-[#fff0a8]",
    badgeTone: "border-[#ffe48f]/65 bg-[linear-gradient(180deg,rgba(255,214,96,0.35),rgba(176,102,12,0.45))] text-[#fff4c4]",
    ctaTone:
      "border-[#fff0b3]/85 bg-[linear-gradient(180deg,#ffea92_0%,#edb438_55%,#c47d10_100%)] text-[#261002] shadow-[inset_0_1px_1px_rgba(255,255,255,0.7),0_8px_18px_rgba(0,0,0,0.45)]",
    halo: "bg-[#ffbf47]/35",
    sheenDelay: "after:[animation-delay:0s]",
    gridClass: "col-span-2 sm:col-span-1",
    cards: [
      { rank: "A", suit: "♠", tone: "black", angle: -18, x: -24, y: 6 },
      { rank: "A", suit: "♥", tone: "red", angle: 0, x: 0, y: -2 },
      { rank: "A", suit: "♦", tone: "red", angle: 18, x: 24, y: 6 },
    ],
  },
  ak47: {
    badge: "Wildcards",
    shortRule: "A · K · 4 · 7 Are Jokers",
    surface:
      "bg-[radial-gradient(circle_at_50%_22%,rgba(255,204,77,0.36)_0%,transparent_54%),linear-gradient(165deg,#b44c0c_0%,#692307_50%,#2c0c03_100%)]",
    border: "border-[#ffbe61]/60 hover:border-[#ffe59e]",
    badgeTone: "border-[#ffd27d]/60 bg-[rgba(255,168,48,0.28)] text-[#ffebc2]",
    ctaTone:
      "border-[#ffe0a3]/70 bg-[linear-gradient(180deg,#ffcb63_0%,#db7c16_58%,#9e4806_100%)] text-[#260e02] shadow-[inset_0_1px_1px_rgba(255,255,255,0.55),0_8px_18px_rgba(0,0,0,0.45)]",
    halo: "bg-[#ff9830]/35",
    sheenDelay: "after:[animation-delay:1.1s]",
    gridClass: "col-span-1",
    cards: [
      { rank: "A", suit: "♠", tone: "gold", angle: -21, x: -30, y: 8 },
      { rank: "K", suit: "♥", tone: "red", angle: -7, x: -10, y: 0 },
      { rank: "4", suit: "♣", tone: "black", angle: 7, x: 10, y: 0 },
      { rank: "7", suit: "♦", tone: "gold", angle: 21, x: 30, y: 8 },
    ],
  },
  muflis: {
    badge: "Lowball",
    shortRule: "Lowest Hand Wins Pot",
    surface:
      "bg-[radial-gradient(circle_at_50%_22%,rgba(74,242,168,0.28)_0%,transparent_54%),linear-gradient(165deg,#0f7b4f_0%,#08432b_50%,#031f14_100%)]",
    border: "border-[#66ebb4]/55 hover:border-[#b2ffdf]",
    badgeTone: "border-[#78f5c2]/55 bg-[rgba(40,214,142,0.24)] text-[#d2ffec]",
    ctaTone:
      "border-[#a3ffda]/65 bg-[linear-gradient(180deg,#4be6a3_0%,#1ca86b_58%,#0d6e43_100%)] text-[#042415] shadow-[inset_0_1px_1px_rgba(255,255,255,0.5),0_8px_18px_rgba(0,0,0,0.45)]",
    halo: "bg-[#34e095]/30",
    sheenDelay: "after:[animation-delay:2.2s]",
    gridClass: "col-span-1",
    cards: [
      { rank: "2", suit: "♣", tone: "black", angle: -18, x: -24, y: 6 },
      { rank: "3", suit: "♦", tone: "red", angle: 0, x: 0, y: -2 },
      { rank: "5", suit: "♠", tone: "black", angle: 18, x: 24, y: 6 },
    ],
  },
  flipper: {
    badge: "4 Cards",
    shortRule: "Blue Reserve Jokers",
    surface:
      "bg-[radial-gradient(circle_at_50%_22%,rgba(86,184,255,0.34)_0%,transparent_54%),linear-gradient(165deg,#1758b5_0%,#0b2c63_50%,#04122d_100%)]",
    border: "border-[#7cc4ff]/58 hover:border-[#c4e6ff]",
    badgeTone: "border-[#8cd0ff]/55 bg-[rgba(58,158,255,0.26)] text-[#d9efff]",
    ctaTone:
      "border-[#b5e0ff]/70 bg-[linear-gradient(180deg,#64bdff_0%,#247ce0_58%,#104c9c_100%)] text-[#041630] shadow-[inset_0_1px_1px_rgba(255,255,255,0.55),0_8px_18px_rgba(0,0,0,0.45)]",
    halo: "bg-[#4aa8ff]/34",
    sheenDelay: "after:[animation-delay:3.3s]",
    gridClass: "col-span-1",
    cards: [
      { rank: "Q", suit: "♥", tone: "red", angle: -20, x: -28, y: 8 },
      { rank: "J", suit: "♠", tone: "black", angle: -7, x: -9, y: 0 },
      { rank: "9", suit: "♦", tone: "red", angle: 7, x: 9, y: 0 },
      { rank: "★", suit: "♠", tone: "flipper", angle: 20, x: 28, y: 8 },
    ],
  },
  jhandu: {
    badge: "Shared Joker",
    shortRule: "Cycle-Unlocked Jokers",
    surface:
      "bg-[radial-gradient(circle_at_50%_22%,rgba(202,118,255,0.34)_0%,transparent_54%),linear-gradient(165deg,#6f1e9c_0%,#3a0d57_50%,#190429_100%)]",
    border: "border-[#d896ff]/58 hover:border-[#f0d1ff]",
    badgeTone: "border-[#e0a8ff]/55 bg-[rgba(178,92,255,0.28)] text-[#f4e0ff]",
    ctaTone:
      "border-[#f0d1ff]/70 bg-[linear-gradient(180deg,#d890ff_0%,#9b3be0_58%,#63179c_100%)] text-[#ffffff] shadow-[inset_0_1px_1px_rgba(255,255,255,0.45),0_8px_18px_rgba(0,0,0,0.45)]",
    halo: "bg-[#c46eff]/34",
    sheenDelay: "after:[animation-delay:4.4s]",
    gridClass: "col-span-1",
    cards: [
      { rank: "K", suit: "♣", tone: "black", angle: -18, x: -24, y: 6 },
      { rank: "J", suit: "♦", tone: "joker", angle: 0, x: 0, y: -2 },
      { rank: "10", suit: "♥", tone: "red", angle: 18, x: 24, y: 6 },
    ],
  },
};

function VariantPosterHand({ cards = [], haloClass = "" }) {
  return (
    <div className="relative mx-auto my-2 flex h-[96px] w-[132px] items-center justify-center select-none sm:h-[104px]" aria-hidden="true">
      <span
        className={`pointer-events-none absolute left-1/2 top-1/2 h-20 w-24 -translate-x-1/2 -translate-y-1/2 rounded-full blur-2xl ${haloClass}`}
      />
      {cards.map((card, i) => {
        const cardSurface =
          card.tone === "flipper"
            ? "border-[1.5px] border-[#78caff] bg-[linear-gradient(180deg,#2275cf_0%,#0c386e_58%,#04182e_100%)] text-white"
            : card.tone === "joker"
              ? "border-[1.5px] border-[#66f2e2] bg-[linear-gradient(180deg,#e4fffc_0%,#8cf0e4_100%)] text-[#053436]"
              : card.tone === "gold"
                ? "border-[1.5px] border-[#ffd86b] bg-[linear-gradient(180deg,#fff9de_0%,#f7cf63_100%)] text-[#3a1d00]"
                : "border border-white/90 bg-[linear-gradient(180deg,#ffffff_0%,#f6ecdd_100%)]";
        const inkColor =
          card.tone === "flipper"
            ? "text-white"
            : card.tone === "joker"
              ? "text-[#053436]"
              : card.tone === "gold"
                ? "text-[#3a1d00]"
                : card.tone === "red"
                  ? "text-[#d1142f]"
                  : "text-[#141414]";

        return (
          <span
            key={`${card.rank}-${card.suit}-${i}`}
            className={`absolute left-1/2 top-1/2 flex h-[78px] w-[54px] origin-bottom flex-col justify-between rounded-[8px] p-[4px] shadow-[0_12px_22px_rgba(0,0,0,0.55)] motion-safe:transition-transform motion-safe:duration-300 motion-safe:ease-out ${cardSurface} ${inkColor}`}
            style={{
              transform: `translate(calc(-50% + ${card.x}px), calc(-50% + ${card.y}px)) rotate(${card.angle}deg)`,
              zIndex: i + 1,
            }}
          >
            <span className="flex flex-col items-start leading-none">
              <span className="text-[11px] font-black tracking-tight">{card.rank}</span>
              <span className="text-[9px] leading-none">{card.suit}</span>
            </span>
            <span className="pointer-events-none absolute inset-0 flex items-center justify-center text-[20px] leading-none">
              {card.suit}
            </span>
          </span>
        );
      })}
    </div>
  );
}

function randomIntInRange(min, max) {
  return min + Math.floor(Math.random() * (max - min + 1));
}

function generateVariantLiveStats(variants) {
  const next = {};
  variants.forEach((item) => {
    const tables = randomIntInRange(14, 78);
    const players = tables * randomIntInRange(3, 5) + randomIntInRange(2, 19);
    next[item.id] = { tables, players };
  });
  return next;
}

function VariantCard({ variantId, title, summary, onClick, index = 0, liveStats = null }) {
  const cfg = VARIANT_CARD_CONFIG[variantId] || VARIANT_CARD_CONFIG.classic;
  const delayMs = index * 55;

  return (
    <li className={cfg.gridClass}>
      <article className="h-full">
        <button
          type="button"
          onClick={onClick}
          style={{ animationDelay: `${delayMs}ms` }}
          className={[
            "group relative flex h-full w-full cursor-pointer flex-col items-center justify-between overflow-clip rounded-[24px] border-2 px-4 pb-5 pt-4 text-center shadow-[inset_0_1px_0_rgba(255,245,210,0.28),0_18px_36px_rgba(0,0,0,0.5)] lg:min-h-[330px]",
            cfg.surface,
            cfg.border,
            "motion-safe:animate-[lobby-card-in_0.45s_ease-out_both] motion-safe:transition-[transform,border-color,box-shadow] motion-safe:duration-200 motion-safe:ease-out",
            "motion-safe:hover:-translate-y-1.5 motion-safe:hover:scale-[1.02] hover:shadow-[inset_0_1px_0_rgba(255,248,220,0.42),0_0_28px_rgba(255,204,92,0.22),0_26px_46px_rgba(0,0,0,0.62)]",
            "active:translate-y-0 active:scale-[0.99] focus-visible:outline-2 focus-visible:outline-offset-3 focus-visible:outline-[#ffe28a]",
            "after:pointer-events-none after:absolute after:-inset-y-[30%] after:left-0 after:w-[44%] after:bg-[linear-gradient(90deg,transparent,rgba(255,248,220,0.22),transparent)] after:blur-[10px] after:content-[''] motion-safe:after:animate-[lobby-sheen_6.5s_ease-in-out_infinite]",
            cfg.sheenDelay,
          ].join(" ")}
        >
          {/* Top badge */}
          <div className="relative z-[1] flex w-full items-center justify-between gap-2">
            <span
              className={`inline-flex items-center rounded-full border px-2.5 py-0.5 text-[10px] font-extrabold uppercase tracking-[0.12em] ${cfg.badgeTone}`}
            >
              {cfg.badge}
            </span>
            <span className="inline-flex items-center gap-1 text-[10px] font-bold uppercase tracking-[0.1em] text-white/80 tabular-nums">
              <span className="h-1.5 w-1.5 rounded-full bg-[#46f08d] shadow-[0_0_8px_rgba(70,240,141,0.9)]" aria-hidden="true" />
              {liveStats ? `${liveStats.players.toLocaleString("en-IN")} live` : "Live"}
            </span>
          </div>

          {/* Dramatic fanned cards centerpiece */}
          <div className="relative z-[1] motion-safe:transition-transform motion-safe:duration-300 motion-safe:group-hover:scale-110">
            <VariantPosterHand cards={cfg.cards} haloClass={cfg.halo} />
          </div>

          {/* Title & rule punchline */}
          <div className="relative z-[1] w-full">
            <h2 className="m-0 bg-[linear-gradient(180deg,#ffffff_0%,#ffebb0_62%,#f0bc4d_100%)] bg-clip-text font-[family-name:var(--font-display)] text-[1.4rem] font-extrabold leading-tight tracking-[0.04em] text-transparent drop-shadow-[0_2px_8px_rgba(0,0,0,0.6)]">
              {title}
            </h2>
            <p className="mt-1 mb-0 text-xs font-bold tracking-[0.02em] text-[#fff2d6]/90">
              {cfg.shortRule}
            </p>
            {summary ? (
              <p className="mt-1 mb-0 line-clamp-2 text-[11px] font-medium leading-snug text-white/68">
                {summary}
              </p>
            ) : null}
            {liveStats ? (
              <div className="mt-2 inline-flex items-center justify-center gap-2 rounded-full border border-white/12 bg-black/32 px-2.5 py-0.5 text-[10px] font-bold text-[#ffe9b5] tabular-nums">
                <span>{liveStats.tables} tables</span>
                <span className="text-white/35" aria-hidden="true">•</span>
                <span>{liveStats.players.toLocaleString("en-IN")} players</span>
              </div>
            ) : null}
          </div>

          {/* Gleaming Play CTA pill */}
          <span
            className={`relative z-[1] mt-3.5 inline-flex min-h-[38px] w-full items-center justify-center gap-1.5 rounded-full border px-4 text-xs font-black uppercase tracking-[0.12em] transition group-hover:brightness-110 ${cfg.ctaTone}`}
          >
            <svg className="h-3.5 w-3.5 shrink-0" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
              <path d="M7.5 4.8c0-1.1 1.2-1.8 2.2-1.2l10.6 7.2c.8.5.8 1.8 0 2.3L9.7 20.3c-1 .6-2.2-.1-2.2-1.2V4.8Z" />
            </svg>
            <span>Play Now</span>
          </span>
        </button>
      </article>
    </li>
  );
}

export default function GameClient({
  view,
  variant = DEFAULT_VARIANT_ID,
  initialRoomCode = "",
  initialBootAmount = null,
}) {
  const router = useRouter();
  const [turnNow, setTurnNow] = useState(() => Date.now());
  const [isMobileDevice] = useState(true);
  const [lobbyMenuOpen, setLobbyMenuOpen] = useState(false);
  const [lobbyRulesOpen, setLobbyRulesOpen] = useState(false);
  const [leaveConfirmOpen, setLeaveConfirmOpen] = useState(false);
  const [leaveConfirming, setLeaveConfirming] = useState(false);
  const [leaveError, setLeaveError] = useState("");
  const leaveInFlightRef = useRef(false);
  const lobbyMenuAnchorRef = useRef(null);
  const allowHistoryExitRef = useRef(false);
  const [platformProfile, setPlatformProfile] = useState(() => {
    if (typeof window === "undefined") {
      return null;
    }
    try {
      const raw = window.sessionStorage.getItem(PLATFORM_PROFILE_STORAGE_KEY);
      return raw ? JSON.parse(raw) : null;
    } catch {
      return null;
    }
  });
  const [platformProfileLoading, setPlatformProfileLoading] = useState(false);
  const [platformLaunchContext, setPlatformLaunchContext] = useState(() => {
    if (typeof window === "undefined") {
      return null;
    }
    return getPlatformLaunchContext();
  });
  const [lobbyInitialBalance, setLobbyInitialBalance] = useState(null);
  const [globalBootAmount, setGlobalBootAmount] = useState(null);
  const [bootPotTiers, setBootPotTiers] = useState([
    { bootAmount: 5, maxPotAmount: 500, minBalanceRequired: 250 },
    { bootAmount: 10, maxPotAmount: 1000, minBalanceRequired: 500 },
    { bootAmount: 25, maxPotAmount: 2500, minBalanceRequired: 1250 },
    { bootAmount: 50, maxPotAmount: 5000, minBalanceRequired: 2500 },
    { bootAmount: 100, maxPotAmount: 10000, minBalanceRequired: 5000 },
  ]);
  const [lowBalanceCheckEnabled, setLowBalanceCheckEnabled] = useState(true);
  const [lowBalancePotPercent, setLowBalancePotPercent] = useState(50);
  const [stakePickerVariant, setStakePickerVariant] = useState(null);
  const [lowBalancePopup, setLowBalancePopup] = useState(null);
  const [lobbyLiveStats, setLobbyLiveStats] = useState({});
  const publicDecisionHandledRef = useRef(false);
  const publicDecisionPendingExitRef = useRef(false);
  const platformProfileRequestIdRef = useRef(0);
  const bootDeductionProfileRoundKeyRef = useRef("");
  const settledProfileRoundKeyRef = useRef("");
  const gameplaySoundApiRef = useRef({
    playDealCard() {},
  });

  const [activePrivateRoomCode, setActivePrivateRoomCode] = useState(() => (initialRoomCode || "").trim().toUpperCase());
  const [customRoomModalOpen, setCustomRoomModalOpen] = useState(() => Boolean(initialRoomCode && typeof window !== "undefined" && !readStoredPrivateSession(initialRoomCode)));
  const [customRoomInitialMode, setCustomRoomInitialMode] = useState(() => initialRoomCode ? "join" : "create");
  const [customRoomBusy, setCustomRoomBusy] = useState(false);
  const [customRoomError, setCustomRoomError] = useState("");
  const [sessionExpiredMessage, setSessionExpiredMessage] = useState("");

  const isPrivateRoomView = view === "private-room" || Boolean(activePrivateRoomCode);
  const isPublicTableView = view === "public-table" && !isPrivateRoomView;
  const isPublicMenuView = !isPrivateRoomView && !isPublicTableView;
  const activeMenuItem = isPrivateRoomView ? "custom" : "public";

  const game = useTeenPattiGame(variant, isPublicTableView, initialBootAmount);
  const {
    tableState: publicTableState,
    loading: publicLoading,
    acting: publicActing,
    error: publicError,
    errorCode: publicErrorCode,
    runAction: publicRunAction,
    readyNextRound: publicReadyNextRound,
    leaveTable: leavePublicTable,
  } = game;

  const privateRoom = usePrivateRoom(activePrivateRoomCode, isPrivateRoomView);
  const {
    roomCode: currentPrivateRoomCode,
    roomState: privateRoomState,
    loading: privateLoading,
    acting: privateActing,
    error: privateError,
    errorCode: privateErrorCode,
    createRoom: createPrivateRoomAction,
    joinRoom: joinPrivateRoomAction,
    runAction: privateRunAction,
    startRound: privateStartRound,
    readyNextRound: privateReadyNextRound,
    startNextRound: privateStartNextRound,
    leaveRoom: leavePrivateRoomAction,
  } = privateRoom;

  const screen = (isPublicTableView || isPrivateRoomView) ? "table" : "menu";
  const activeTableState = isPrivateRoomView ? privateRoomState : publicTableState;
  const isHost = Boolean(isPrivateRoomView && privateRoomState?.isHost);

  const isPrivateWaiting = Boolean(isPrivateRoomView && privateRoomState?.viewerPlayerStatus === "waiting_for_next_round");
  const waitingForSeat = isPrivateRoomView ? isPrivateWaiting : false;

  const round = activeTableState?.round || null;
  const isPublicLobbyWaiting = !isPrivateRoomView && publicTableState?.playerStatus === "active_at_table" && !round;

  const rawSeats = round?.seats || (isPrivateRoomView && privateRoomState?.players ? privateRoomState.players.map((p, idx) => ({
    id: p.id,
    name: p.name,
    avatar: p.avatar || "you",
    connected: p.connected !== false,
    status: p.status,
    isHost: p.isHost,
    isUser: p.isViewer || p.id === privateRoomState?.viewerPlayerId,
    seatIndex: idx,
    balance: typeof p.balance === "number" ? p.balance : (privateRoomState?.config?.bootAmount ? privateRoomState.config.bootAmount * 10 : 10000),
    cards: [],
    packed: false,
    seen: false,
    currentStake: 0,
    totalContributed: 0
  })) : []);

  const canonicalSeats = rawSeats.map((seat) => {
    if (seat?.isUser && platformLaunchContext?.username) {
      const currentName = String(seat.name || "").trim();
      if (!currentName || /^guest/i.test(currentName) || /^player\s*\d*$/i.test(currentName)) {
        return { ...seat, name: platformLaunchContext.username };
      }
    }
    return seat;
  });
  const { seats: namedSeats, nameById } = withDisplayNames(canonicalSeats);
  const displaySeats = rotateSeatsForViewer(namedSeats);
  const resolveMappedName = (playerId, fallback) =>
    (playerId && nameById.get(playerId)) || rewritePlayerNamesInText(fallback, canonicalSeats, nameById) || fallback;
  const tableRound = round
    ? {
        ...round,
        seats: namedSeats,
        message: rewritePlayerNamesInText(round.message, canonicalSeats, nameById),
        pendingSideShow: round.pendingSideShow
          ? {
              ...round.pendingSideShow,
              requesterName: resolveMappedName(round.pendingSideShow.requesterId, round.pendingSideShow.requesterName),
              targetName: resolveMappedName(round.pendingSideShow.targetId, round.pendingSideShow.targetName),
            }
          : round.pendingSideShow,
        sideShowPause: round.sideShowPause
          ? {
              ...round.sideShowPause,
              requesterName: resolveMappedName(round.sideShowPause.requesterId, round.sideShowPause.requesterName),
              targetName: resolveMappedName(round.sideShowPause.targetId, round.sideShowPause.targetName),
            }
          : round.sideShowPause,
        sideShowOutcome: round.sideShowOutcome
          ? {
              ...round.sideShowOutcome,
              requesterName: resolveMappedName(round.sideShowOutcome.requesterId, round.sideShowOutcome.requesterName),
              targetName: resolveMappedName(round.sideShowOutcome.targetId, round.sideShowOutcome.targetName),
              winnerName: resolveMappedName(round.sideShowOutcome.winnerId, round.sideShowOutcome.winnerName),
              loserName: resolveMappedName(round.sideShowOutcome.loserId, round.sideShowOutcome.loserName),
            }
          : round.sideShowOutcome,
        sideShowResult: round.sideShowResult
          ? {
              ...round.sideShowResult,
              requesterName: resolveMappedName(round.sideShowResult.requesterId, round.sideShowResult.requesterName),
              targetName: resolveMappedName(round.sideShowResult.targetId, round.sideShowResult.targetName),
            }
          : round.sideShowResult,
      }
    : round;
  const userSeat = displaySeats.find((seat) => seat.isUser);
  const turnClock = getTurnClock(round, turnNow);
  const roundStartClock = getRoundStartClock(round, turnNow);
  const nextRoundDecision = getNextRoundDecision(round, turnNow);
  const activeTurnDeadline =
    round?.status === "active" ? round?.turnDeadlineAt || null : null;
  const activeSideShowPauseDeadline =
    round?.sideShowPause?.active ? round?.sideShowPause?.endsAt || null : null;
  const isSideShowPauseActive = Boolean(
    activeSideShowPauseDeadline &&
      new Date(activeSideShowPauseDeadline).getTime() > turnNow,
  );
  const activeStartCountdown =
    round?.status === "starting" ? round?.startCountdownEndsAt || null : null;
  const activeDealingWindow =
    round?.status === "dealing" ? round?.dealingEndsAt || null : null;
  const activeDecisionDeadline =
    round?.status === "complete"
      ? round?.nextRoundDecisionExpiresAt || null
      : null;
  const activePublicLobbyDeadline = isPublicLobbyWaiting
    ? publicTableState?.publicJoinWaitEndsAt || null
    : null;
  const publicLobbySecondsRemaining = activePublicLobbyDeadline
    ? Math.max(0, Math.ceil((new Date(activePublicLobbyDeadline).getTime() - turnNow) / 1000))
    : 0;
  const nextRoundState = isPrivateRoomView
    ? privateRoomState?.nextRound
    : (publicTableState?.nextRound || (publicTableState ? {
        viewerAccepted: Boolean(publicTableState.nextRoundReady || publicTableState.viewerNextRoundReady),
        waitingForAcceptances: round?.status === "complete",
        acceptedPlayerIds: [],
        pendingPlayerIds: [],
      } : null));

  const canStartNextRound = isPrivateRoomView
    ? Boolean(
        isHost &&
        (privateRoomState?.nextRound?.acceptedPlayerIds?.length || 0) >= 2 &&
        (!privateRoomState?.nextRound?.pendingPlayerIds || privateRoomState.nextRound.pendingPlayerIds.length === 0)
      )
    : true;
  const platformLaunchToken = platformLaunchContext?.token || "";
  const platformLaunchGameId = platformLaunchContext?.gameId || 0;
  const platformLaunchGid = platformLaunchContext?.gid || "";
  const platformLaunchUsername = platformLaunchContext?.username || "";
  const platformCloseUrl = platformLaunchContext?.closeUrl || "";
  const activeCurrency = platformProfile?.currency || platformLaunchContext?.currency || "INR";
  const activeLang = platformLaunchContext?.lang || "en";
  const isPlatformLaunch = Boolean(platformLaunchToken && (platformLaunchGameId > 0 || platformLaunchGid));

  useEffect(() => {
    setPlatformLaunchContext(getPlatformLaunchContext());
  }, [view, variant]);

  useEffect(() => {
    if (typeof document !== "undefined" && activeLang) {
      document.documentElement.lang = activeLang;
    }
  }, [activeLang]);

  const commitPlatformProfile = useCallback((profile) => {
    setPlatformProfile(profile);
    try {
      window.sessionStorage.setItem(PLATFORM_PROFILE_STORAGE_KEY, JSON.stringify(profile));
    } catch {}
  }, []);

  useEffect(() => {
    if (platformLaunchToken || platformLaunchGameId) {
      return undefined;
    }

    try {
      window.sessionStorage.removeItem(PLATFORM_PROFILE_STORAGE_KEY);
      window.sessionStorage.removeItem(PLATFORM_LAUNCH_CONTEXT_STORAGE_KEY);
    } catch {}
    const timer = window.setTimeout(() => {
      setPlatformProfile(null);
    }, 0);
    return () => {
      window.clearTimeout(timer);
    };
  }, [platformLaunchGameId, platformLaunchToken]);

  useEffect(() => {
    if (!isPublicMenuView) {
      return undefined;
    }

    let cancelled = false;
    fetchPublicLobbyConfig()
      .then((config) => {
        if (cancelled) {
          return;
        }
        if (typeof config?.initialBalance === "number") {
          setLobbyInitialBalance(config.initialBalance);
        }
        if (typeof config?.bootAmount === "number") {
          setGlobalBootAmount(config.bootAmount);
        }
        if (Array.isArray(config?.bootPotTiers) && config.bootPotTiers.length > 0) {
          setBootPotTiers(config.bootPotTiers);
        }
        if (typeof config?.lowBalanceCheckEnabled === "boolean") {
          setLowBalanceCheckEnabled(config.lowBalanceCheckEnabled);
        }
        if (typeof config?.lowBalancePotPercent === "number") {
          setLowBalancePotPercent(config.lowBalancePotPercent);
        }
      })
      .catch(() => {});

    return () => {
      cancelled = true;
    };
  }, [isPublicMenuView]);

  useEffect(() => {
    if (!isPublicMenuView) {
      return undefined;
    }

    setLobbyLiveStats(generateVariantLiveStats(VARIANT_OPTIONS));
    const timer = window.setInterval(() => {
      setLobbyLiveStats((current) => {
        const next = { ...current };
        VARIANT_OPTIONS.forEach((item) => {
          const prev = next[item.id] || { tables: randomIntInRange(14, 78), players: randomIntInRange(90, 320) };
          const tableDelta = randomIntInRange(-3, 4);
          const tables = Math.max(8, Math.min(120, prev.tables + tableDelta));
          const playerDelta = randomIntInRange(-12, 18);
          const players = Math.max(tables * 2 + 5, prev.players + playerDelta);
          next[item.id] = { tables, players };
        });
        return next;
      });
    }, 6000);

    return () => window.clearInterval(timer);
  }, [isPublicMenuView]);

  const syncPlatformProfile = useCallback(async () => {
    if (!platformLaunchToken || (!platformLaunchGameId && !platformLaunchGid)) {
      return null;
    }

    setPlatformProfileLoading(true);
    const requestId = platformProfileRequestIdRef.current + 1;
    platformProfileRequestIdRef.current = requestId;
    try {
      const profile = await fetchPlatformProfile(
        platformLaunchContext || { token: platformLaunchToken, gameId: platformLaunchGameId, gid: platformLaunchGid },
        platformLaunchGameId,
      );
      if (requestId !== platformProfileRequestIdRef.current) {
        return profile;
      }
      commitPlatformProfile(profile);
      return profile;
    } finally {
      if (requestId === platformProfileRequestIdRef.current) {
        setPlatformProfileLoading(false);
      }
    }
  }, [commitPlatformProfile, platformLaunchContext, platformLaunchGameId, platformLaunchGid, platformLaunchToken]);

  useEffect(() => {
    if (!platformLaunchToken || (!platformLaunchGameId && !platformLaunchGid)) {
      setPlatformProfileLoading(false);
      return undefined;
    }

    let cancelled = false;
    setPlatformProfileLoading(true);
    const requestId = platformProfileRequestIdRef.current + 1;
    platformProfileRequestIdRef.current = requestId;

    fetchPlatformProfile(
      platformLaunchContext || { token: platformLaunchToken, gameId: platformLaunchGameId, gid: platformLaunchGid },
      platformLaunchGameId,
    )
      .then((profile) => {
        if (cancelled || requestId !== platformProfileRequestIdRef.current) {
          return;
        }

        commitPlatformProfile(profile);
      })
      .catch((err) => {
        if (!cancelled && requestId === platformProfileRequestIdRef.current) {
          if (isSessionExpiredError(err)) {
            setSessionExpiredMessage(err?.message || "Your session is invalid or has expired.");
          } else if (isPublicMenuView) {
            setPlatformProfile(null);
          }
        }
      })
      .finally(() => {
        if (!cancelled && requestId === platformProfileRequestIdRef.current) {
          setPlatformProfileLoading(false);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [
    isPublicMenuView,
    platformLaunchContext,
    platformLaunchGameId,
    platformLaunchGid,
    platformLaunchToken,
    screen,
    variant,
    view,
    commitPlatformProfile,
  ]);

  const refreshPlatformProfileAfterAction = useCallback(async (action) => {
    const result = await action();
    if (platformLaunchToken && (platformLaunchGameId || platformLaunchGid)) {
      try {
        await syncPlatformProfile();
      } catch {}
    }
    return result;
  }, [platformLaunchGameId, platformLaunchGid, platformLaunchToken, syncPlatformProfile]);

  const handleGameplayAction = useCallback((actionType, payload) => {
    if (sessionExpiredMessage) {
      return Promise.resolve();
    }
    return refreshPlatformProfileAfterAction(() => {
      if (isPrivateRoomView) {
        return privateRunAction(actionType, payload);
      }
      return publicRunAction(actionType, payload);
    });
  }, [isPrivateRoomView, privateRunAction, publicRunAction, refreshPlatformProfileAfterAction, sessionExpiredMessage]);

  useEffect(() => {
    if (!platformLaunchToken || (!platformLaunchGameId && !platformLaunchGid) || screen !== "table" || !round?.id) {
      return undefined;
    }

    if (!["starting", "dealing", "active"].includes(round.status)) {
      return undefined;
    }

    const roundKey = `${isPrivateRoomView ? "private" : "public"}:${round.id}`;
    if (bootDeductionProfileRoundKeyRef.current === roundKey) {
      return undefined;
    }

    bootDeductionProfileRoundKeyRef.current = roundKey;

    const requestId = platformProfileRequestIdRef.current + 1;
    platformProfileRequestIdRef.current = requestId;

    fetchPlatformProfile(
      platformLaunchContext || { token: platformLaunchToken, gameId: platformLaunchGameId, gid: platformLaunchGid },
      platformLaunchGameId,
    )
      .then((profile) => {
        if (requestId !== platformProfileRequestIdRef.current) {
          return;
        }

        commitPlatformProfile(profile);
      })
      .catch(() => {});

    return undefined;
  }, [
    commitPlatformProfile,
    isPrivateRoomView,
    platformLaunchContext,
    platformLaunchGameId,
    platformLaunchGid,
    platformLaunchToken,
    round?.id,
    round?.status,
    screen,
  ]);

  useEffect(() => {
    if (!platformLaunchToken || (!platformLaunchGameId && !platformLaunchGid) || screen !== "table" || !round?.id) {
      return undefined;
    }

    if (round.status !== "complete" || !round.settledAt) {
      return undefined;
    }

    const settledKey = `${isPrivateRoomView ? "private" : "public"}:${round.id}:${round.settledAt}`;
    if (settledProfileRoundKeyRef.current === settledKey) {
      return undefined;
    }

    settledProfileRoundKeyRef.current = settledKey;
    void syncPlatformProfile().catch(() => {});
    return undefined;
  }, [
    isPrivateRoomView,
    platformLaunchGameId,
    platformLaunchGid,
    platformLaunchToken,
    round?.id,
    round?.settledAt,
    round?.status,
    screen,
    syncPlatformProfile,
  ]);

  useEffect(() => {
    if (
      !activeTurnDeadline &&
      !activeSideShowPauseDeadline &&
      !activeStartCountdown &&
      !activeDealingWindow &&
      !activeDecisionDeadline &&
      !activePublicLobbyDeadline
    ) {
      return undefined;
    }

    const timer = window.setInterval(() => {
      setTurnNow(Date.now());
    }, 250);

    return () => {
      window.clearInterval(timer);
    };
  }, [
    activeTurnDeadline,
    activeSideShowPauseDeadline,
    activeStartCountdown,
    activeDealingWindow,
    activeDecisionDeadline,
    activePublicLobbyDeadline,
    round?.id,
  ]);

  function handleMenuAction(actionId) {
    setLobbyMenuOpen(false);

    if (actionId === "custom_room") {
      setCustomRoomInitialMode("create");
      setCustomRoomError("");
      setCustomRoomModalOpen(true);
      return;
    }

    if (actionId === "history") {
      const targetVariant = variant || "";
      const historyPath = targetVariant
        ? `/transactions/history?variant=${encodeURIComponent(targetVariant)}`
        : "/transactions/history";
      router.replace(withLaunchQuery(historyPath));
      return;
    }

    if (actionId === "rules") {
      setLobbyRulesOpen(true);
      return;
    }

    if (actionId === "refresh") {
      void syncPlatformProfile().catch(() => {});
      return;
    }

    if (actionId === "exit_lobby" && platformCloseUrl) {
      exitGame(platformCloseUrl);
    }
  }

  const closeLobbyMenu = useCallback(() => {
    setLobbyMenuOpen(false);
  }, []);

  const closeLobbyRules = useCallback(() => {
    setLobbyRulesOpen(false);
  }, []);

  const handleOpenCreateCustomRoom = useCallback(() => {
    setCustomRoomInitialMode("create");
    setCustomRoomError("");
    setCustomRoomModalOpen(true);
  }, []);

  const handleOpenJoinCustomRoom = useCallback(() => {
    setCustomRoomInitialMode("join");
    setCustomRoomError("");
    setCustomRoomModalOpen(true);
  }, []);

  const handleCloseCustomRoomModal = useCallback(() => {
    if (customRoomBusy) return;
    setCustomRoomModalOpen(false);
    setCustomRoomError("");
  }, [customRoomBusy]);

  const handleCreateCustomRoomSubmit = useCallback(async ({ variant: selectedVariant, bootAmount: selectedBoot }) => {
    setCustomRoomBusy(true);
    setCustomRoomError("");
    try {
      unlockAudioFromGesture();
      const payload = {
        variant: selectedVariant,
        ...(typeof selectedBoot === "number" && selectedBoot > 0 ? { bootAmount: selectedBoot } : {}),
        platformLaunchToken,
        platformLaunchGameId,
      };
      const room = await createPrivateRoomAction(payload);
      if (room?.roomCode) {
        setActivePrivateRoomCode(room.roomCode);
        setCustomRoomModalOpen(true);
        router.replace(withLaunchQuery(`/public?room=${encodeURIComponent(room.roomCode)}`));
      }
    } catch (err) {
      if (isSessionExpiredError(err)) {
        setSessionExpiredMessage(err?.message || "Your session is invalid or has expired.");
      }
      setCustomRoomError(err?.message || "Failed to create custom room. Please try again.");
    } finally {
      setCustomRoomBusy(false);
    }
  }, [createPrivateRoomAction, platformLaunchGameId, platformLaunchToken, router]);

  const handleJoinCustomRoomSubmit = useCallback(async ({ roomCode }) => {
    setCustomRoomBusy(true);
    setCustomRoomError("");
    try {
      unlockAudioFromGesture();
      const code = (roomCode || "").trim().toUpperCase();
      const payload = {
        roomCode: code,
        platformLaunchToken,
        platformLaunchGameId,
      };
      const room = await joinPrivateRoomAction(payload);
      if (room?.roomCode) {
        setActivePrivateRoomCode(room.roomCode);
        setCustomRoomModalOpen(true);
        router.replace(withLaunchQuery(`/public?room=${encodeURIComponent(room.roomCode)}`));
      }
    } catch (err) {
      if (isSessionExpiredError(err)) {
        setSessionExpiredMessage(err?.message || "Your session is invalid or has expired.");
      }
      setCustomRoomError(err?.message || "Failed to join custom room. Please check the code and try again.");
    } finally {
      setCustomRoomBusy(false);
    }
  }, [joinPrivateRoomAction, platformLaunchGameId, platformLaunchToken, router]);

  const handleHostStartFirstRound = useCallback(async () => {
    if (!isHost) return;
    setCustomRoomBusy(true);
    setCustomRoomError("");
    try {
      await refreshPlatformProfileAfterAction(() => privateStartRound());
      setCustomRoomModalOpen(false);
    } catch (err) {
      setCustomRoomError(err?.message || "Failed to start private round.");
    } finally {
      setCustomRoomBusy(false);
    }
  }, [isHost, privateStartRound, refreshPlatformProfileAfterAction]);

  useEffect(() => {
    if (round?.id && round?.status !== "complete" && customRoomModalOpen) {
      setCustomRoomModalOpen(false);
    }
  }, [round?.id, round?.status, customRoomModalOpen]);

  useEffect(() => {
    if (!isPrivateRoomView || !privateRoomState) {
      return undefined;
    }

    if (!round || privateRoomState.status === "lobby") {
      if (!customRoomModalOpen) {
        const timer = window.setTimeout(() => {
          setCustomRoomModalOpen(true);
        }, 0);
        return () => window.clearTimeout(timer);
      }
      return undefined;
    }

    if (round.status === "complete") {
      if (customRoomModalOpen) {
        return undefined;
      }
      const timer = window.setTimeout(() => {
        setCustomRoomError("");
        setCustomRoomModalOpen(true);
      }, 3200);
      return () => window.clearTimeout(timer);
    }

    return undefined;
  }, [customRoomModalOpen, isPrivateRoomView, privateRoomState, round]);

  const navigateBackToHomeCleanly = useCallback(() => {
    const homeUrl = withLaunchQuery("/");
    if (typeof window !== "undefined" && window.history.state?.__teenPattiLeaveGuard) {
      let settled = false;
      let timer = null;
      const finish = () => {
        if (settled) return;
        settled = true;
        if (timer !== null) {
          window.clearTimeout(timer);
          timer = null;
        }
        window.removeEventListener("popstate", onPop, true);
        router.replace(homeUrl);
      };
      const onPop = (event) => {
        event.stopImmediatePropagation();
        finish();
      };
      window.addEventListener("popstate", onPop, true);
      window.history.back();
      timer = window.setTimeout(finish, 400);
      return;
    }
    router.replace(homeUrl);
  }, [router]);

  const handleExitMatchmaking = useCallback(async () => {
    try {
      if (isPrivateRoomView) {
        await leavePrivateRoomAction();
      } else {
        await leavePublicTable();
      }
    } catch {}
    if (isPrivateRoomView) {
      if (currentPrivateRoomCode) {
        clearStoredPrivateSession(currentPrivateRoomCode);
      }
      setActivePrivateRoomCode("");
    } else {
      clearStoredPublicSession(variant);
    }
    allowHistoryExitRef.current = true;
    navigateBackToHomeCleanly();
  }, [currentPrivateRoomCode, isPrivateRoomView, leavePrivateRoomAction, leavePublicTable, navigateBackToHomeCleanly, variant]);

  const handleExitTable = useCallback(async () => {
    if (leaveInFlightRef.current) return false;
    leaveInFlightRef.current = true;
    setLeaveConfirming(true);
    setLeaveError("");
    try {
      if (isPrivateRoomView) {
        await leavePrivateRoomAction();
      } else {
        await leavePublicTable();
      }
      allowHistoryExitRef.current = true;
      if (isPrivateRoomView) {
        if (currentPrivateRoomCode) {
          clearStoredPrivateSession(currentPrivateRoomCode);
        }
        setActivePrivateRoomCode("");
      }
      setLeaveConfirmOpen(false);
      setCustomRoomModalOpen(false);
      navigateBackToHomeCleanly();
      return true;
    } catch (error) {
      allowHistoryExitRef.current = false;
      setLeaveError(error?.message || "Unable to leave the table. Please try again.");
      setLeaveConfirmOpen(true);
      return false;
    } finally {
      leaveInFlightRef.current = false;
      setLeaveConfirming(false);
    }
  }, [currentPrivateRoomCode, isPrivateRoomView, leavePrivateRoomAction, leavePublicTable, navigateBackToHomeCleanly]);

  const handleLeaveCustomRoomLobby = useCallback(async () => {
    setCustomRoomBusy(true);
    try {
      await handleExitTable();
    } finally {
      setCustomRoomBusy(false);
    }
  }, [handleExitTable]);

  const requestLeaveTable = useCallback(() => {
    if (leaveInFlightRef.current) return;
    setLeaveError("");
    setLeaveConfirmOpen(true);
  }, []);

  const cancelLeaveTable = useCallback(() => {
    if (leaveInFlightRef.current) {
      return;
    }
    setLeaveConfirmOpen(false);
  }, []);

  useEffect(() => {
    if (screen !== "table" || typeof window === "undefined") {
      return undefined;
    }

    allowHistoryExitRef.current = false;
    const tableUrl = window.location.href;
    // Let Next's History API wrapper attach its own router state. Copying its
    // internal markers here bypasses URL synchronization on direct room links.
    const guardState = { __teenPattiLeaveGuard: tableUrl };

    if (window.history.state?.__teenPattiLeaveGuard !== tableUrl) {
      window.history.pushState(guardState, "", tableUrl);
    }

    const onPopState = (event) => {
      if (allowHistoryExitRef.current) {
        return;
      }
      // Keep Next's popstate listener from restoring a route while confirmation
      // is pending. Its deferred restore can otherwise undo a confirmed exit.
      event.stopImmediatePropagation();
      window.history.pushState(guardState, "", tableUrl);
      requestLeaveTable();
    };

    window.addEventListener("popstate", onPopState, true);
    return () => {
      window.removeEventListener("popstate", onPopState, true);
    };
  }, [screen, view, variant, initialRoomCode, requestLeaveTable]);

  const handleStartNextRound = useCallback(async () => {
    if (isPrivateRoomView) {
      if (isHost && canStartNextRound) {
        await refreshPlatformProfileAfterAction(() => privateStartNextRound());
      } else {
        await refreshPlatformProfileAfterAction(() => privateReadyNextRound());
      }
      return;
    }
    await refreshPlatformProfileAfterAction(() => publicReadyNextRound());
  }, [
    canStartNextRound,
    isHost,
    isPrivateRoomView,
    privateReadyNextRound,
    privateStartNextRound,
    publicReadyNextRound,
    refreshPlatformProfileAfterAction,
  ]);

  useEffect(() => {
    if (isPrivateRoomView || screen !== "table") {
      publicDecisionHandledRef.current = false;
      publicDecisionPendingExitRef.current = false;
      return undefined;
    }

    const viewerStatus = publicTableState?.viewerPlayerStatus || publicTableState?.playerStatus;
    const isRemovedToSpectator =
      viewerStatus === "left" || viewerStatus === "waiting_for_next_round";
    const viewerPlayerId = publicTableState?.playerId || publicTableState?.viewerPlayerId || null;
    const viewerMissingFromActiveRound =
      Boolean(round?.id) &&
      round?.status !== "complete" &&
      Array.isArray(round?.seats) &&
      round.seats.length > 0 &&
      !userSeat &&
      (!viewerPlayerId || !round.seats.some((seat) => seat?.id === viewerPlayerId));

    if (nextRoundState?.viewerAccepted && !isRemovedToSpectator && !viewerMissingFromActiveRound) {
      publicDecisionHandledRef.current = false;
      publicDecisionPendingExitRef.current = false;
      return undefined;
    }

    if (round?.status === "complete" && viewerStatus !== "waiting_for_next_round") {
      publicDecisionPendingExitRef.current = true;
    }

    const shouldExitForExpiredDecision =
      isRemovedToSpectator ||
      viewerMissingFromActiveRound ||
      (publicDecisionPendingExitRef.current && nextRoundDecision.expired);

    if (!shouldExitForExpiredDecision) {
      publicDecisionHandledRef.current = false;
      return undefined;
    }

    if (publicDecisionHandledRef.current) {
      return undefined;
    }

    publicDecisionHandledRef.current = true;
    const timer = window.setTimeout(() => {
      setLeaveConfirmOpen(false);
      void handleExitMatchmaking();
    }, 0);

    return () => {
      window.clearTimeout(timer);
    };
  }, [
    handleExitMatchmaking,
    isPrivateRoomView,
    nextRoundDecision.expired,
    nextRoundState?.viewerAccepted,
    publicTableState?.playerId,
    publicTableState?.playerStatus,
    publicTableState?.viewerPlayerId,
    publicTableState?.viewerPlayerStatus,
    round?.id,
    round?.seats,
    round?.status,
    screen,
    userSeat,
  ]);

  const activeLoading = isPrivateRoomView ? privateLoading : publicLoading;
  const activeActing = isPrivateRoomView ? privateActing : publicActing;
  const activeError = isPrivateRoomView ? privateError : publicError;
  const activeErrorCode = isPrivateRoomView ? privateErrorCode : publicErrorCode;
  const isSessionExpired = Boolean(
    sessionExpiredMessage || isSessionExpiredError(activeError, activeErrorCode),
  );
  const resolvedSessionExpiredMessage =
    sessionExpiredMessage ||
    (isSessionExpiredError(activeError, activeErrorCode) ? activeError : "");
  const platformBalanceFallback = isPrivateRoomView
    ? privateRoomState?.viewerPlatformBalance
    : publicTableState?.viewerPlatformBalance;
  const platformNameFallback = isPrivateRoomView
    ? privateRoomState?.viewerPlayerName
    : publicTableState?.playerName;
  const visibleChipBalance = userSeat?.balance ?? (
    isPrivateRoomView ? privateRoomState?.viewerPlatformBalance : publicTableState?.table?.balance
  );
  const displayedChipBalance = typeof platformProfile?.balance === "number"
    ? platformProfile.balance
    : typeof platformBalanceFallback === "number"
      ? platformBalanceFallback
    : typeof visibleChipBalance === "number"
      ? visibleChipBalance
    : isPlatformLaunch
      ? null
    : lobbyInitialBalance;
  const displayedUsername = platformProfile?.username
    || platformLaunchUsername
    || platformNameFallback
    || (isPlatformLaunch && platformProfileLoading ? "Loading..." : "Player");
  const walletBalanceLabel = platformProfileLoading && isPlatformLaunch && displayedChipBalance == null
    ? "..."
    : formatCurrencyAmount(typeof displayedChipBalance === "number" ? displayedChipBalance : 0, activeCurrency, activeLang);
  const minimumBootAmount = isPrivateRoomView
    ? (privateRoomState?.config?.bootAmount || round?.bootAmount || 0)
    : (publicTableState?.config?.bootAmount || round?.bootAmount || 0);
  const roundAllowsLowBalanceView = round?.status === "active" || round?.status === "starting" || round?.status === "dealing";
  const shouldKickForLowBalance = Boolean(
    screen === "table" &&
    minimumBootAmount > 0 &&
    typeof visibleChipBalance === "number" &&
    visibleChipBalance < minimumBootAmount &&
    !roundAllowsLowBalanceView
  );

  useEffect(() => {
    if (!shouldKickForLowBalance) {
      return undefined;
    }

    const timer = window.setTimeout(() => {
      void handleExitTable();
    }, 0);

    return () => {
      window.clearTimeout(timer);
    };
  }, [handleExitTable, shouldKickForLowBalance]);

  const shellClassName = "relative h-dvh min-h-dvh overflow-hidden";

  const handleDealCardSound = useCallback(() => {
    gameplaySoundApiRef.current.playDealCard();
  }, []);
  const stakeControlState = buildStakeControlState({
    round,
    userSeat,
    acting: activeActing,
  });

  const totalLiveStats = VARIANT_OPTIONS.reduce(
    (acc, item) => {
      const entry = lobbyLiveStats[item.id];
      if (!entry) return acc;
      return {
        tables: acc.tables + entry.tables,
        players: acc.players + entry.players,
      };
    },
    { tables: 0, players: 0 },
  );

  function handleSelectVariant(variantId) {
    unlockAudioFromGesture();
    setLowBalancePopup(null);
    setStakePickerVariant(variantId);
  }

  function handleSelectBootTier(tier) {
    const targetVariant = stakePickerVariant || variant;
    const balance = typeof displayedChipBalance === "number" ? displayedChipBalance : null;
    const minRequired =
      typeof tier.minBalanceRequired === "number"
        ? tier.minBalanceRequired
        : Math.ceil((tier.maxPotAmount * lowBalancePotPercent) / 100);

    if (lowBalanceCheckEnabled && balance !== null && balance < minRequired) {
      setStakePickerVariant(null);
      setLowBalancePopup({
        variantId: targetVariant,
        bootAmount: tier.bootAmount,
        maxPotAmount: tier.maxPotAmount,
        currentBalance: balance,
        minBalanceRequired: minRequired,
        shortfall: minRequired - balance,
      });
      return;
    }

    setStakePickerVariant(null);
    setLowBalancePopup(null);
    try {
      clearStoredPublicSession(targetVariant);
    } catch {}
    unlockAudioFromGesture();
    router.replace(
      withLaunchQuery(
        `/public?variant=${encodeURIComponent(targetVariant)}&boot=${encodeURIComponent(tier.bootAmount)}`,
      ),
    );
  }

  const serverLowBalanceRejected =
    screen === "table" && !isPrivateRoomView && publicErrorCode === "low_balance_for_table";
  const serverLowBalanceTier =
    bootPotTiers.find((tier) => tier.bootAmount === initialBootAmount) ||
    bootPotTiers[bootPotTiers.length - 1] ||
    { bootAmount: initialBootAmount || globalBootAmount || 0, maxPotAmount: 0, minBalanceRequired: 0 };
  const activeLowBalancePopup = lowBalancePopup || (serverLowBalanceRejected
    ? {
        variantId: variant,
        bootAmount: serverLowBalanceTier.bootAmount,
        maxPotAmount: serverLowBalanceTier.maxPotAmount,
        currentBalance: typeof displayedChipBalance === "number" ? displayedChipBalance : 0,
        minBalanceRequired: serverLowBalanceTier.minBalanceRequired || 0,
        shortfall: Math.max(
          0,
          (serverLowBalanceTier.minBalanceRequired || 0) -
            (typeof displayedChipBalance === "number" ? displayedChipBalance : 0),
        ),
        message: publicError || "",
      }
    : null);
  const stakePickerVariantMeta =
    VARIANT_OPTIONS.find((item) => item.id === stakePickerVariant) || null;

  useEffect(() => {
    document.body.classList.toggle("overscroll-none", isMobileDevice);

    return () => {
      document.body.classList.remove("overscroll-none");
    };
  }, [isMobileDevice]);

  const pageMenuClass =
    "relative h-dvh min-h-dvh w-full overflow-hidden p-0 [background:var(--lobby-bg)]";
  const pageTableClass =
    "relative h-dvh min-h-dvh w-full max-w-none overflow-hidden bg-[linear-gradient(rgba(18,10,5,0.5),rgba(18,10,5,0.74))] bg-[#180e09] p-0";

  let pageContent = <main className={pageMenuClass} />;

  if (screen !== null) {
    if (activeLoading) {
      const publicJoinMessage = activeError || "Connecting you to the live table. Please wait a moment.";

      pageContent = (
        <main className={screen === "table" ? pageTableClass : pageMenuClass}>
          {screen === "table" ? (
            <PublicTableJoiningScreen
              message={publicJoinMessage}
              onExitLobby={handleExitMatchmaking}
            />
          ) : (
            <PublicTableJoiningScreen
              mode="sync"
              message={activeError || "Preparing the live table and syncing your player session."}
              onExitLobby={handleExitMatchmaking}
            />
          )}
        </main>
      );
    } else {
      pageContent = (
        <main className={screen === "table" ? pageTableClass : pageMenuClass}>
          {screen === "menu" ? (
            <div className="relative isolate z-[1] flex h-dvh w-full flex-col overflow-hidden bg-[#1a0308] text-[#fff8eb]">
              {/* Warm luminous ruby-crimson & chandelier gold lounge ambiance */}
              <div className="pointer-events-none absolute inset-0 z-0 overflow-hidden" aria-hidden="true">
                <div className="absolute inset-0 bg-[radial-gradient(ellipse_95%_65%_at_50%_-10%,#8f1226_0%,#420611_48%,#160206_100%)]" />
                <div className="absolute -left-24 -top-20 h-[440px] w-[440px] rounded-full bg-[radial-gradient(circle,rgba(255,190,72,0.28),transparent_66%)] blur-3xl motion-safe:animate-[lobby-glow-drift_14s_ease-in-out_infinite_alternate]" />
                <div className="absolute -bottom-24 -right-24 h-[460px] w-[460px] rounded-full bg-[radial-gradient(circle,rgba(235,58,72,0.28),transparent_66%)] blur-3xl motion-safe:animate-[lobby-glow-drift_14s_ease-in-out_-6s_infinite_alternate]" />
              </div>

              {/* Luminous Royal Header */}
              <header className="relative z-20 flex-none border-b border-[#ffd470]/25 bg-[linear-gradient(180deg,rgba(62,8,18,0.92),rgba(30,4,10,0.88))] shadow-[0_10px_28px_rgba(0,0,0,0.45)] backdrop-blur-xl">
                <div className="mx-auto flex w-full max-w-6xl items-center justify-between gap-3 px-4 pb-2.5 pt-[max(10px,env(safe-area-inset-top))] sm:px-6 lg:px-8">
                  {/* Player identity */}
                  <div className="flex min-w-0 items-center gap-3">
                    <span className="relative grid h-11 w-11 flex-none place-items-center overflow-hidden rounded-full border-2 border-[#ffd978] bg-[#400812] shadow-[0_0_16px_rgba(255,204,88,0.35)]">
                      <Image
                        src="/newAssets/avatars/avatar1.webp"
                        alt={`${displayedUsername} avatar`}
                        width={44}
                        height={44}
                        className="h-full w-full object-cover"
                      />
                    </span>
                    <div className="min-w-0">
                      <p className="m-0 truncate text-sm font-extrabold leading-tight text-[#fff8e8] sm:text-base">
                        {displayedUsername}
                      </p>
                      <span className="mt-0.5 flex items-center gap-1.5 text-[11px] font-bold tracking-[0.08em] text-[#ffd978]">
                        <span className="h-1.5 w-1.5 rounded-full bg-[#46f08d] shadow-[0_0_8px_rgba(70,240,141,0.9)]" aria-hidden="true" />
                        VIP Lounge
                      </span>
                    </div>
                  </div>

                  {/* Right controls: optional shortcuts + gleaming wallet + menu */}
                  <div className="flex flex-none items-center gap-2 sm:gap-2.5">
                    {SHOW_LOBBY_EXTRA_MODES ? (
                      <nav aria-label="Lobby shortcuts" className="hidden items-center gap-2 md:flex">
                        <button
                          type="button"
                          onClick={() => router.replace(withLaunchQuery("/tournaments"))}
                          className="inline-flex min-h-[40px] cursor-pointer items-center gap-1.5 rounded-full border border-[#e8c468]/40 bg-[linear-gradient(180deg,rgba(232,196,104,0.18),rgba(148,92,20,0.22))] px-3.5 text-xs font-bold tracking-[0.04em] text-[#ffe9ad] transition hover:border-[#f5d27a]/75 hover:bg-[#e8c468]/24 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#f5d27a]"
                        >
                          <svg className="h-4 w-4 shrink-0 text-[#f5d27a]" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                            <path d="M6 3h12v2h3v3.5c0 2.5-1.8 4.6-4.2 5-.7 1.4-2 2.4-3.6 2.8V19h3.3v2H7.5v-2h3.3v-2.7c-1.6-.4-2.9-1.4-3.6-2.8C4.8 13.1 3 11 3 8.5V5h3V3Zm-1 4v1.5c0 1.4.9 2.5 2.1 2.9-.1-.6-.1-1.2-.1-1.9V7H5Zm14 0h-2v2.5c0 .7 0 1.3-.1 1.9 1.2-.4 2.1-1.5 2.1-2.9V7Z" />
                          </svg>
                          <span>Tournaments</span>
                        </button>

                        <button
                          type="button"
                          onClick={handleOpenCreateCustomRoom}
                          className="inline-flex min-h-[40px] cursor-pointer items-center gap-1.5 rounded-full border border-white/16 bg-white/[0.06] px-3.5 text-xs font-bold tracking-[0.04em] text-white/92 transition hover:border-[#e8c468]/45 hover:bg-white/[0.11] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#f5d27a]"
                        >
                          <svg className="h-4 w-4 shrink-0 text-[#f5d27a]" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                            <path d="M12 11a3.2 3.2 0 1 0 0-6.4 3.2 3.2 0 0 0 0 6.4Zm-6.2 1.2a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5Zm12.4 0a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5ZM12 12.8c-3.1 0-5.6 1.7-5.6 3.9V18c0 .6.4 1 1 1h9.2c.6 0 1-.4 1-1v-1.3c0-2.2-2.5-3.9-5.6-3.9Z" />
                          </svg>
                          <span>Create Room</span>
                        </button>

                        <button
                          type="button"
                          onClick={handleOpenJoinCustomRoom}
                          className="inline-flex min-h-[40px] cursor-pointer items-center gap-1.5 rounded-full border border-white/16 bg-white/[0.06] px-3.5 text-xs font-bold tracking-[0.04em] text-white/92 transition hover:border-[#e8c468]/45 hover:bg-white/[0.11] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#f5d27a]"
                        >
                          <svg className="h-4 w-4 shrink-0 text-white/75" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                            <path strokeLinecap="round" strokeLinejoin="round" d="M15.75 5.25a3 3 0 0 1 3 3m3 0a6 6 0 0 1-7.029 5.912c-.563-.097-1.159.026-1.563.43L10.5 17.25H8.25v2.25H6v2.25H2.25v-2.818c0-.597.237-1.17.659-1.591l6.499-6.499c.404-.404.527-1 .43-1.563A6 6 0 1 1 21.75 8.25Z" />
                          </svg>
                          <span>Join Code</span>
                        </button>
                      </nav>
                    ) : null}

                    {/* Gleaming gold-trimmed wallet balance pill */}
                    <div
                      className="inline-flex min-h-[40px] items-center gap-2 rounded-full border border-[#ffd978]/55 bg-[linear-gradient(180deg,rgba(28,6,10,0.92),rgba(10,2,4,0.96))] pl-2.5 pr-4 shadow-[inset_0_1px_0_rgba(255,235,175,0.22),0_6px_16px_rgba(0,0,0,0.45)]"
                      aria-label={`Wallet balance ${walletBalanceLabel}`}
                    >
                      <Image
                        src="/newAssets/chip.webp"
                        alt=""
                        width={22}
                        height={22}
                        aria-hidden="true"
                        className="h-[22px] w-[22px] object-contain drop-shadow-[0_2px_6px_rgba(0,0,0,0.5)]"
                      />
                      <span className="text-sm font-black tracking-[0.02em] text-[#ffecab] tabular-nums sm:text-[15px]">
                        {walletBalanceLabel}
                      </span>
                    </div>

                    {/* Menu trigger */}
                    <div className="relative flex-none" ref={lobbyMenuAnchorRef}>
                      <button
                        type="button"
                        className="grid h-11 w-11 cursor-pointer place-items-center rounded-full border border-[#ffd978]/50 bg-[linear-gradient(160deg,#8f1828,#400710)] text-[#ffe9a8] shadow-[0_6px_16px_rgba(0,0,0,0.45)] transition hover:scale-105 hover:border-[#fff0a8] aria-expanded:border-[#fff0a8] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#ffe28a]"
                        onClick={() => setLobbyMenuOpen((open) => !open)}
                        aria-label="Open menu"
                        aria-expanded={lobbyMenuOpen}
                        aria-haspopup="menu"
                      >
                        <svg className="h-5 w-5" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" aria-hidden="true">
                          <path d="M4 7h16M4 12h16M4 17h16" strokeLinecap="round" />
                        </svg>
                      </button>
                    </div>
                  </div>
                </div>
              </header>

              <LobbyMenuDropdown
                open={lobbyMenuOpen}
                anchorRef={lobbyMenuAnchorRef}
                onSelect={handleMenuAction}
                onClose={closeLobbyMenu}
                hasCloseUrl={Boolean(platformCloseUrl)}
              />

              <LobbyRulesModal open={lobbyRulesOpen} onClose={closeLobbyRules} />

              {/* Main scrollable casino showcase */}
              <div className="relative z-10 flex-1 overflow-y-auto overscroll-contain [scrollbar-color:rgba(255,212,112,0.38)_transparent] [scrollbar-gutter:stable] [scrollbar-width:thin]">
                <div className="mx-auto flex min-h-full w-full max-w-6xl flex-col justify-center gap-5 px-4 pb-[max(24px,env(safe-area-inset-bottom))] pt-5 sm:gap-6 sm:px-6 sm:py-6 lg:px-8">
                  {/* Mobile quick shortcuts bar (hidden when extra modes disabled) */}
                  {SHOW_LOBBY_EXTRA_MODES ? (
                    <nav aria-label="Mobile quick actions" className="grid grid-cols-3 gap-2 md:hidden">
                      <button
                        type="button"
                        onClick={() => router.replace(withLaunchQuery("/tournaments"))}
                        className="inline-flex min-h-[44px] cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-[#e8c468]/40 bg-[#e8c468]/14 px-2 text-xs font-bold text-[#ffe9ad] transition active:scale-[0.98]"
                      >
                        <svg className="h-3.5 w-3.5 shrink-0 text-[#f5d27a]" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                          <path d="M6 3h12v2h3v3.5c0 2.5-1.8 4.6-4.2 5-.7 1.4-2 2.4-3.6 2.8V19h3.3v2H7.5v-2h3.3v-2.7c-1.6-.4-2.9-1.4-3.6-2.8C4.8 13.1 3 11 3 8.5V5h3V3Z" />
                        </svg>
                        <span>Tourney</span>
                      </button>
                      <button
                        type="button"
                        onClick={handleOpenCreateCustomRoom}
                        className="inline-flex min-h-[44px] cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-white/15 bg-white/[0.06] px-2 text-xs font-bold text-white/90 transition active:scale-[0.98]"
                      >
                        <span>Create Room</span>
                      </button>
                      <button
                        type="button"
                        onClick={handleOpenJoinCustomRoom}
                        className="inline-flex min-h-[44px] cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-white/15 bg-white/[0.06] px-2 text-xs font-bold text-white/90 transition active:scale-[0.98]"
                      >
                        <span>Join Code</span>
                      </button>
                    </nav>
                  ) : null}

                  {/* Section heading */}
                  <div className="flex flex-wrap items-center justify-between gap-3">
                    <div className="flex flex-wrap items-center gap-3">
                      <span className="h-6 w-1.5 rounded-full bg-[linear-gradient(180deg,#ffea92,#c47a0e)] shadow-[0_0_12px_rgba(255,212,112,0.5)]" aria-hidden="true" />
                      <h1 className="m-0 bg-[linear-gradient(180deg,#ffffff_0%,#ffeb9e_58%,#e3a42b_100%)] bg-clip-text font-[family-name:var(--font-display)] text-xl font-extrabold uppercase tracking-[0.1em] text-transparent sm:text-2xl">
                        Choose Your Table
                      </h1>
                      {totalLiveStats.tables > 0 ? (
                        <div className="inline-flex items-center gap-2 rounded-full border border-[#46f08d]/30 bg-black/48 px-3 py-1 text-[11px] font-bold text-[#e8fff0] tabular-nums backdrop-blur-sm">
                          <span className="h-1.5 w-1.5 rounded-full bg-[#46f08d] shadow-[0_0_8px_rgba(70,240,141,0.9)]" aria-hidden="true" />
                          <span>{totalLiveStats.tables.toLocaleString("en-IN")} Live Tables</span>
                          <span className="text-white/35" aria-hidden="true">•</span>
                          <span className="text-[#ffe9a8]">{totalLiveStats.players.toLocaleString("en-IN")} Active Players</span>
                        </div>
                      ) : null}
                    </div>
                    <button
                      type="button"
                      onClick={() => setLobbyRulesOpen(true)}
                      className="inline-flex min-h-[38px] cursor-pointer items-center gap-1.5 rounded-full border border-[#ffd978]/50 bg-black/45 px-4 text-xs font-extrabold uppercase tracking-[0.1em] text-[#ffeaad] backdrop-blur-md transition hover:border-[#fff0a8] hover:bg-black/70 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#ffe28a]"
                    >
                      <svg className="h-4 w-4 shrink-0" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" aria-hidden="true">
                        <path strokeLinecap="round" strokeLinejoin="round" d="M12 6.042A8.967 8.967 0 0 0 6 3.75c-1.052 0-2.062.18-3 .512v14.25A8.987 8.987 0 0 1 6 18c2.305 0 4.408.867 6 2.292m0-14.25a8.966 8.966 0 0 1 6-2.292c1.052 0 2.062.18 3 .512v14.25A8.987 8.987 0 0 0 18 18a8.967 8.967 0 0 0-6 2.292m0-14.25v14.25" />
                      </svg>
                      <span>How to Play</span>
                    </button>
                  </div>

                  {/* 5 Vibrant Jewel-Toned Casino Poster Cards */}
                  <ul
                    role="list"
                    aria-label="Game variants"
                    className="m-0 grid list-none grid-cols-2 gap-3.5 p-0 sm:grid-cols-3 lg:grid-cols-5 lg:gap-4"
                  >
                    {VARIANT_OPTIONS.map((variant, index) => (
                      <VariantCard
                        key={variant.id}
                        variantId={variant.id}
                        index={index}
                        title={variant.label}
                        summary={variant.summary}
                        liveStats={lobbyLiveStats[variant.id] || null}
                        onClick={() => handleSelectVariant(variant.id)}
                      />
                    ))}
                  </ul>

                  {platformCloseUrl ? (
                    <div className="flex justify-center pt-1">
                      <button
                        type="button"
                        className="min-h-[44px] min-w-[min(100%,220px)] cursor-pointer rounded-full border border-[rgba(255,180,140,0.4)] bg-[linear-gradient(180deg,rgba(112,26,34,0.94),rgba(48,8,14,0.98))] px-6 py-2.5 text-xs font-black uppercase tracking-[0.14em] text-[#ffe6c8] shadow-[0_12px_24px_rgba(0,0,0,0.34)] transition duration-150 hover:border-[rgba(255,212,150,0.65)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#ffe28a] active:translate-y-[1px]"
                        onClick={() => exitGame(platformCloseUrl)}
                      >
                        Home / Exit
                      </button>
                    </div>
                  ) : null}
                </div>
              </div>

              <div className="sr-only" aria-live="polite">
                {menuActions[activeMenuItem] || "Feature selected"}
              </div>
            </div>
          ) : (
            <section className="relative min-h-screen w-full max-w-none">
              <GameplaySoundController
                round={tableRound}
                seats={displaySeats}
                turnClock={turnClock}
                viewerSeatId={userSeat?.id || null}
                apiRef={gameplaySoundApiRef}
              />
              <CasinoTable
                round={tableRound}
                seats={displaySeats}
                onAction={handleGameplayAction}
                acting={activeActing}
                onExitTable={requestLeaveTable}
                onStartNextRound={handleStartNextRound}
                onDeclineNextRound={handleExitTable}
                nextRoundDecision={nextRoundDecision}
                nextRoundState={nextRoundState}
                turnClock={turnClock}
                roundStartClock={roundStartClock}
                nowMs={turnNow}
                waitingForSeat={waitingForSeat}
                waitingMessage={
                  isPrivateRoomView
                    ? (isPrivateWaiting ? "You will be seated when the next round starts." : "Waiting for next round.")
                    : (publicTableState?.admissionMessage || publicTableState?.round?.message || "You will join automatically when the next round starts.")
                }
                onDealCard={handleDealCardSound}
                variant={isPrivateRoomView ? (privateRoomState?.config?.variant || variant) : (publicTableState?.config?.variant || null)}
                variantState={round?.variantState || null}
                chipBalance={displayedChipBalance || 0}
                currency={activeCurrency}
                lang={activeLang}
                maxPotAmount={isPrivateRoomView ? (privateRoomState?.config?.maxPotAmount || 0) : (publicTableState?.config?.maxPotAmount || 0)}
                isPublicTable={isPublicTableView}
                isPrivateMode={isPrivateRoomView}
                roomCode={currentPrivateRoomCode || activePrivateRoomCode}
                roomName={privateRoomState?.roomName || privateRoomState?.name || ""}
                isHost={isHost}
                canStartNextRound={canStartNextRound}
              />

              {round?.status === "active" && !waitingForSeat && userSeat && !isSessionExpired ? (
                <TableControls
                  round={tableRound}
                  seats={displaySeats}
                  userSeat={userSeat}
                  acting={activeActing}
                  paused={isSideShowPauseActive}
                  onAction={handleGameplayAction}
                  stakeState={stakeControlState}
                />
              ) : waitingForSeat ? null : (
                  <div className="pointer-events-none fixed inset-x-0 bottom-0 z-50 flex justify-center px-3 pb-[calc(env(safe-area-inset-bottom)+12px)] sm:px-6 sm:pb-5">
                  <div className="w-full max-w-xl">
                  {shouldKickForLowBalance ? (
                    <StatusBanner
                      title="Not enough balance"
                      message="You do not have enough balance for the next round. Returning to the home screen."
                      tone="error"
                    />
                  ) : isPublicLobbyWaiting ? (
                    <StatusBanner
                      title="Waiting for players"
                      message={
                        publicLobbySecondsRemaining > 0
                          ? `Your seat is reserved. Round starts in ${publicLobbySecondsRemaining}s.`
                          : "Your seat is reserved. Starting the round now."
                      }
                    />
                  ) : activeError ? (
                    <StatusBanner
                      title="Table update"
                      message={activeError}
                      tone={activeError.toLowerCase().includes("insufficient") ? "error" : "default"}
                    />
                  ) : null}
                  </div>
                </div>
              )}

              <div className="sr-only" aria-live="polite">
                {activeError ||
                  round?.result?.reason ||
                  round?.message ||
                  "Waiting for live table state."}
              </div>
            </section>
          )}

        </main>
      );
    }
  }

  return (
    <div className={shellClassName}>
      <HomeIntroSound enabled={isPublicMenuView} />
      <div className="h-[inherit] min-h-[inherit]">
        {pageContent}
      </div>
      <LeaveTableConfirmModal
        open={leaveConfirmOpen}
        onCancel={cancelLeaveTable}
        onConfirm={() => {
          void handleExitTable();
        }}
        confirming={leaveConfirming}
        error={leaveError}
      />
      <SessionExpiredModal
        open={isSessionExpired}
        message={resolvedSessionExpiredMessage}
        closeUrl={platformCloseUrl}
      />
      <TableStakeModal
        open={Boolean(stakePickerVariant)}
        variantLabel={stakePickerVariantMeta?.label || "Classic"}
        tiers={bootPotTiers}
        balance={typeof displayedChipBalance === "number" ? displayedChipBalance : null}
        lowBalanceCheckEnabled={lowBalanceCheckEnabled}
        lowBalancePotPercent={lowBalancePotPercent}
        currency={activeCurrency}
        lang={activeLang}
        onSelectTier={handleSelectBootTier}
        onClose={() => setStakePickerVariant(null)}
      />
      <LowBalanceModal
        open={Boolean(activeLowBalancePopup)}
        bootAmount={activeLowBalancePopup?.bootAmount || 0}
        maxPotAmount={activeLowBalancePopup?.maxPotAmount || 0}
        currentBalance={activeLowBalancePopup?.currentBalance || 0}
        minBalanceRequired={activeLowBalancePopup?.minBalanceRequired || 0}
        shortfall={activeLowBalancePopup?.shortfall || 0}
        lowBalancePotPercent={lowBalancePotPercent}
        currency={activeCurrency}
        lang={activeLang}
        message={activeLowBalancePopup?.message || ""}
        onChooseLowerTable={() => {
          const targetVariant = activeLowBalancePopup?.variantId || variant;
          setLowBalancePopup(null);
          if (serverLowBalanceRejected) {
            router.replace(withLaunchQuery("/"));
            return;
          }
          setStakePickerVariant(targetVariant);
        }}
        onClose={() => {
          setLowBalancePopup(null);
          if (serverLowBalanceRejected) {
            router.replace(withLaunchQuery("/"));
          }
        }}
        onExitToWallet={platformCloseUrl ? () => exitGame(platformCloseUrl) : null}
      />
      <CustomRoomModal
        open={customRoomModalOpen}
        roomState={privateRoomState}
        roomCode={currentPrivateRoomCode || activePrivateRoomCode}
        isHost={isHost}
        initialMode={customRoomInitialMode}
        initialRoomCode={initialRoomCode || activePrivateRoomCode}
        globalBootAmount={globalBootAmount}
        bootPotTiers={bootPotTiers}
        currency={activeCurrency}
        lang={activeLang}
        onClose={handleCloseCustomRoomModal}
        onCreateRoom={handleCreateCustomRoomSubmit}
        onJoinRoom={handleJoinCustomRoomSubmit}
        onStartGame={handleHostStartFirstRound}
        onLeaveRoom={handleLeaveCustomRoomLobby}
        busy={customRoomBusy}
        error={customRoomError}
      />
    </div>
  );
}

import Image from "./AppImage";
import PlayingCard from "./PlayingCard";

const avatarMap = {
  you: "/newAssets/avatars/avatar1.webp",
  raj: "/newAssets/avatars/avatar2.webp",
  captain: "/newAssets/avatars/avatar3.webp",
  maya: "/newAssets/avatars/avatar4.webp",
  ace: "/newAssets/avatars/avatar5.webp"
};

const seatLayouts = [
  {
    // 0 — user, bottom center
    wrapper: "left-1/2 bottom-[21%] z-[24] w-[34%] min-w-[176px] max-w-[246px] -translate-x-1/2 sm:bottom-[19%] desktop-landscape:bottom-[20%]!",
    avatarShell: "relative z-[22] mx-auto h-[clamp(40px,14cqw,84px)] w-[clamp(40px,14cqw,84px)] rounded-full border-[3px] border-[#2dd6cf] bg-[radial-gradient(circle_at_50%_32%,#66f8e0_0%,#1aa8a1_42%,#0d5558_100%)] p-[3px] shadow-[0_0_18px_rgba(74,243,223,0.32)] desktop-landscape:h-[clamp(50px,10.5cqh,80px)] desktop-landscape:w-[clamp(50px,10.5cqh,80px)]",
    avatarInner: "rounded-full border-[2px] border-[#f4db9f]",
    label: "relative z-[22] mt-[-8px] mx-auto w-fit min-w-[68px] rounded-[7px] border border-[#e0c97f] bg-[linear-gradient(180deg,#f9df8a_0%,#d3a93e_100%)] px-1.5 py-[2.5px] text-center text-[#5b3500] shadow-[0_6px_12px_rgba(0,0,0,0.28)]",
    cardsWrap: "left-1/2 bottom-[-84px] z-[26] -translate-x-1/2 sm:bottom-[-98px] desktop-landscape:bottom-[-102px]!",
    cardsRow: "flex items-end justify-center",
    overlap: "-ml-4 sm:-ml-5",
    stateWrap: "bottom-[calc(100%+30px)]",
    hiddenCardClass: "",
    hiddenCardStyles: [
      { transform: "rotate(-12deg) translate(6px, 4px)", zIndex: 1 },
      { transform: "rotate(-4deg) translate(2px, 1px)", zIndex: 2 },
      { transform: "rotate(4deg) translate(-2px, 1px)", zIndex: 3 },
      { transform: "rotate(12deg) translate(-6px, 4px)", zIndex: 4 }
    ],
    visibleCardStyles: [
      { transform: "rotate(-12deg) translate(10px, 6px)", zIndex: 1 },
      { transform: "rotate(-4deg) translate(3px, 2px)", zIndex: 2 },
      { transform: "rotate(4deg) translate(-3px, 2px)", zIndex: 3 },
      { transform: "rotate(12deg) translate(-10px, 6px)", zIndex: 4 }
    ]
  },
  {
    // 1 — left-lower (below the x-axis pair)
    wrapper: "left-[2%] top-[62%] z-[18] w-[20%] min-w-[92px] max-w-[122px] -translate-y-1/2 desktop-landscape:left-[10%] desktop-landscape:top-[74%] desktop-landscape:w-[112px] desktop-landscape:bottom-auto",
    avatarShell: "mx-auto h-[clamp(30px,10.5cqw,62px)] w-[clamp(30px,10.5cqw,62px)] rounded-full border-[2px] border-[#ffe3a2] bg-[linear-gradient(180deg,#f4be66_0%,#915d18_100%)] p-[2px] shadow-[0_8px_12px_rgba(0,0,0,0.24)] desktop-landscape:h-[clamp(40px,9.5cqh,68px)] desktop-landscape:w-[clamp(40px,9.5cqh,68px)]",
    avatarInner: "rounded-full border border-white/55",
    label: "mt-1 mx-auto w-fit min-w-[56px] rounded-[8px] border border-[#d8bd78] bg-[linear-gradient(180deg,#fee58d_0%,#d3a83b_100%)] px-1 py-0 text-center text-[#5b3500] shadow-[0_6px_10px_rgba(0,0,0,0.18)]",
    cardsWrap: "left-[calc(100%+1px)] top-[50%] -translate-y-1/2 desktop-landscape:left-[calc(100%+6px)]",
    cardsRow: "flex flex-col items-center",
    overlap: "-mt-7 sm:-mt-8 desktop-landscape:-mt-[2.95rem]",
    stateWrap: "top-[-20px]",
    hiddenCardClass: "",
    hiddenCardStyles: [
      { transform: "translate(0, -3px) rotate(75deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(85deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(95deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(105deg)", zIndex: 4 }
    ],
    visibleCardStyles: [
      { transform: "translate(0, -3px) rotate(85deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(88deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(92deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(95deg)", zIndex: 4 }
    ]
  },
  {
    // 2 — left-upper (x-axis pair)
    wrapper: "left-[2%] top-[38%] z-[18] w-[20%] min-w-[92px] max-w-[122px] -translate-y-1/2 desktop-landscape:left-[10%] desktop-landscape:top-[53%] desktop-landscape:w-[112px] desktop-landscape:bottom-auto",
    avatarShell: "mx-auto h-[clamp(30px,10.5cqw,62px)] w-[clamp(30px,10.5cqw,62px)] rounded-full border-[2px] border-[#ffe3a2] bg-[linear-gradient(180deg,#f4be66_0%,#915d18_100%)] p-[2px] shadow-[0_8px_12px_rgba(0,0,0,0.24)] desktop-landscape:h-[clamp(40px,9.5cqh,68px)] desktop-landscape:w-[clamp(40px,9.5cqh,68px)]",
    avatarInner: "rounded-full border border-white/55",
    label: "mt-1 mx-auto w-fit min-w-[56px] rounded-[8px] border border-[#d8bd78] bg-[linear-gradient(180deg,#fee58d_0%,#d3a83b_100%)] px-1 py-0 text-center text-[#5b3500] shadow-[0_6px_10px_rgba(0,0,0,0.18)]",
    cardsWrap: "left-[calc(100%+1px)] top-[50%] -translate-y-1/2 desktop-landscape:left-[calc(100%+6px)]",
    cardsRow: "flex flex-col items-center",
    overlap: "-mt-7 sm:-mt-8 desktop-landscape:-mt-[2.95rem]",
    stateWrap: "top-[-20px]",
    hiddenCardClass: "",
    hiddenCardStyles: [
      { transform: "translate(0, -3px) rotate(75deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(85deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(95deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(105deg)", zIndex: 4 }
    ],
    visibleCardStyles: [
      { transform: "translate(0, -3px) rotate(85deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(88deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(92deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(95deg)", zIndex: 4 }
    ]
  },
  {
    // 3 — right-upper (x-axis pair, opposite left-upper)
    wrapper: "right-[2%] top-[38%] z-[18] w-[20%] min-w-[92px] max-w-[122px] -translate-y-1/2 desktop-landscape:right-[10%] desktop-landscape:top-[53%] desktop-landscape:w-[112px] desktop-landscape:bottom-auto",
    avatarShell: "mx-auto h-[clamp(30px,10.5cqw,62px)] w-[clamp(30px,10.5cqw,62px)] rounded-full border-[2px] border-[#ffe3a2] bg-[linear-gradient(180deg,#f4be66_0%,#915d18_100%)] p-[2px] shadow-[0_8px_12px_rgba(0,0,0,0.24)] desktop-landscape:h-[clamp(40px,9.5cqh,68px)] desktop-landscape:w-[clamp(40px,9.5cqh,68px)]",
    avatarInner: "rounded-full border border-white/55",
    label: "mt-1 mx-auto w-fit min-w-[56px] rounded-[8px] border border-[#d8bd78] bg-[linear-gradient(180deg,#fee58d_0%,#d3a83b_100%)] px-1 py-0 text-center text-[#5b3500] shadow-[0_6px_10px_rgba(0,0,0,0.18)]",
    cardsWrap: "right-[calc(100%+1px)] top-[50%] -translate-y-1/2 desktop-landscape:right-[calc(100%+6px)]",
    cardsRow: "flex flex-col items-center",
    overlap: "-mt-7 sm:-mt-8 desktop-landscape:-mt-[2.95rem]",
    stateWrap: "top-[-20px]",
    hiddenCardClass: "",
    hiddenCardStyles: [
      { transform: "translate(0, -3px) rotate(-75deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(-85deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(-95deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(-105deg)", zIndex: 4 }
    ],
    visibleCardStyles: [
      { transform: "translate(0, -3px) rotate(-85deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(-88deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(-92deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(-95deg)", zIndex: 4 }
    ]
  },
  {
    // 4 — right-lower (below the x-axis pair)
    wrapper: "right-[2%] top-[62%] z-[18] w-[20%] min-w-[92px] max-w-[122px] -translate-y-1/2 desktop-landscape:right-[10%] desktop-landscape:top-[74%] desktop-landscape:w-[112px] desktop-landscape:bottom-auto",
    avatarShell: "mx-auto h-[clamp(30px,10.5cqw,62px)] w-[clamp(30px,10.5cqw,62px)] rounded-full border-[2px] border-[#ffe3a2] bg-[linear-gradient(180deg,#f4be66_0%,#915d18_100%)] p-[2px] shadow-[0_8px_12px_rgba(0,0,0,0.24)] desktop-landscape:h-[clamp(40px,9.5cqh,68px)] desktop-landscape:w-[clamp(40px,9.5cqh,68px)]",
    avatarInner: "rounded-full border border-white/55",
    label: "mt-1 mx-auto w-fit min-w-[56px] rounded-[8px] border border-[#d8bd78] bg-[linear-gradient(180deg,#fee58d_0%,#d3a83b_100%)] px-1 py-0 text-center text-[#5b3500] shadow-[0_6px_10px_rgba(0,0,0,0.18)]",
    cardsWrap: "right-[calc(100%+1px)] top-[50%] -translate-y-1/2 desktop-landscape:right-[calc(100%+6px)]",
    cardsRow: "flex flex-col items-center",
    overlap: "-mt-7 sm:-mt-8 desktop-landscape:-mt-[2.95rem]",
    stateWrap: "top-[-20px]",
    hiddenCardClass: "",
    hiddenCardStyles: [
      { transform: "translate(0, -3px) rotate(-75deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(-85deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(-95deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(-105deg)", zIndex: 4 }
    ],
    visibleCardStyles: [
      { transform: "translate(0, -3px) rotate(-85deg)", zIndex: 1 },
      { transform: "translate(0, -1px) rotate(-88deg)", zIndex: 2 },
      { transform: "translate(0, 1px) rotate(-92deg)", zIndex: 3 },
      { transform: "translate(0, 3px) rotate(-95deg)", zIndex: 4 }
    ]
  }
];

function getAvatarImage(avatar, seatIndex) {
  const fallback = [
    "/newAssets/avatars/avatar1.webp",
    "/newAssets/avatars/avatar2.webp",
    "/newAssets/avatars/avatar3.webp",
    "/newAssets/avatars/avatar4.webp",
    "/newAssets/avatars/avatar5.webp",
    "/newAssets/avatars/avatar6.webp"
  ];

  return avatarMap[avatar] || fallback[seatIndex % fallback.length];
}

function getOpponentActionLabel(lastAction) {
  if (!lastAction) {
    return "WAIT";
  }

  switch (lastAction.type) {
    case "blind":
      return "BLIND";
    case "chaal":
      return "CHAAL";
    case "raise":
      return "RAISE";
    case "show":
      return "SHOW";
    case "see":
      return "SEEN";
    case "pack":
      return "PACK";
    case "sideshow":
    case "sideshow-requested":
      return "SIDE";
    case "sideshow-denied":
      return "DENY";
    case "sideshow-accepted":
      return "ACCEPT";
    case "timeout":
      return "TIME";
    default:
      return lastAction.type.slice(0, 5).toUpperCase();
  }
}

function getHandLabelTone(handLabel) {
  const normalized = String(handLabel || "").trim().toLowerCase();
  if (normalized === "trail" || normalized === "pure sequence") {
    return {
      className:
        "border-[#ffe888]/45 bg-[linear-gradient(180deg,#fff2a8_0%,#d0a22e_100%)] text-[#5c3900]",
    };
  }
  if (normalized === "sequence" || normalized === "color") {
    return {
      className:
        "border-[#9ff5c8]/35 bg-[linear-gradient(180deg,rgba(18,88,62,0.96),rgba(8,42,32,0.98))] text-[#d6ffe8]",
    };
  }
  if (normalized === "pair") {
    return {
      className:
        "border-[#9fd4ff]/35 bg-[linear-gradient(180deg,rgba(18,52,88,0.96),rgba(8,28,42,0.98))] text-[#d8f0ff]",
    };
  }
  return {
    className:
      "border-[#d8bd78]/35 bg-[linear-gradient(180deg,rgba(36,28,18,0.96),rgba(18,12,8,0.98))] text-[#f2dfae]",
  };
}

/** Arc fan like a held hand. `centered` places cards from a 0-width anchor so the fan stays mid. */
function getFanCardStyles(count, { compact = false, centered = false } = {}) {
  const n = Math.max(1, count);
  const maxAngle = compact
    ? n >= 5
      ? 12
      : n === 4
        ? 10
        : n === 3
          ? 8
          : 5
    : n >= 5
      ? 16
      : n === 4
        ? 14
        : n === 3
          ? 11
          : 8;
  const lift = compact ? 3 : 6;
  // Distance between card centers when using absolute centered fan.
  const spacingExpr = compact
    ? "14px"
    : "var(--user-fan-step, 42px)";

  return Array.from({ length: n }, (_, index) => {
    const t = n === 1 ? 0.5 : index / (n - 1);
    const angle = -maxAngle + t * (maxAngle * 2);
    const arc = Math.abs(angle) / Math.max(maxAngle, 1);
    const y = Math.round(arc * lift);
    const style = {
      transform: `rotate(${angle.toFixed(2)}deg) translateY(${y}px)`,
      transformOrigin: "50% 100%",
      zIndex: index + 1,
    };

    if (centered) {
      const offsetIndex = index - (n - 1) / 2;
      style.left = `calc(${offsetIndex} * ${spacingExpr})`;
      style.bottom = "0px";
      style.position = "absolute";
      // Center each card on its anchor point.
      style.marginLeft = "0";
      style.transform = `translateX(-50%) rotate(${angle.toFixed(2)}deg) translateY(${y}px)`;
    }

    return style;
  });
}

function TurnClock({ turnClock, isUser, className }) {
  const progress = Math.max(0, Math.min(100, turnClock?.progress ?? 0));
  const ringBackground = `conic-gradient(${turnClock?.isCritical ? "#ff7c70" : "#ffdf86"} ${progress}%, rgba(255,255,255,0.14) ${progress}% 100%)`;

  return (
    <div className={`absolute left-1/2 z-[28] -translate-x-1/2 ${className}`}>
      <div className="relative flex h-full w-full items-center justify-center rounded-full shadow-[0_10px_20px_rgba(0,0,0,0.26)]">
        <span className="absolute inset-0 rounded-full opacity-95" style={{ background: ringBackground }} />
        <span className="absolute inset-[5px] rounded-full border border-white/18 bg-[rgba(7,30,34,0.2)]" />
        <strong className="relative text-[8px] font-black text-[#fff1c1] sm:text-[9px]">
          {turnClock?.secondsRemaining ?? 0}
        </strong>
      </div>
    </div>
  );
}

export default function Seat({
  seat,
  isUser,
  isRoundComplete,
  turnClock,
  roundStatus,
  winnerId,
  sideShowResult,
  dealtCount = null,
  cardsPerSeat = 3,
  publicCardMode = "none",
  registerCardAnchor,
  actionNotice = null,
}) {
  const layout = seatLayouts[seat.seatIndex] || seatLayouts[0];
  const isWinner = Boolean(winnerId && winnerId === seat.id);
  const isStarting = roundStatus === "starting";
  const isDealing = roundStatus === "dealing";
  const shouldRevealCards = Boolean(isRoundComplete || seat.seen);
  const hasVisibleCards = Boolean(shouldRevealCards && seat.cards?.some((card) => !card.hidden));
  const cardsRevealed = hasVisibleCards;
  const isSideSeat = !isUser && seat.seatIndex >= 1 && seat.seatIndex <= 4;
  const publicCards = Array.isArray(seat.publicCards) ? seat.publicCards.filter(Boolean) : [];
  const isFlipperVariant = publicCardMode === "flipper_blue_card";
  const showPublicCards = publicCardMode === "third_card_rank_joker" && publicCards.length > 0 && !isStarting && !isDealing;
  const rawHandCards = Array.isArray(seat.cards) ? seat.cards : [];
  const handCardCount = rawHandCards.length || 3;
  const dealtCardCount = Number.isInteger(dealtCount) ? Math.max(0, Math.min(cardsPerSeat, dealtCount)) : 0;
  const handCardsToRender = hasVisibleCards
    ? rawHandCards.map((card, index) => ({
        ...card,
        displayType: "hand",
        renderKey: `${seat.id}-hand-${index}-${card.id || "card"}`
      }))
    : isStarting
      ? []
      : isDealing
        ? Array.from({ length: dealtCardCount }).map((_, index) => ({
            id: `${seat.id}-dealt-hidden-${index}`,
            hidden: true,
            displayType: "hand",
            renderKey: `${seat.id}-dealt-${index}`
          }))
        : Array.from({ length: handCardCount }).map((_, index) => ({
            id: `${seat.id}-hidden-${index}`,
            hidden: true,
            displayType: "hand",
            renderKey: `${seat.id}-hidden-slot-${index}`
          }));
  const publicCardsToRender = showPublicCards
    ? publicCards.map((card, index) => ({
        ...card,
        id: card.id || `${seat.id}-public-${index}`,
        displayType: "public",
        cardAccent: index === 0 ? "joker" : "reserve",
        renderKey: `${seat.id}-public-${index}-${card.id || "card"}`
      }))
    : [];
  // Flipper blue card — always shown as a separate card with blue accent.
  // During active play opponents get a hidden placeholder (server sends hidden:true).
  // During a side show, the reveal payload includes the flipper card for both participants.
  const sideShowReveal =
    sideShowResult?.reveals?.find((reveal) => reveal.playerId === seat.id) || null;
  const sideShowFlipperCard =
    sideShowReveal?.flipperCard && !sideShowReveal.flipperCard.hidden
      ? sideShowReveal.flipperCard
      : null;
  const rawFlipperCard = isFlipperVariant ? sideShowFlipperCard || seat.flipperCard || null : null;
  const flipperCardsToRender = rawFlipperCard && !isStarting && !isDealing
    ? [{
        ...rawFlipperCard,
        displayType: "flipper",
        cardAccent: "flipper",
        renderKey: `${seat.id}-flipper-${rawFlipperCard.id || "card"}`
      }]
    : [];
  const cardsToRender = [
    ...handCardsToRender,
    ...publicCardsToRender,
    ...flipperCardsToRender,
  ];
  const revealedCardStyles = getFanCardStyles(cardsToRender.length || 3, {
    compact: !isUser,
    centered: isUser && cardsRevealed,
  });
  // Opponents keep original left-to-right reveal beside the seat; user gets centered bottom fan.
  const cardsRowClass = cardsRevealed
    ? isUser
      ? "relative h-0 w-0 items-end gap-0"
      : "flex items-end justify-center gap-0"
    : layout.cardsRow;
  const userFanStepClass =
    isUser && cardsRevealed
      ? cardsToRender.length >= 4
        ? "[--user-fan-step:24px] sm:[--user-fan-step:30px] desktop-landscape:[--user-fan-step:34px]"
        : "[--user-fan-step:28px] sm:[--user-fan-step:36px] desktop-landscape:[--user-fan-step:42px]"
      : "";
  const cardsWrapClass =
    cardsRevealed && isSideSeat
      ? seat.seatIndex <= 2
        ? "z-[21] left-[calc(100%-2px)] top-1/2 -translate-y-1/2 desktop-landscape:left-[calc(100%+6px)]"
        : "z-[21] right-[calc(100%-2px)] top-1/2 -translate-y-1/2 desktop-landscape:right-[calc(100%+6px)]"
      : cardsRevealed && isUser
        ? `left-1/2 -bottom-[5.35rem] z-[26] h-0 w-0 transform-none sm:-bottom-[6.25rem] desktop-landscape:-bottom-[6.35rem]! ${userFanStepClass}`
        : layout.cardsWrap;
  const dealingShiftClass = isDealing
    ? cardsToRender.length === 1
      ? "-translate-y-[2px]"
      : cardsToRender.length === 2
        ? "-translate-y-[3px]"
        : cardsToRender.length === 3
          ? "-translate-y-[4px]"
          : ""
    : "";
  const seatState = seat.packed ? "PACK" : seat.seen ? "SEEN" : "BLIND";
  const sideShowStatus = sideShowResult
    ? sideShowResult.winnerId === seat.id
      ? "WIN"
      : sideShowResult.loserId === seat.id
        ? "LOSS"
        : null
    : null;
  const displayName = (() => {
    const raw =
      typeof seat.name === "string" && seat.name.trim()
        ? seat.name.trim()
        : `Player ${String(seat.seatIndex).padStart(2, "0")}`;
    const cleaned = raw
      .replace(/\b[Bb][Oo][Tt]\b/g, " ")
      .replace(/\s+/g, " ")
      .trim();
    return cleaned || raw;
  })();
  const handLabel = typeof seat.handLabel === "string" ? seat.handLabel.trim() : "";
  const showHandLabel =
    Boolean(handLabel) &&
    !isStarting &&
    !isDealing &&
    (isUser ? seat.seen : (cardsRevealed || isRoundComplete));
  const handLabelTone = getHandLabelTone(handLabel);

  return (
    <div
      ref={(node) => {
        if (typeof registerCardAnchor === "function" && seat) {
          if (seat.id) registerCardAnchor(seat.id, node);
          if (seat.playerId) registerCardAnchor(seat.playerId, node);
          if (seat.seatIndex !== undefined) {
            registerCardAnchor(seat.seatIndex, node);
            registerCardAnchor(`index-${seat.seatIndex}`, node);
          }
        }
      }}
      data-seat-id={seat.id || seat.playerId}
      data-seat-index={seat.seatIndex}
      className={`absolute ${layout.wrapper} ${
        isFlipperVariant && isUser
          ? "bottom-[21%]! sm:bottom-[19%]! desktop-landscape:bottom-[20%]!"
          : ""
      }`}
    >
      <div className="relative">
        <div
          ref={(node) => {
            if (typeof registerCardAnchor === "function" && seat?.id) {
              registerCardAnchor(seat.id, node);
            }
          }}
          className={`absolute z-[20] ${cardsWrapClass} ${isDealing || cardsRevealed ? "overflow-visible" : ""}`}
          data-card-count={cardsToRender.length}
        >
          <div className={cardsRowClass}>
            {cardsToRender.map((card, index) => {
              const fanStyle = cardsRevealed
                ? revealedCardStyles[Math.min(index, revealedCardStyles.length - 1)]
                : null;
              const cardStyle =
                isUser && !cardsRevealed && card.displayType === "flipper"
                  ? layout.hiddenCardStyles?.[index] ?? layout.hiddenCardStyles?.[layout.hiddenCardStyles.length - 1]
                  : card.hidden
                    ? layout.hiddenCardStyles?.[index] ?? layout.hiddenCardStyles?.[layout.hiddenCardStyles.length - 1]
                    : cardsRevealed
                      ? fanStyle
                      : hasVisibleCards
                        ? layout.visibleCardStyles?.[index] ?? layout.visibleCardStyles?.[layout.visibleCardStyles.length - 1]
                        : card.displayType === "public" || card.displayType === "flipper"
                          ? revealedCardStyles[Math.min(index, revealedCardStyles.length - 1)]
                          : undefined;
              const opponentLtrOverlap =
                index === 0
                  ? "ml-0"
                  : isFlipperVariant && cardsToRender.length >= 4
                    ? "-ml-[0.82rem] sm:-ml-[0.95rem] desktop-landscape:-ml-[1.45rem]"
                    : cardsToRender.length >= 4
                      ? "-ml-[0.9rem] sm:-ml-[0.95rem] desktop-landscape:-ml-[1.45rem]"
                      : "-ml-[0.78rem] sm:-ml-[0.95rem] desktop-landscape:-ml-[1.1rem]";

              return (
              <div
                key={card.renderKey || `${seat.id}-${index}`}
                className={[
                  "origin-center motion-safe:animate-[seat-card-land_220ms_cubic-bezier(0.22,0.86,0.3,1)]",
                  cardsRevealed ? "shrink-0" : "",
                  cardsRevealed
                    ? isUser
                      ? "absolute w-max [&>*]:origin-[50%_100%] [&>*]:shadow-[0_10px_18px_rgba(0,0,0,0.28),inset_0_2px_0_rgba(255,255,255,0.18)]"
                      : `${opponentLtrOverlap} [&>*]:origin-[50%_100%] [&>*]:shadow-[0_10px_18px_rgba(0,0,0,0.28),inset_0_2px_0_rgba(255,255,255,0.18)]`
                    : index === 0
                      ? ""
                      : layout.overlap,
                  dealingShiftClass,
                  !isUser && card.cardAccent === "flipper" && !cardsRevealed ? "ml-1.5 sm:ml-2" : "",
                ].filter(Boolean).join(" ")}
                style={
                  cardsRevealed && isUser && fanStyle
                    ? {
                        left: fanStyle.left,
                        bottom: fanStyle.bottom,
                        zIndex: fanStyle.zIndex,
                      }
                    : cardsRevealed
                      ? { zIndex: fanStyle?.zIndex }
                      : undefined
                }
              >
                <PlayingCard
                  card={card}
                  revealed={card.displayType === "public" || card.displayType === "flipper" || (hasVisibleCards && shouldRevealCards)}
                  compact={!isUser}
                  sizeVariant={isUser ? "default" : isFlipperVariant ? "opponent-flipper" : "opponent"}
                  className={
                    card.hidden
                      ? layout.hiddenCardClass
                      : card.cardAccent === "flipper"
                        ? "shadow-[0_0_12px_rgba(20,90,160,0.45)]"
                        : card.cardAccent === "joker"
                          ? "ring-1 ring-[#7ef6eb]/80"
                          : card.cardAccent === "reserve"
                            ? "ring-1 ring-[#ffd08a]/85"
                            : ""
                  }
                  style={
                    cardStyle
                      ? {
                          transform: cardStyle.transform,
                          transformOrigin: cardStyle.transformOrigin,
                          zIndex: cardStyle.zIndex,
                        }
                      : undefined
                  }
                />
              </div>
              );
            })}
          </div>
        </div>

        <div
          data-seat-avatar={seat.id || seat.playerId}
          data-seat-avatar-index={seat.seatIndex}
          className={`${layout.avatarShell} relative`}
        >
          {seat.isTurn ? (
            <TurnClock
              turnClock={turnClock}
              isUser={isUser}
              className="inset-0 h-full w-full"
            />
          ) : null}
          <div
            className={[
              "relative h-full w-full overflow-hidden",
              layout.avatarInner,
              isWinner ? "shadow-[0_0_24px_rgba(255,235,146,0.72)]" : "",
              seat.packed ? "opacity-70" : ""
            ].join(" ")}
          >
            <Image
              src={getAvatarImage(seat.avatar, seat.seatIndex)}
              alt={`${seat.name} avatar`}
              fill
              className="object-cover"
              sizes={isUser ? "(max-width: 768px) 100px, 100px" : "(max-width: 768px) 62px, 62px"}
            />
          </div>
        </div>

        <div className={layout.label}>
          <strong className={`block truncate font-black leading-[1.05] ${isUser ? "text-[10px] sm:text-[11px]" : "text-[9px] sm:text-[10px]"}`}>
            {displayName}
          </strong>
          {showHandLabel ? (
            <span
              className={`mx-auto mt-[2px] block w-fit max-w-full truncate rounded-full border px-1.5 py-[1.5px] text-[6.5px] font-black uppercase leading-[1] tracking-[0.08em] sm:text-[7.5px] ${handLabelTone.className}`}
            >
              {handLabel}
            </span>
          ) : (
            <span className={`mt-[1px] block font-black uppercase leading-[1] tracking-[0.08em] ${isUser ? "text-[7.5px] sm:text-[8.5px]" : "text-[7px] sm:text-[8px]"}`}>
              {isUser ? seatState : getOpponentActionLabel(seat.lastAction)}
            </span>
          )}
        </div>

        {actionNotice ? (
          <div
            className={`absolute left-1/2 z-[30] -translate-x-1/2 ${
              isUser ? "bottom-[calc(100%+8px)]" : "bottom-[calc(100%+6px)]"
            }`}
          >
            <div className="whitespace-nowrap rounded-full border border-[#ffe888]/35 bg-black/92 px-2 py-0.5 text-[8px] font-black uppercase tracking-[0.12em] text-[#fff2be] shadow-[0_8px_16px_rgba(0,0,0,0.45)] sm:text-[9px]">
              {actionNotice}
            </div>
          </div>
        ) : null}

        {seat.seen && !seat.packed && !isUser && actionNotice !== "SEEN" ? (
          <div className="absolute left-1/2 top-[-10px] z-[26] -translate-x-1/2 rounded-full border border-[#ffe888]/30 bg-black/92 px-2 py-0.5 text-[8px] font-black uppercase tracking-[0.14em] text-[#fff2be]">
            Seen
          </div>
        ) : null}

        {isWinner || sideShowStatus || !seat.connected ? (
          <div
            className={`pointer-events-none absolute left-1/2 z-[27] flex -translate-x-1/2 flex-col items-center gap-1 ${
              isUser ? "top-[calc(100%+4px)]" : "top-[calc(100%+8px)]"
            }`}
          >
            {isWinner ? (
              <div className="whitespace-nowrap rounded-full border border-[#ffe888]/40 bg-[linear-gradient(180deg,#fff2a8_0%,#d0a22e_100%)] px-3 py-1 text-[9px] font-black uppercase tracking-[0.18em] text-[#5c3900] shadow-[0_10px_20px_rgba(0,0,0,0.28)]">
                Winner
              </div>
            ) : null}

            {sideShowStatus ? (
              <div
                className={`whitespace-nowrap rounded-full px-3 py-1 text-[9px] font-black uppercase tracking-[0.18em] ${
                  sideShowStatus === "WIN"
                    ? "bg-[#d9ff87] text-[#294400]"
                    : "bg-[#ff9e9e] text-[#651010]"
                }`}
              >
                Side {sideShowStatus}
              </div>
            ) : null}

            {!seat.connected ? (
              <div className="whitespace-nowrap rounded-full border border-[#ffad9f]/30 bg-[rgba(87,20,20,0.88)] px-2.5 py-1 text-[8px] font-black uppercase tracking-[0.18em] text-[#ffe0d6]">
                OFFLINE
              </div>
            ) : null}
          </div>
        ) : null}
      </div>
    </div>
  );
}

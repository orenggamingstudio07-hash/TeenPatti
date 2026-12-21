"use client";

const suitMap = {
  spades: "♠",
  hearts: "♥",
  diamonds: "♦",
  clubs: "♣",
};

const FLIPPER_FACE_STYLE = {
  background: "linear-gradient(180deg, #1a5fa8 0%, #0a2f5c 48%, #041828 100%)",
  color: "#ffffff",
};

export default function PlayingCard({
  card,
  revealed,
  compact = false,
  sizeVariant = "default",
  className = "",
  style,
  centerSuitOnly = false,
}) {
  const hidden = !revealed || card.hidden;
  const suitSymbol = suitMap[card.suit] || "♠";
  const isJokerCard = card.cardAccent === "joker";
  const isReserveCard = card.cardAccent === "reserve";
  const isFlipperCard = card.cardAccent === "flipper";

  const sizeClasses = (() => {
    if (sizeVariant === "joker") {
      return hidden
        ? "h-[33px] w-[23px] sm:h-[38px] sm:w-[26px]"
        : "h-[33px] w-[23px] p-[1px] sm:h-[38px] sm:w-[26px]";
    }
    if (sizeVariant === "opponent-flipper") {
      return hidden
        ? "h-[34px] w-[24px] sm:h-[42px] sm:w-[29px] desktop-landscape:h-[64px] desktop-landscape:w-[44px]"
        : "h-[38px] w-[26px] p-[2px] sm:h-[46px] sm:w-[32px] sm:p-[3px] desktop-landscape:h-[78px] desktop-landscape:w-[54px] desktop-landscape:p-[4px]";
    }
    if (sizeVariant === "opponent") {
      return hidden
        ? "h-[40px] w-[28px] sm:h-[46px] sm:w-[32px] desktop-landscape:h-[64px] desktop-landscape:w-[44px]"
        : "h-[46px] w-[32px] p-[3px] sm:h-[52px] sm:w-[36px] desktop-landscape:h-[78px] desktop-landscape:w-[54px] desktop-landscape:p-[4px]";
    }
    if (sizeVariant === "deck") {
      return "h-[52px] w-[36px] desktop-landscape:h-[40px] desktop-landscape:w-[28px]";
    }
    if (sizeVariant === "showdown") {
      return hidden
        ? "h-[64px] w-[46px] sm:h-[88px] sm:w-[62px]"
        : "h-[64px] w-[46px] p-[3.5px] sm:h-[88px] sm:w-[62px] sm:p-[5px]";
    }
    if (compact) {
      return hidden
        ? "h-[52px] w-[36px] sm:h-[60px] sm:w-[42px]"
        : "h-[52px] w-[36px] p-[5px] sm:h-[60px] sm:w-[42px]";
    }
    return hidden
      ? "h-[78px] w-[55px] sm:h-[94px] sm:w-[66px] desktop-landscape:h-[102px] desktop-landscape:w-[72px]"
      : "h-[78px] w-[55px] p-[5px] sm:h-[94px] sm:w-[66px] sm:p-[6px] desktop-landscape:h-[102px] desktop-landscape:w-[72px] desktop-landscape:p-[7px]";
  })();

  const cornerTopClass =
    sizeVariant === "opponent-flipper"
      ? "left-[2px] top-[1.5px] sm:left-[2.5px] sm:top-[2px] desktop-landscape:left-[4px] desktop-landscape:top-[3.5px]"
      : sizeVariant === "opponent"
      ? "left-[2.5px] top-[2px] desktop-landscape:left-[4px] desktop-landscape:top-[3.5px]"
      : sizeVariant === "showdown"
        ? "left-[3px] top-[2.5px] sm:left-[4.5px] sm:top-[4px]"
      : sizeVariant === "joker"
        ? "left-[1.5px] top-[1px]"
        : compact
          ? "left-[2.5px] top-[2px]"
          : "left-[4px] top-[3.5px] sm:left-[5px] sm:top-[5px]";

  const cornerBottomClass =
    sizeVariant === "opponent-flipper"
      ? "bottom-[1.5px] right-[2px] sm:bottom-[2px] sm:right-[2.5px] desktop-landscape:bottom-[3.5px] desktop-landscape:right-[4px]"
      : sizeVariant === "opponent"
      ? "bottom-[2px] right-[2.5px] desktop-landscape:bottom-[3.5px] desktop-landscape:right-[4px]"
      : sizeVariant === "showdown"
        ? "bottom-[2.5px] right-[3px] sm:bottom-[4px] sm:right-[4.5px]"
      : sizeVariant === "joker"
        ? "bottom-[1px] right-[1.5px]"
        : compact
          ? "bottom-[2px] right-[2.5px]"
          : "bottom-[3.5px] right-[4px] sm:bottom-[5px] sm:right-[5px]";

  const rankClass =
    sizeVariant === "joker"
      ? "text-[6px] leading-none sm:text-[7px]"
      : sizeVariant === "showdown"
        ? "text-[9.5px] leading-none sm:text-[13px]"
      : sizeVariant === "opponent-flipper"
        ? "text-[6.5px] leading-none sm:text-[7.5px] desktop-landscape:text-[12px]"
      : sizeVariant === "opponent"
        ? "text-[7.5px] leading-none sm:text-[8.5px] desktop-landscape:text-[12px]"
        : compact
          ? "text-[7.5px] leading-none sm:text-[8.5px]"
          : "text-[11px] leading-none sm:text-[13px] desktop-landscape:text-[15px]";

  const cornerSuitClass =
    sizeVariant === "joker"
      ? "text-[6px] leading-none sm:text-[7px]"
      : sizeVariant === "showdown"
        ? "text-[8px] leading-none sm:text-[10.5px]"
      : sizeVariant === "opponent-flipper"
        ? "text-[5.5px] leading-none sm:text-[6.5px] desktop-landscape:text-[9.5px]"
      : sizeVariant === "opponent"
        ? "text-[6px] leading-none sm:text-[7px] desktop-landscape:text-[9.5px]"
        : compact
          ? "text-[6px] leading-none sm:text-[7px]"
          : "text-[9px] leading-none sm:text-[11px] desktop-landscape:text-[12px]";

  const suitClass =
    sizeVariant === "joker"
      ? "text-[9px] sm:text-[11px]"
      : sizeVariant === "showdown"
        ? "text-[1.05rem] sm:text-[1.45rem]"
      : sizeVariant === "opponent-flipper"
        ? "text-[0.6rem] sm:text-[0.74rem] desktop-landscape:text-[1.25rem]"
      : sizeVariant === "opponent"
        ? "text-[0.72rem] sm:text-[0.82rem] desktop-landscape:text-[1.25rem]"
        : compact
          ? "text-[0.72rem] sm:text-[0.82rem]"
          : "text-[1.15rem] sm:text-[1.45rem] desktop-landscape:text-[1.65rem]";

  const surfaceClasses = isFlipperCard
    ? "border-0 text-white"
    : isJokerCard
      ? "border-0 bg-[linear-gradient(180deg,#d9fffb_0%,#90eee5_100%)] text-[#053436]"
      : isReserveCard
        ? "border-0 bg-[linear-gradient(180deg,#fff1cf_0%,#f3be67_100%)] text-[#4b2700]"
        : "border-0 bg-[linear-gradient(180deg,#fffefb,#f5ebde)] text-[#231514]";

  const isRedSuit = card.suit === "hearts" || card.suit === "diamonds";
  const inkClass = isFlipperCard
    ? "text-white"
    : isJokerCard
      ? "text-[#053436]"
      : isReserveCard
        ? "text-[#4b2700]"
        : isRedSuit
          ? "text-[#c4122f]"
          : "text-[#080808]";

  const radiusClass =
    sizeVariant === "joker"
      ? "rounded-[4px]"
      : sizeVariant === "deck"
        ? "rounded-[5px]"
        : sizeVariant === "showdown"
          ? "rounded-[7px] sm:rounded-[9px]"
        : sizeVariant === "opponent-flipper"
          ? "rounded-[5px] desktop-landscape:rounded-[8px]"
        : sizeVariant === "opponent"
          ? "rounded-[6px] desktop-landscape:rounded-[8px]"
          : compact
            ? "rounded-[6px]"
            : "rounded-[8px] sm:rounded-[10px]";

  const mergedStyle =
    isFlipperCard && !hidden ? { ...FLIPPER_FACE_STYLE, ...style } : style;

  if (hidden) {
    if (isFlipperCard) {
      return (
        <div
          className={[
            "relative shrink-0 overflow-hidden border-0 bg-[#16235e] p-0 m-0 drop-shadow-[0_12px_18px_rgba(0,0,0,0.28)]",
            radiusClass,
            sizeClasses,
            className,
          ].join(" ")}
          style={style}
        >
          <span className="absolute inset-0 bg-[linear-gradient(145deg,#1a5fa8_0%,#0a2f5c_42%,#041828_100%)]" />
          <span className="absolute inset-[2px] rounded-[inherit] border border-white/20 bg-[radial-gradient(circle_at_top,rgba(120,190,255,0.35),transparent_32%),linear-gradient(160deg,rgba(40,110,180,0.94)_0%,rgba(10,50,100,0.96)_52%,rgba(4,24,40,0.98)_100%)]" />
          <span
            className="absolute inset-[10%] rounded-[inherit] opacity-40"
            style={{
              backgroundImage:
                "repeating-linear-gradient(45deg, rgba(10,40,80,0.5) 0 6px, rgba(180,220,255,0.06) 6px 12px)",
            }}
          />
          <span className="absolute inset-[18%] rounded-[inherit] border border-[#7ec8ff]/40 bg-[linear-gradient(135deg,rgba(80,150,220,0.4),rgba(20,70,130,0.25))] shadow-[inset_0_0_0_1px_rgba(10,40,80,0.3)]" />
          <span className="absolute left-1/2 top-1/2 h-[26%] w-[26%] -translate-x-1/2 -translate-y-1/2 rotate-45 rounded-[4px] border border-[#9ad4ff]/45 bg-[linear-gradient(135deg,rgba(120,190,255,0.85),rgba(30,90,160,0.75))]" />
        </div>
      );
    }

    return (
      <div
        className={[
          "relative shrink-0 overflow-hidden border-0 bg-[#c41522] p-0 m-0 drop-shadow-[0_10px_16px_rgba(0,0,0,0.42)]",
          radiusClass,
          sizeClasses,
          className,
        ].join(" ")}
        style={style}
      >
        <img
          src="/newAssets/card-back.svg"
          alt=""
          aria-hidden="true"
          draggable={false}
          className="pointer-events-none block h-full w-full select-none object-fill"
        />
      </div>
    );
  }

  return (
    <div
      className={[
        "relative flex shrink-0 flex-col justify-between overflow-hidden",
        radiusClass,
        surfaceClasses,
        compact
          ? "shadow-[0_10px_18px_rgba(0,0,0,0.22)]"
          : "shadow-[0_10px_18px_rgba(0,0,0,0.26)]",
        sizeClasses,
        className,
      ].join(" ")}
      style={mergedStyle}
    >
      <div
        className={`absolute ${cornerTopClass} flex flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}
      >
        <span className={rankClass}>{card.rank}</span>
        {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
      </div>
      <div
        className={`pointer-events-none absolute inset-0 flex items-center justify-center font-black leading-none ${inkClass} ${suitClass}`}
      >
        {suitSymbol}
      </div>
      <div
        className={`absolute ${cornerBottomClass} flex rotate-180 flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}
      >
        <span className={rankClass}>{card.rank}</span>
        {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
      </div>
    </div>
  );
}

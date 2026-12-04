const suitMap = {
  spades: "♠",
  hearts: "♥",
  diamonds: "♦",
  clubs: "♣"
};

const FLIPPER_FACE_STYLE = {
  background: "linear-gradient(180deg, #1a5fa8 0%, #0a2f5c 48%, #041828 100%)",
  borderColor: "#4db8ff",
  color: "#ffffff",
};

export default function PlayingCard({ card, revealed, compact = false, className = "", style, centerSuitOnly = false }) {
  const hidden = !revealed || card.hidden;
  const suitSymbol = suitMap[card.suit] || "♠";
  const sizeClasses = compact
    ? "playing-card compact h-[52px] w-[36px] rounded-[6px] sm:h-[60px] sm:w-[42px]"
    : "playing-card h-[84px] w-[58px] rounded-[10px] sm:h-[96px] sm:w-[66px]";
  const rankClass = compact ? "text-[7.5px] leading-none sm:text-[8.5px]" : "text-[13px] leading-none sm:text-[15px]";
  const cornerSuitClass = compact ? "text-[6px] leading-none sm:text-[7px]" : "text-[11px] leading-none sm:text-[12px]";
  const suitClass = compact ? "text-[0.72rem] sm:text-[0.82rem]" : "text-[1.45rem] sm:text-[1.65rem]";
  const isJokerCard = card.cardAccent === "joker";
  const isReserveCard = card.cardAccent === "reserve";
  const isFlipperCard = card.cardAccent === "flipper";
  const accentClass = isFlipperCard
    ? "playing-card--flipper"
    : isJokerCard
      ? "playing-card--joker"
      : isReserveCard
        ? "playing-card--reserve"
        : "";

  const surfaceClasses = compact
    ? isFlipperCard
      ? "border-2 text-white"
      : isJokerCard
        ? "border-[#48d7d1] bg-[linear-gradient(180deg,#d8fffb_0%,#8cebe2_100%)] text-[#053436]"
        : isReserveCard
          ? "border-[#ffb867] bg-[linear-gradient(180deg,#fff0cc_0%,#f7be68_100%)] text-[#4b2700]"
          : "border-[#d2ae58] bg-[linear-gradient(180deg,#ffefb2_0%,#f1c764_100%)] text-[#080808]"
    : isFlipperCard
      ? "border-2 text-white"
      : isJokerCard
        ? "border-[#42d8d1] bg-[linear-gradient(180deg,#d9fffb_0%,#90eee5_100%)] text-[#053436]"
        : isReserveCard
          ? "border-[#ffb663] bg-[linear-gradient(180deg,#fff1cf_0%,#f3be67_100%)] text-[#4b2700]"
          : "border-[#d8b45b] bg-[linear-gradient(180deg,#ffefb5_0%,#f3cd69_100%)] text-[#080808]";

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

  const mergedStyle = isFlipperCard && !hidden
    ? { ...FLIPPER_FACE_STYLE, ...style }
    : style;

  if (hidden) {
    // Flipper card hidden back: blue-tinted so opponents know a blue Flipper card exists
    if (isFlipperCard) {
      return (
        <div
          className={[
            "hidden-playing-card hidden-playing-card--flipper relative overflow-hidden border border-[#4db8ff]/80 drop-shadow-[0_12px_18px_rgba(0,0,0,0.28)]",
            sizeClasses,
            className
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
          "hidden-playing-card relative overflow-hidden border border-[#d4b06a] drop-shadow-[0_12px_18px_rgba(0,0,0,0.28)]",
          sizeClasses,
          className
        ].join(" ")}
        style={style}
      >
        <span className="absolute inset-0 bg-[linear-gradient(145deg,#fff6dc_0%,#e3c17d_42%,#8b6329_100%)]" />
        <span className="absolute inset-[2px] rounded-[inherit] border border-white/28 bg-[radial-gradient(circle_at_top,rgba(255,255,255,0.42),transparent_32%),linear-gradient(160deg,rgba(255,247,225,0.94)_0%,rgba(226,192,119,0.96)_52%,rgba(118,79,24,0.98)_100%)]" />
        <span
          className="absolute inset-[10%] rounded-[inherit] opacity-40"
          style={{
            backgroundImage:
              "repeating-linear-gradient(45deg, rgba(112,72,20,0.38) 0 6px, rgba(255,244,216,0.06) 6px 12px)",
          }}
        />
        <span className="absolute inset-[18%] rounded-[inherit] border border-[#fff0c8]/50 bg-[linear-gradient(135deg,rgba(255,248,227,0.48),rgba(145,96,28,0.22))] shadow-[inset_0_0_0_1px_rgba(92,58,12,0.18)]" />
        <span className="absolute inset-[28%] rotate-45 rounded-[6px] border border-[#fff4d1]/58 bg-[linear-gradient(135deg,rgba(255,251,236,0.9),rgba(206,164,89,0.82))] shadow-[0_0_0_1px_rgba(109,76,23,0.12)]" />
        <span className="absolute left-1/2 top-1/2 h-[26%] w-[26%] -translate-x-1/2 -translate-y-1/2 rotate-45 rounded-[4px] border border-[#8d6424]/35 bg-[linear-gradient(135deg,rgba(255,246,220,0.92),rgba(177,124,44,0.72))]" />
      </div>
    );
  }

  if (compact) {
    return (
      <div
        className={[
          `relative shrink-0 overflow-hidden border ${surfaceClasses}`,
          "shadow-[0_10px_18px_rgba(0,0,0,0.22)]",
          sizeClasses,
          accentClass,
          className
        ].join(" ")}
        style={mergedStyle}
      >
        <div className={`playing-card__corner absolute left-[2.5px] top-[2px] flex flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}>
          <span className={rankClass}>{card.rank}</span>
          {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
        </div>
        <div className={`playing-card__suit pointer-events-none absolute inset-0 flex items-center justify-center font-black leading-none ${inkClass} ${suitClass}`}>
          {suitSymbol}
        </div>
        <div
          className={`playing-card__corner absolute bottom-[2px] right-[2.5px] flex rotate-180 flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}
        >
          <span className={rankClass}>{card.rank}</span>
          {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
        </div>
      </div>
    );
  }

  return (
    <div
      className={[
        `relative flex shrink-0 overflow-hidden border ${surfaceClasses}`,
        "shadow-[0_14px_28px_rgba(0,0,0,0.28)]",
        sizeClasses,
        accentClass,
        className
      ].join(" ")}
      style={mergedStyle}
    >
      <div className={`playing-card__corner absolute left-[5px] top-[5px] flex flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}>
        <span className={rankClass}>{card.rank}</span>
        {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
      </div>
      <div className={`playing-card__suit pointer-events-none absolute inset-0 flex items-center justify-center font-black leading-none ${inkClass} ${suitClass}`}>
        {suitSymbol}
      </div>
      <div
        className={`playing-card__corner absolute bottom-[5px] right-[5px] flex rotate-180 flex-col items-center gap-[1px] font-black leading-none ${inkClass}`}
      >
        <span className={rankClass}>{card.rank}</span>
        {centerSuitOnly ? null : <span className={cornerSuitClass}>{suitSymbol}</span>}
      </div>
    </div>
  );
}

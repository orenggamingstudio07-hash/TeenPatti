"use client";

const CONFETTI_COLORS = {
  win: ["#ffd56a", "#ff7a59", "#7ef0e4", "#fff1b0", "#ff9f43", "#9bffb0"],
  raise: ["#8eb6ff", "#6dff9a", "#7ef0e4", "#c8ddff", "#43d8cc", "#fff1b0"],
  tip: ["#ffe888", "#ffd56a", "#fff1b0", "#ff9f43", "#f7d98c", "#ffe0a8"],
};

export default function TableCelebration({ title, subtitle = "", tone = "win" }) {
  const colors = CONFETTI_COLORS[tone] || CONFETTI_COLORS.win;
  const isRaise = tone === "raise";
  const isTip = tone === "tip";

  const veilAnim =
    isRaise || isTip
      ? "animate-[celebration-veil_3.2s_ease-out_forwards]"
      : "animate-[celebration-veil_4.8s_ease-out_forwards]";

  const burstAnim =
    isRaise || isTip
      ? "animate-[celebration-burst_1.2s_ease-out_forwards]"
      : "animate-[celebration-burst_1.6s_ease-out_forwards]";

  const burstBg = isRaise
    ? "bg-[radial-gradient(circle,rgba(142,198,255,0.68)_0%,rgba(67,216,204,0.24)_34%,transparent_68%)]"
    : isTip
      ? "bg-[radial-gradient(circle,rgba(255,232,136,0.72)_0%,rgba(255,170,60,0.28)_34%,transparent_68%)]"
      : "bg-[radial-gradient(circle,rgba(255,222,120,0.7)_0%,rgba(255,170,60,0.28)_34%,transparent_68%)]";

  const bannerTone = isRaise
    ? "border-[rgba(142,198,255,0.62)] bg-[linear-gradient(180deg,rgba(18,52,88,0.96),rgba(8,24,42,0.98))] shadow-[0_22px_48px_rgba(0,0,0,0.42),0_0_40px_rgba(110,180,255,0.22)] animate-[celebration-banner_3s_cubic-bezier(0.22,0.8,0.2,1)_forwards]"
    : isTip
      ? "border-[rgba(255,222,140,0.65)] bg-[linear-gradient(180deg,rgba(110,52,10,0.96),rgba(42,16,4,0.98))] shadow-[0_22px_48px_rgba(0,0,0,0.42),0_0_40px_rgba(255,200,80,0.22)] animate-[celebration-banner_3s_cubic-bezier(0.22,0.8,0.2,1)_forwards]"
      : "border-[rgba(255,222,140,0.65)] bg-[linear-gradient(180deg,rgba(110,52,10,0.96),rgba(42,16,4,0.98))] shadow-[0_22px_48px_rgba(0,0,0,0.42),0_0_40px_rgba(255,200,80,0.22)] animate-[celebration-banner_4.6s_cubic-bezier(0.22,0.8,0.2,1)_forwards]";

  const titleTone = isRaise
    ? "text-[#d8ecff] [text-shadow:0_0_28px_rgba(110,180,255,0.45)]"
    : "text-[#ffe59a] [text-shadow:0_0_28px_rgba(255,210,90,0.55)]";

  return (
    <div
      className="pointer-events-none fixed inset-0 z-[55] overflow-hidden"
      aria-hidden="true"
    >
      <div
        className={`absolute inset-0 bg-[radial-gradient(ellipse_at_50%_28%,rgba(255,210,90,0.28)_0%,rgba(0,0,0,0.18)_42%,rgba(0,0,0,0.45)_100%)] ${veilAnim}`}
      />
      <div className="absolute inset-0 flex items-center justify-center">
        <div
          className={`h-[min(88vw,560px)] w-[min(88vw,560px)] rounded-full ${burstBg} ${burstAnim}`}
        />
      </div>
      <div className="absolute inset-x-0 top-[22%] z-[2] flex justify-center px-4">
        <div
          className={`flex min-w-[min(78vw,280px)] flex-col items-center gap-2 rounded-[24px] border px-7 py-[18px] text-center opacity-0 ${bannerTone}`}
        >
          <strong className={`text-[clamp(28px,6vw,44px)] font-black uppercase tracking-[0.14em] ${titleTone}`}>
            {title}
          </strong>
          {subtitle ? (
            <span className="text-[clamp(15px,3.2vw,20px)] font-extrabold tracking-[0.08em] text-[#fff4d0]">
              {subtitle}
            </span>
          ) : null}
        </div>
      </div>
      {Array.from({ length: 36 }, (_, index) => (
        <span
          key={`confetti-${tone}-${index}`}
          className="absolute -top-3 h-[14px] w-[9px] rounded-[2px] opacity-0 animate-[confetti-fall_2.4s_cubic-bezier(0.22,0.1,0.35,1)_forwards]"
          style={{
            left: `${4 + ((index * 29) % 92)}%`,
            animationDelay: `${(index % 10) * 110}ms`,
            animationDuration: `${2200 + (index % 6) * 280}ms`,
            background: colors[index % colors.length],
          }}
        />
      ))}
    </div>
  );
}

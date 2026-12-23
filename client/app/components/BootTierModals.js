"use client";

import { formatCurrencyAmount } from "../lib/platformLaunch";

function formatShortNumber(value, currency = "INR", lang = "en") {
  return formatCurrencyAmount(value || 0, currency, lang);
}

export function TableStakeModal({
  open,
  variantLabel = "Classic",
  tiers = [],
  balance = null,
  lowBalanceCheckEnabled = true,
  lowBalancePotPercent = 50,
  currency = "INR",
  lang = "en",
  onSelectTier,
  onClose,
}) {
  if (!open) {
    return null;
  }

  return (
    <div
      className="fixed inset-0 z-[90] flex items-center justify-center p-4"
      role="dialog"
      aria-modal="true"
      aria-label={`Select stakes for ${variantLabel}`}
    >
      <button
        type="button"
        className="absolute inset-0 cursor-pointer border-0 bg-black/72 backdrop-blur-[5px]"
        onClick={onClose}
        aria-label="Close table selector"
      />

      <div className="relative z-[1] w-full max-w-[460px] overflow-hidden rounded-[26px] border border-[#f5d37a]/42 bg-[radial-gradient(circle_at_50%_0%,rgba(168,28,40,0.45),transparent_58%),linear-gradient(180deg,rgba(58,10,16,0.98)_0%,rgba(18,3,6,0.99)_100%)] text-[#fff5df] shadow-[0_32px_72px_rgba(0,0,0,0.68),inset_0_1px_0_rgba(255,232,160,0.24)]">
        <div className="flex items-start justify-between gap-3 border-b border-[#f5d37a]/18 px-5 pb-4 pt-5">
          <div>
            <span className="inline-block rounded-full border border-[#f5d37a]/35 bg-black/40 px-2.5 py-0.5 text-[9px] font-black uppercase tracking-[0.18em] text-[#ffe599]">
              {variantLabel}
            </span>
            <h2 className="mt-2 m-0 text-[1.25rem] font-black tracking-[-0.01em] text-[#fff6df]">
              Select Table Stakes
            </h2>
            <p className="mt-1 mb-0 text-[12px] font-medium text-white/66">
              {lowBalanceCheckEnabled
                ? `Requires at least ${lowBalancePotPercent}% of the table max pot in your wallet.`
                : "Choose your boot and maximum pot amount to join."}
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close"
            className="grid h-8 w-8 shrink-0 cursor-pointer place-items-center rounded-full border border-[#f5d37a]/38 bg-black/40 text-xl leading-none text-[#ffe8a4] transition hover:bg-white/10"
          >
            ×
          </button>
        </div>

        <div className="flex items-center justify-between gap-2 bg-black/28 px-5 py-2.5 text-[11px]">
          <span className="font-bold uppercase tracking-[0.12em] text-white/58">Your Balance</span>
          <strong className="font-black tracking-[0.02em] text-[#ffecab] tabular-nums">
            {typeof balance === "number" ? formatShortNumber(balance, currency, lang) : "—"}
          </strong>
        </div>

        <div className="max-h-[58dvh] overflow-y-auto px-5 py-4">
          <div className="grid gap-2.5">
            {tiers.map((tier) => {
              const minRequired =
                typeof tier.minBalanceRequired === "number"
                  ? tier.minBalanceRequired
                  : Math.ceil((tier.maxPotAmount * lowBalancePotPercent) / 100);
              const isLocked =
                Boolean(lowBalanceCheckEnabled) &&
                typeof balance === "number" &&
                balance < minRequired;

              return (
                <button
                  key={`${tier.bootAmount}-${tier.maxPotAmount}`}
                  type="button"
                  onClick={() => onSelectTier(tier)}
                  className={`group flex w-full cursor-pointer items-center justify-between gap-3 rounded-[16px] border px-4 py-3 text-left transition active:translate-y-[1px] ${
                    isLocked
                      ? "border-[#ff9d7a]/26 bg-[linear-gradient(180deg,rgba(62,18,20,0.68),rgba(28,8,10,0.82))] hover:border-[#ffb394]/45"
                      : "border-[#f5d37a]/30 bg-[linear-gradient(180deg,rgba(104,22,30,0.72),rgba(42,8,12,0.86))] hover:border-[#ffe28a]/75 hover:bg-[linear-gradient(180deg,rgba(132,28,38,0.85),rgba(56,10,16,0.92))]"
                  }`}
                >
                  <div className="flex min-w-0 items-center gap-3">
                    <div
                      className={`grid h-11 w-11 shrink-0 place-items-center rounded-full border-2 text-[12px] font-black shadow-[0_6px_14px_rgba(0,0,0,0.38)] ${
                        isLocked
                          ? "border-[#ffaa8c]/45 bg-[linear-gradient(180deg,#6e2620,#3b110f)] text-[#ffd0c2]"
                          : "border-[#ffe599] bg-[linear-gradient(180deg,#f5c95e_0%,#b57410_100%)] text-[#361b00]"
                      }`}
                    >
                      {formatShortNumber(tier.bootAmount, currency, lang)}
                    </div>
                    <div className="min-w-0">
                      <div className="flex items-center gap-2">
                        <strong className="text-[14px] font-black text-[#fff6df]">
                          Boot {formatShortNumber(tier.bootAmount, currency, lang)}
                        </strong>
                        {isLocked ? (
                          <span className="rounded-full border border-[#ff9d7a]/40 bg-[#5c1a16]/90 px-1.5 py-0.5 text-[8px] font-black uppercase tracking-[0.12em] text-[#ffc9ba]">
                            Low Bal
                          </span>
                        ) : null}
                      </div>
                      <span className="mt-0.5 block text-[11px] font-semibold text-white/66">
                        Max Pot {formatShortNumber(tier.maxPotAmount, currency, lang)}
                      </span>
                    </div>
                  </div>

                  <div className="shrink-0 text-right">
                    {lowBalanceCheckEnabled ? (
                      <>
                        <span className={`block text-[9px] font-black uppercase tracking-[0.12em] ${isLocked ? "text-[#ffb8a4]" : "text-[#8ff5b0]"}`}>
                          Min {formatShortNumber(minRequired, currency, lang)}
                        </span>
                        <span className="mt-1 inline-flex rounded-full border border-white/14 bg-black/35 px-2.5 py-0.5 text-[10px] font-black uppercase tracking-[0.1em] text-[#ffe599]">
                          {isLocked ? "Add Cash" : "Play"}
                        </span>
                      </>
                    ) : (
                      <span className="inline-flex rounded-full border border-[#ffe599]/40 bg-[linear-gradient(180deg,#d8961c,#9a5e08)] px-3 py-1 text-[10px] font-black uppercase tracking-[0.12em] text-[#fff8e4]">
                        Play
                      </span>
                    )}
                  </div>
                </button>
              );
            })}
          </div>
        </div>
      </div>
    </div>
  );
}

export function LowBalanceModal({
  open,
  bootAmount = 0,
  maxPotAmount = 0,
  currentBalance = 0,
  minBalanceRequired = 0,
  shortfall = 0,
  lowBalancePotPercent = 50,
  currency = "INR",
  lang = "en",
  message = "",
  onChooseLowerTable,
  onClose,
  onExitToWallet = null,
}) {
  if (!open) {
    return null;
  }

  const resolvedRequired =
    minBalanceRequired > 0
      ? minBalanceRequired
      : Math.ceil((maxPotAmount * lowBalancePotPercent) / 100);
  const resolvedShortfall =
    shortfall > 0
      ? shortfall
      : Math.max(0, resolvedRequired - currentBalance);
  const displayShortfall = formatShortNumber(resolvedShortfall, currency, lang);

  return (
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4"
      role="alertdialog"
      aria-modal="true"
      aria-label="Low balance"
    >
      <button
        type="button"
        className="absolute inset-0 cursor-pointer border-0 bg-black/78 backdrop-blur-[6px]"
        onClick={onClose}
        aria-label="Close low balance popup"
      />

      <div className="relative z-[1] w-full max-w-[390px] overflow-hidden rounded-[26px] border border-[#f5d37a]/48 bg-[radial-gradient(circle_at_50%_-10%,rgba(214,68,52,0.42),transparent_56%),linear-gradient(180deg,rgba(64,12,18,0.98)_0%,rgba(18,3,6,0.99)_100%)] px-5 pb-5 pt-6 text-center text-[#fff5df] shadow-[0_32px_72px_rgba(0,0,0,0.72),inset_0_1px_0_rgba(255,232,160,0.28)]">
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-full border-2 border-[#ffe28a]/75 bg-[radial-gradient(circle_at_35%_25%,#ffec9c_0%,#d48a14_65%,#7a4304_100%)] text-[#361b00] shadow-[0_0_28px_rgba(255,196,68,0.38)]">
          <svg className="h-7 w-7" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M12 9v4m0 4h.01M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z" />
          </svg>
        </div>

        <span className="mt-3 inline-block rounded-full border border-[#ff9d7a]/38 bg-[#5a1612]/80 px-2.5 py-0.5 text-[9px] font-black uppercase tracking-[0.18em] text-[#ffd1c2]">
          Low Balance
        </span>

        <h2 className="mt-2 m-0 text-[1.3rem] font-black tracking-[-0.01em] text-[#fff6df]">
          Insufficient Balance
        </h2>

        <p className="mt-2 mb-0 text-[13px] font-medium leading-relaxed text-white/80">
          {message || (
            <>
              Your balance is low to play this table. Add{" "}
              <strong className="font-black text-[#ffe494]">{displayShortfall}</strong> to play.
            </>
          )}
        </p>

        <div className="mt-4 grid gap-1.5 rounded-[16px] border border-[#f5d37a]/22 bg-black/38 p-3 text-[12px]">
          {bootAmount > 0 && maxPotAmount > 0 ? (
            <div className="flex items-center justify-between gap-2">
              <span className="text-white/60">Selected Table</span>
              <span className="font-bold text-[#fff2c8]">
                Boot {formatShortNumber(bootAmount, currency, lang)} · Pot {formatShortNumber(maxPotAmount, currency, lang)}
              </span>
            </div>
          ) : null}
          <div className="flex items-center justify-between gap-2">
            <span className="text-white/60">Current Balance</span>
            <span className="font-bold text-white/90 tabular-nums">
              {formatShortNumber(currentBalance, currency, lang)}
            </span>
          </div>
          {resolvedRequired > 0 ? (
            <div className="flex items-center justify-between gap-2">
              <span className="text-white/60">Required ({lowBalancePotPercent}% of Pot)</span>
              <span className="font-bold text-[#ffe494] tabular-nums">
                {formatShortNumber(resolvedRequired, currency, lang)}
              </span>
            </div>
          ) : null}
          {resolvedShortfall > 0 ? (
            <div className="mt-1 flex items-center justify-between gap-2 border-t border-[#f5d37a]/18 pt-2">
              <span className="font-black uppercase tracking-[0.08em] text-[#ffbda8]">Add to Play</span>
              <strong className="text-[14px] font-black text-[#ffe699] tabular-nums">
                {displayShortfall}
              </strong>
            </div>
          ) : null}
        </div>

        <div className="mt-4 grid gap-2">
          {onChooseLowerTable ? (
            <button
              type="button"
              onClick={onChooseLowerTable}
              className="min-h-[44px] w-full cursor-pointer rounded-full border border-[#ffe899]/75 bg-[linear-gradient(180deg,#ffea92_0%,#c98612_100%)] px-4 text-[12px] font-black uppercase tracking-[0.12em] text-[#3a1d00] shadow-[0_12px_24px_rgba(0,0,0,0.4)] transition hover:brightness-105 active:translate-y-[1px]"
            >
              Choose Lower Table
            </button>
          ) : null}
          <div className="flex gap-2">
            {onExitToWallet ? (
              <button
                type="button"
                onClick={onExitToWallet}
                className="min-h-[42px] flex-1 cursor-pointer rounded-full border border-[#6dff9a]/40 bg-[linear-gradient(180deg,#1d7c3e,#0f4924)] px-4 text-[11px] font-black uppercase tracking-[0.1em] text-[#effff4] transition hover:brightness-110 active:translate-y-[1px]"
              >
                Add Balance
              </button>
            ) : null}
            <button
              type="button"
              onClick={onClose}
              className="min-h-[42px] flex-1 cursor-pointer rounded-full border border-white/18 bg-white/[0.08] px-4 text-[11px] font-black uppercase tracking-[0.1em] text-white/86 transition hover:bg-white/[0.14] active:translate-y-[1px]"
            >
              Close
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

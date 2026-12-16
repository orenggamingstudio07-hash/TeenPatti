"use client";

import { VARIANT_OPTIONS } from "../lib/variants";

export default function VariantPickerModal({
  open,
  selectedVariant,
  onClose,
  onSelect,
}) {
  if (!open) {
    return null;
  }

  return (
    <div
      className="fixed inset-0 z-[80] flex items-end justify-center overflow-y-auto bg-[radial-gradient(circle_at_top,rgba(255,186,83,0.14),transparent_26%),rgba(20,3,8,0.82)] p-3 backdrop-blur-[10px] md:items-center md:p-[clamp(16px,3vw,32px)]"
      role="presentation"
    >
      <div
        className="relative m-auto max-h-[calc(100dvh-24px)] w-full max-w-[40rem] overflow-y-auto rounded-t-[26px] rounded-b-[18px] border-[3px] border-[rgba(242,199,92,0.92)] bg-[radial-gradient(circle_at_top_right,rgba(255,210,112,0.12),transparent_28%),linear-gradient(180deg,rgba(118,10,18,0.96),rgba(49,6,11,0.98))] p-[clamp(22px,3vw,30px)] shadow-[inset_0_1px_0_rgba(255,255,255,0.16),0_30px_64px_rgba(0,0,0,0.44)] md:max-h-[min(760px,calc(100dvh-32px))] md:rounded-[28px]"
        role="dialog"
        aria-modal="true"
        aria-label="Choose variation"
      >
        <button
          className="absolute right-[14px] top-[14px] flex h-[42px] w-[42px] cursor-pointer items-center justify-center rounded-full border-2 border-[rgba(255,231,176,0.28)] bg-white/8 text-[26px] leading-none text-white transition hover:bg-white/15"
          type="button"
          onClick={onClose}
          aria-label="Close variation modal"
        >
          ×
        </button>

        <div className="mb-[22px] flex flex-col gap-1.5 pr-[42px]">
          <p className="m-0 text-xs font-semibold uppercase tracking-[0.16em] text-[#ffd66d] md:font-extrabold">
            Teen Patti
          </p>
          <h2 className="m-0 text-[26px] font-semibold leading-[0.95] text-white md:text-[clamp(28px,3.2vw,40px)] md:font-bold">
            Choose a game type
          </h2>
          <p className="m-0 text-[15px] text-[rgba(255,244,221,0.84)]">
            Pick classic Teen Patti or switch to a public variant with wildcard, lowball, or cycle-based rules.
          </p>
        </div>

        <div className="grid gap-3">
          {VARIANT_OPTIONS.map((variant) => {
            const active = selectedVariant === variant.id;

            return (
              <button
                key={variant.id}
                type="button"
                onClick={() => onSelect(variant.id)}
                className={[
                  "cursor-pointer rounded-[20px] border px-4 py-4 text-left transition",
                  active
                    ? "border-[#ffd778]/45 bg-[linear-gradient(180deg,rgba(102,53,20,0.95),rgba(42,22,11,0.98))] shadow-[0_18px_34px_rgba(0,0,0,0.28)]"
                    : "border-white/10 bg-[linear-gradient(180deg,rgba(39,15,20,0.94),rgba(18,9,14,0.98))] hover:border-[#ffd778]/25",
                ].join(" ")}
              >
                <strong className="block text-lg font-black uppercase tracking-[0.14em] text-[#fff3d7]">
                  {variant.label}
                </strong>
                <span className="mt-1 block text-sm text-white/72">
                  {variant.summary}
                </span>
              </button>
            );
          })}
        </div>
      </div>
    </div>
  );
}

import { useEffect, useMemo, useState } from "react";
import {
  createTournament,
  fetchTournamentDetail,
  updateTournament,
} from "../api/client";

const VARIANTS = [
  { id: "classic", label: "Classic" },
  { id: "ak47", label: "AK47" },
  { id: "muflis", label: "Muflis" },
  { id: "flipper", label: "Flipper" },
  { id: "jhandu", label: "Jhandu" },
];

function toLocalDateTimeInput(dateOrOffsetMinutes) {
  const date =
    typeof dateOrOffsetMinutes === "number"
      ? new Date(Date.now() + dateOrOffsetMinutes * 60 * 1000)
      : new Date(dateOrOffsetMinutes);
  if (Number.isNaN(date.getTime())) return "";
  const pad = (n) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function computeBracketPreview(maxPlayers) {
  const n = Math.max(2, Math.min(125, Number(maxPlayers) || 100));
  const r1Tables = Math.ceil(n / 5);
  if (r1Tables <= 1) {
    return `${n} players → 1 Final Table → 1 Champion`;
  }
  if (r1Tables <= 5) {
    return `${n} players → R1: ${r1Tables} tables (${r1Tables} winners) → Final: 1 table → 1 Champion`;
  }
  const r2Tables = Math.ceil(r1Tables / 5);
  return `${n} players → R1: ${r1Tables} tables (${r1Tables} winners) → R2: ${r2Tables} tables (${r2Tables} winners) → Final: 1 table → 1 Champion`;
}

export function TournamentFormPage({
  mode = "create",
  tournamentId = null,
  currency = "INR",
  onBack,
  onSaved,
  onOpenDetails,
}) {
  const isEdit = mode === "edit" && Boolean(tournamentId);
  const [loading, setLoading] = useState(isEdit);
  const [submitting, setSubmitting] = useState(false);
  const [existing, setExisting] = useState(null);
  const [error, setError] = useState("");

  const [form, setForm] = useState(() => ({
    name: "Royal Teen Patti Championship",
    variantId: "classic",
    maxPlayers: 100,
    entryFee: 500,
    prizePool: 50000,
    bootAmount: 100,
    round1StartAt: toLocalDateTimeInput(10),
    round2StartAt: toLocalDateTimeInput(25),
    finalStartAt: toLocalDateTimeInput(40),
  }));

  useEffect(() => {
    if (!isEdit || !tournamentId) return;
    let cancelled = false;
    setLoading(true);
    setError("");
    fetchTournamentDetail(tournamentId)
      .then((detail) => {
        if (cancelled) return;
        setExisting(detail);
        setForm({
          name: detail.name || "",
          variantId: detail.variantId || "classic",
          maxPlayers: detail.maxPlayers ?? 100,
          entryFee: detail.entryFee ?? 0,
          prizePool: detail.prizePool ?? 0,
          bootAmount: detail.bootAmount ?? 100,
          round1StartAt: toLocalDateTimeInput(detail.round1StartAt),
          round2StartAt: toLocalDateTimeInput(detail.round2StartAt),
          finalStartAt: toLocalDateTimeInput(detail.finalStartAt),
        });
      })
      .catch((err) => {
        if (!cancelled) {
          setError(err.message || "Unable to load tournament.");
        }
      })
      .finally(() => {
        if (!cancelled) {
          setLoading(false);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [isEdit, tournamentId]);

  const bracketPreview = useMemo(() => computeBracketPreview(form.maxPlayers), [form.maxPlayers]);
  const isFinished = existing && (existing.status === "completed" || existing.status === "cancelled");
  const isStarted = existing && existing.status !== "registration_open";
  const hasRegisteredPlayers = existing && Number(existing.registeredCount || 0) > 0;

  const handleSubmit = async (event) => {
    event.preventDefault();
    setSubmitting(true);
    setError("");
    try {
      const payload = {
        name: form.name.trim(),
        variantId: form.variantId,
        maxPlayers: Number(form.maxPlayers),
        entryFee: Number(form.entryFee),
        prizePool: Number(form.prizePool),
        bootAmount: Number(form.bootAmount),
        round1StartAt: new Date(form.round1StartAt).toISOString(),
        round2StartAt: new Date(form.round2StartAt).toISOString(),
        finalStartAt: new Date(form.finalStartAt).toISOString(),
      };
      const saved = isEdit
        ? await updateTournament(tournamentId, payload)
        : await createTournament(payload);
      if (typeof onSaved === "function") {
        onSaved(saved);
      }
    } catch (err) {
      setError(err.message || `Failed to ${isEdit ? "update" : "create"} tournament.`);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="space-y-6 animate-fade-up">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={onBack}
            className="inline-flex items-center gap-1.5 rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2 text-xs font-semibold text-[var(--color-ink)] shadow-sm transition hover:bg-[#f4f7f5]"
          >
            <svg className="h-3.5 w-3.5" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2">
              <path d="M15 18l-6-6 6-6" strokeLinecap="round" strokeLinejoin="round" />
            </svg>
            Back to Tournaments
          </button>
          <div>
            <h2 className="text-2xl font-extrabold tracking-tight text-[var(--color-ink)]">
              {isEdit ? "Edit Tournament" : "Add Tournament"}
            </h2>
            <p className="text-xs text-[var(--color-muted)]">{bracketPreview}</p>
          </div>
        </div>

        {isEdit && tournamentId && typeof onOpenDetails === "function" ? (
          <button
            type="button"
            onClick={() => onOpenDetails(tournamentId)}
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2 text-xs font-semibold text-emerald-800 hover:bg-emerald-100"
          >
            View Live Bracket &amp; Leaderboard
          </button>
        ) : null}
      </div>

      {error ? (
        <div className="rounded-2xl border border-rose-200 bg-rose-50 px-5 py-3.5 text-sm font-medium text-rose-800">
          {error}
        </div>
      ) : null}

      {loading ? (
        <div className="rounded-2xl border border-[var(--color-line)] bg-white p-12 text-center text-sm text-[var(--color-muted)] shadow-[var(--shadow-card)]">
          Loading tournament configuration…
        </div>
      ) : (
        <form
          onSubmit={handleSubmit}
          className="rounded-2xl border border-[var(--color-line)] bg-white p-6 shadow-[var(--shadow-card)]"
        >
          <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--color-line)] pb-4">
            <div>
              <h3 className="text-base font-bold text-[var(--color-ink)]">Tournament Configuration</h3>
              <p className="text-xs text-[var(--color-muted)]">
                3-round knockout format with 5 seats per table (up to 125 players).
              </p>
            </div>
            {!isFinished ? (
              <div className="flex flex-wrap gap-1.5">
                {[25, 50, 100, 125].map((preset) => (
                  <button
                    key={preset}
                    type="button"
                    onClick={() => setForm((prev) => ({ ...prev, maxPlayers: preset }))}
                    className={`rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                      Number(form.maxPlayers) === preset
                        ? "bg-[var(--accent)] text-white"
                        : "border border-[var(--color-line)] bg-[#f4f7f5] text-[var(--color-ink)] hover:bg-emerald-50"
                    }`}
                  >
                    {preset} Players
                  </button>
                ))}
              </div>
            ) : null}
          </div>

          {isFinished ? (
            <div className="mt-4 rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-xs font-medium text-amber-800">
              This tournament is already <strong>{existing.status}</strong> and can no longer be edited.
            </div>
          ) : null}

          <div className="mt-5 grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Tournament Name</span>
              <input
                type="text"
                required
                minLength={3}
                maxLength={80}
                disabled={isFinished}
                value={form.name}
                onChange={(e) => setForm((prev) => ({ ...prev, name: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Game Variant</span>
              <select
                disabled={isFinished || isStarted}
                value={form.variantId}
                onChange={(e) => setForm((prev) => ({ ...prev, variantId: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              >
                {VARIANTS.map((v) => (
                  <option key={v.id} value={v.id}>
                    {v.label}
                  </option>
                ))}
              </select>
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Max Players (2–125)</span>
              <input
                type="number"
                required
                min={Math.max(2, Number(existing?.registeredCount || 2))}
                max={125}
                disabled={isFinished}
                value={form.maxPlayers}
                onChange={(e) => setForm((prev) => ({ ...prev, maxPlayers: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Entry Fee ({currency})</span>
              <input
                type="number"
                required
                min={0}
                disabled={isFinished || hasRegisteredPlayers}
                value={form.entryFee}
                onChange={(e) => setForm((prev) => ({ ...prev, entryFee: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
              {hasRegisteredPlayers ? (
                <span className="block text-[11px] font-normal text-amber-700">
                  Locked once players have registered.
                </span>
              ) : null}
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Separate Winning Prize ({currency})</span>
              <input
                type="number"
                required
                min={0}
                disabled={isFinished}
                value={form.prizePool}
                onChange={(e) => setForm((prev) => ({ ...prev, prizePool: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Table Boot Amount ({currency})</span>
              <input
                type="number"
                required
                min={10}
                disabled={isFinished}
                value={form.bootAmount}
                onChange={(e) => setForm((prev) => ({ ...prev, bootAmount: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Round 1 Start Time</span>
              <input
                type="datetime-local"
                required
                disabled={isFinished}
                value={form.round1StartAt}
                onChange={(e) => setForm((prev) => ({ ...prev, round1StartAt: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Round 2 Scheduled Time</span>
              <input
                type="datetime-local"
                required
                disabled={isFinished}
                value={form.round2StartAt}
                onChange={(e) => setForm((prev) => ({ ...prev, round2StartAt: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>

            <label className="space-y-1.5 text-xs font-semibold text-[var(--color-muted)]">
              <span>Final Round Scheduled Time</span>
              <input
                type="datetime-local"
                required
                disabled={isFinished}
                value={form.finalStartAt}
                onChange={(e) => setForm((prev) => ({ ...prev, finalStartAt: e.target.value }))}
                className="w-full rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2.5 text-sm font-medium text-[var(--color-ink)] outline-none focus:border-[var(--accent)] disabled:bg-slate-50"
              />
            </label>
          </div>

          <div className="mt-6 flex flex-wrap items-center justify-end gap-3 border-t border-[var(--color-line)] pt-5">
            <button
              type="button"
              onClick={onBack}
              className="rounded-xl border border-[var(--color-line)] bg-white px-4 py-2.5 text-sm font-semibold text-[var(--color-ink)] hover:bg-[#f4f7f5]"
            >
              Cancel
            </button>
            {!isFinished ? (
              <button
                type="submit"
                disabled={submitting}
                className="rounded-xl bg-[var(--accent)] px-5 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:bg-[var(--color-brand-700)] disabled:opacity-50"
              >
                {submitting
                  ? isEdit
                    ? "Saving Changes…"
                    : "Creating Tournament…"
                  : isEdit
                    ? "Save Changes"
                    : "Create Tournament"}
              </button>
            ) : null}
          </div>
        </form>
      )}
    </div>
  );
}

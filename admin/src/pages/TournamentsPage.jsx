import { useCallback, useEffect, useState } from "react";
import { deleteTournament, fetchTournaments } from "../api/client";
import { formatAmount } from "../utils/format";

const STATUS_BADGES = {
  registration_open: "bg-emerald-50 text-emerald-700 border-emerald-200",
  round_1_live: "bg-amber-50 text-amber-800 border-amber-200",
  round_2_scheduled: "bg-sky-50 text-sky-700 border-sky-200",
  round_2_live: "bg-amber-50 text-amber-800 border-amber-200",
  final_scheduled: "bg-violet-50 text-violet-700 border-violet-200",
  final_live: "bg-rose-50 text-rose-700 border-rose-200",
  completed: "bg-slate-100 text-slate-700 border-slate-200",
  cancelled: "bg-rose-50 text-rose-700 border-rose-200",
};

function formatStatusLabel(status) {
  return String(status || "").replaceAll("_", " ").replace(/\b\w/g, (c) => c.toUpperCase());
}

function formatDateTime(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("en-IN", {
    day: "2-digit",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
  });
}

export function TournamentsPage({
  currency = "INR",
  onAddTournament,
  onEditTournament,
  onViewTournament,
}) {
  const [tournaments, setTournaments] = useState([]);
  const [variantFilter, setVariantFilter] = useState("all");
  const [loading, setLoading] = useState(true);
  const [deletingId, setDeletingId] = useState(null);
  const [confirmDeleteItem, setConfirmDeleteItem] = useState(null);
  const [error, setError] = useState("");
  const [successMessage, setSuccessMessage] = useState("");

  const loadList = useCallback(async (variant = variantFilter) => {
    setLoading(true);
    setError("");
    try {
      const data = await fetchTournaments(variant);
      setTournaments(Array.isArray(data?.items) ? data.items : []);
    } catch (err) {
      setError(err.message || "Unable to load tournaments. Ensure serverJavaNew is running on :4100.");
    } finally {
      setLoading(false);
    }
  }, [variantFilter]);

  useEffect(() => {
    void loadList(variantFilter);
  }, [loadList, variantFilter]);

  const handleConfirmDelete = async () => {
    if (!confirmDeleteItem) return;
    setDeletingId(confirmDeleteItem.id);
    setError("");
    setSuccessMessage("");
    try {
      await deleteTournament(confirmDeleteItem.id);
      setSuccessMessage(`Tournament "${confirmDeleteItem.name}" deleted.`);
      setConfirmDeleteItem(null);
      await loadList(variantFilter);
    } catch (err) {
      setError(err.message || "Failed to delete tournament.");
    } finally {
      setDeletingId(null);
    }
  };

  return (
    <div className="space-y-6 animate-fade-up">
      {/* Header */}
      <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
        <div>
          <h2 className="text-[1.75rem] font-extrabold tracking-tight text-[var(--color-ink)]">
            Tournaments
          </h2>
          <p className="mt-1 text-sm text-[var(--color-muted)]">
            Manage 3-round knockout Teen Patti tournaments, entry fees, winning prizes, brackets, and leaderboards.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <select
            aria-label="Filter by variant"
            value={variantFilter}
            onChange={(e) => setVariantFilter(e.target.value)}
            className="rounded-xl border border-[var(--color-line)] bg-white px-3 py-2 text-xs font-semibold text-[var(--color-ink)] shadow-sm outline-none focus:border-[var(--accent)]"
          >
            <option value="all">All Variants</option>
            <option value="classic">Classic</option>
            <option value="ak47">AK47</option>
            <option value="muflis">Muflis</option>
            <option value="flipper">Flipper</option>
            <option value="jhandu">Jhandu</option>
          </select>

          <button
            type="button"
            onClick={onAddTournament}
            className="inline-flex items-center justify-center gap-2 rounded-xl bg-[var(--accent)] px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition-all hover:bg-[var(--color-brand-700)]"
          >
            <svg className="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.3">
              <path d="M12 5v14M5 12h14" strokeLinecap="round" />
            </svg>
            Add Tournament
          </button>
        </div>
      </div>

      {error ? (
        <div className="rounded-2xl border border-rose-200 bg-rose-50 px-5 py-3.5 text-sm font-medium text-rose-800">
          {error}
        </div>
      ) : null}

      {successMessage ? (
        <div className="rounded-2xl border border-emerald-200 bg-emerald-50 px-5 py-3.5 text-sm font-medium text-emerald-800">
          {successMessage}
        </div>
      ) : null}

      {/* Table-Wise Tournaments Listing */}
      <div className="overflow-hidden rounded-2xl border border-[var(--color-line)] bg-white shadow-[var(--shadow-card)]">
        <div className="overflow-x-auto">
          <table className="w-full min-w-[860px] text-left text-sm">
            <thead>
              <tr className="border-b border-[var(--color-line)] bg-[#f7faf8] text-[11px] font-bold uppercase tracking-[0.1em] text-[var(--color-muted)]">
                <th className="px-5 py-3.5">Tournament</th>
                <th className="px-4 py-3.5">Variant</th>
                <th className="px-4 py-3.5">Status</th>
                <th className="px-4 py-3.5">Players &amp; Tables</th>
                <th className="px-4 py-3.5 text-right">Entry Fee</th>
                <th className="px-4 py-3.5 text-right">Winning Prize</th>
                <th className="px-4 py-3.5">Schedule (R1 / R2 / Final)</th>
                <th className="px-5 py-3.5 text-right">Actions</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--color-line)]/70">
              {loading ? (
                <tr>
                  <td colSpan={8} className="px-5 py-12 text-center text-sm text-[var(--color-muted)]">
                    Loading tournaments…
                  </td>
                </tr>
              ) : tournaments.length === 0 ? (
                <tr>
                  <td colSpan={8} className="px-5 py-14 text-center">
                    <p className="font-semibold text-[var(--color-ink)]">No tournaments found</p>
                    <p className="mt-1 text-xs text-[var(--color-muted)]">
                      Click &ldquo;Add Tournament&rdquo; to schedule a new 3-round tournament.
                    </p>
                  </td>
                </tr>
              ) : (
                tournaments.map((item) => {
                  const badgeClass =
                    STATUS_BADGES[item.status] || "bg-slate-100 text-slate-700 border-slate-200";
                  return (
                    <tr
                      key={item.id}
                      className="transition-colors hover:bg-[#f9fbfa]"
                    >
                      <td className="px-5 py-4">
                        <button
                          type="button"
                          onClick={() => onViewTournament(item.id)}
                          className="text-left group"
                        >
                          <p className="font-bold text-[var(--color-ink)] group-hover:text-[var(--accent)]">
                            {item.name}
                          </p>
                          <p className="mt-0.5 text-[11px] font-mono text-[var(--color-muted)]">
                            {item.id}
                            {item.championName ? ` · 🏆 ${item.championName}` : ""}
                          </p>
                        </button>
                      </td>

                      <td className="px-4 py-4">
                        <span className="inline-flex rounded-lg bg-[#f0f5f2] px-2.5 py-1 text-xs font-bold uppercase tracking-wide text-[var(--color-ink)]">
                          {item.variantId}
                        </span>
                      </td>

                      <td className="px-4 py-4">
                        <span
                          className={`inline-flex rounded-full border px-2.5 py-0.5 text-[11px] font-bold ${badgeClass}`}
                        >
                          {formatStatusLabel(item.status)}
                        </span>
                      </td>

                      <td className="px-4 py-4 text-xs">
                        <p className="font-bold tabular-nums text-[var(--color-ink)]">
                          {item.registeredCount} / {item.maxPlayers} players
                        </p>
                        <p className="mt-0.5 text-[11px] text-[var(--color-muted)]">
                          R1: {item.expectedRound1Tables} table{item.expectedRound1Tables === 1 ? "" : "s"} (5/table)
                        </p>
                      </td>

                      <td className="px-4 py-4 text-right font-semibold tabular-nums text-[var(--color-ink)]">
                        {formatAmount(item.entryFee, currency)}
                      </td>

                      <td className="px-4 py-4 text-right font-extrabold tabular-nums text-emerald-700">
                        {formatAmount(item.prizePool, currency)}
                      </td>

                      <td className="px-4 py-4 text-[11px] text-[var(--color-muted)]">
                        <div className="space-y-0.5">
                          <p>
                            <span className="font-semibold text-[var(--color-ink)]">R1:</span>{" "}
                            {formatDateTime(item.round1StartAt)}
                          </p>
                          <p>
                            <span className="font-semibold text-[var(--color-ink)]">R2:</span>{" "}
                            {formatDateTime(item.round2StartAt)}
                          </p>
                          <p>
                            <span className="font-semibold text-[var(--color-ink)]">Final:</span>{" "}
                            {formatDateTime(item.finalStartAt)}
                          </p>
                        </div>
                      </td>

                      <td className="px-5 py-4">
                        <div className="flex items-center justify-end gap-1.5">
                          <button
                            type="button"
                            title="View tournament details & leaderboard"
                            aria-label={`View details for ${item.name}`}
                            onClick={() => onViewTournament(item.id)}
                            className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-[var(--color-line)] bg-white text-[var(--color-ink)] transition hover:border-sky-300 hover:bg-sky-50 hover:text-sky-700"
                          >
                            <svg className="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9">
                              <path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7-10-7-10-7Z" strokeLinejoin="round" />
                              <circle cx="12" cy="12" r="3" />
                            </svg>
                          </button>

                          <button
                            type="button"
                            title="Edit tournament"
                            aria-label={`Edit ${item.name}`}
                            onClick={() => onEditTournament(item.id)}
                            className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-[var(--color-line)] bg-white text-[var(--color-ink)] transition hover:border-emerald-300 hover:bg-emerald-50 hover:text-emerald-700"
                          >
                            <svg className="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9">
                              <path d="M12 20h9" strokeLinecap="round" />
                              <path
                                d="M16.5 3.5a2.12 2.12 0 1 1 3 3L7 19l-4 1 1-4 12.5-12.5Z"
                                strokeLinecap="round"
                                strokeLinejoin="round"
                              />
                            </svg>
                          </button>

                          <button
                            type="button"
                            title="Delete tournament"
                            aria-label={`Delete ${item.name}`}
                            disabled={deletingId === item.id}
                            onClick={() => setConfirmDeleteItem(item)}
                            className="inline-flex h-8 w-8 items-center justify-center rounded-lg border border-rose-200 bg-rose-50/70 text-rose-600 transition hover:bg-rose-100 hover:text-rose-700 disabled:opacity-50"
                          >
                            <svg className="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9">
                              <path d="M3 6h18M8 6V4h8v2M19 6l-1 14H6L5 6" strokeLinecap="round" strokeLinejoin="round" />
                              <path d="M10 11v6M14 11v6" strokeLinecap="round" />
                            </svg>
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Delete Confirmation Modal */}
      {confirmDeleteItem ? (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[#0f2a20]/50 p-4 backdrop-blur-[2px]">
          <div className="w-full max-w-md rounded-2xl border border-[var(--color-line)] bg-white p-6 shadow-xl">
            <h3 className="text-lg font-extrabold text-[var(--color-ink)]">Delete Tournament?</h3>
            <p className="mt-2 text-sm text-[var(--color-muted)]">
              Are you sure you want to permanently delete{" "}
              <strong className="text-[var(--color-ink)]">{confirmDeleteItem.name}</strong>? Any
              registered players in an unfinished tournament will have their entry fees refunded.
            </p>
            <div className="mt-5 flex justify-end gap-2.5">
              <button
                type="button"
                disabled={Boolean(deletingId)}
                onClick={() => setConfirmDeleteItem(null)}
                className="rounded-xl border border-[var(--color-line)] bg-white px-4 py-2 text-xs font-semibold text-[var(--color-ink)] hover:bg-[#f4f7f5]"
              >
                Cancel
              </button>
              <button
                type="button"
                disabled={Boolean(deletingId)}
                onClick={() => void handleConfirmDelete()}
                className="rounded-xl bg-rose-600 px-4 py-2 text-xs font-semibold text-white shadow-sm hover:bg-rose-700 disabled:opacity-50"
              >
                {deletingId ? "Deleting…" : "Delete Tournament"}
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </div>
  );
}

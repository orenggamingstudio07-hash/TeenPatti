import { useCallback, useEffect, useState } from "react";
import {
  cancelTournament,
  deleteTournament,
  fetchTournamentDetail,
  startTournamentStage,
} from "../api/client";
import { formatAmount } from "../utils/format";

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

export function TournamentDetailPage({
  tournamentId,
  currency = "INR",
  onBack,
  onEdit,
  onDeleted,
}) {
  const [detail, setDetail] = useState(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");

  const loadDetail = useCallback(async () => {
    if (!tournamentId) return;
    setLoading(true);
    setError("");
    try {
      const data = await fetchTournamentDetail(tournamentId);
      setDetail(data);
    } catch (err) {
      setError(err.message || "Unable to load tournament details.");
    } finally {
      setLoading(false);
    }
  }, [tournamentId]);

  useEffect(() => {
    void loadDetail();
  }, [loadDetail]);

  const handleStartStage = async () => {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      const updated = await startTournamentStage(tournamentId);
      setDetail(updated);
      setNotice(`Started stage (${formatStatusLabel(updated.status)}).`);
    } catch (err) {
      setError(err.message || "Failed to start next stage.");
    } finally {
      setBusy(false);
    }
  };

  const handleCancel = async () => {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      const updated = await cancelTournament(tournamentId, "Cancelled by admin");
      setDetail(updated);
      setNotice("Tournament cancelled and entry fees refunded.");
    } catch (err) {
      setError(err.message || "Failed to cancel tournament.");
    } finally {
      setBusy(false);
    }
  };

  const handleDelete = async () => {
    setBusy(true);
    setError("");
    try {
      await deleteTournament(tournamentId);
      if (typeof onDeleted === "function") {
        onDeleted();
      }
    } catch (err) {
      setError(err.message || "Failed to delete tournament.");
      setBusy(false);
    }
  };

  const canStartStage =
    detail &&
    (detail.status === "registration_open" ||
      detail.status === "round_2_scheduled" ||
      detail.status === "final_scheduled");
  const canCancel = detail && detail.status !== "completed" && detail.status !== "cancelled";

  return (
    <div className="space-y-6 animate-fade-up">
      {/* Top Action Bar */}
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
            <p className="text-[11px] font-bold uppercase tracking-wider text-[var(--color-muted)]">
              {detail?.id || tournamentId} · {detail?.variantId || ""}
            </p>
            <h2 className="text-2xl font-extrabold tracking-tight text-[var(--color-ink)]">
              {detail?.name || "Tournament Details"}
            </h2>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => void loadDetail()}
            className="rounded-xl border border-[var(--color-line)] bg-white px-3.5 py-2 text-xs font-semibold text-[var(--color-ink)] hover:bg-[#f4f7f5]"
          >
            Refresh
          </button>
          {canStartStage ? (
            <button
              type="button"
              disabled={busy}
              onClick={() => void handleStartStage()}
              className="rounded-xl bg-[var(--accent)] px-3.5 py-2 text-xs font-semibold text-white shadow-sm hover:bg-[var(--color-brand-700)] disabled:opacity-50"
            >
              Start Next Stage Now
            </button>
          ) : null}
          <button
            type="button"
            onClick={() => onEdit(tournamentId)}
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2 text-xs font-semibold text-emerald-800 hover:bg-emerald-100"
          >
            Edit
          </button>
          {canCancel ? (
            <button
              type="button"
              disabled={busy}
              onClick={() => void handleCancel()}
              className="rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2 text-xs font-semibold text-amber-800 hover:bg-amber-100 disabled:opacity-50"
            >
              Cancel &amp; Refund
            </button>
          ) : null}
          <button
            type="button"
            disabled={busy}
            onClick={() => setConfirmDelete(true)}
            className="rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2 text-xs font-semibold text-rose-700 hover:bg-rose-100 disabled:opacity-50"
          >
            Delete
          </button>
        </div>
      </div>

      {error ? (
        <div className="rounded-2xl border border-rose-200 bg-rose-50 px-5 py-3.5 text-sm font-medium text-rose-800">
          {error}
        </div>
      ) : null}

      {notice ? (
        <div className="rounded-2xl border border-emerald-200 bg-emerald-50 px-5 py-3.5 text-sm font-medium text-emerald-800">
          {notice}
        </div>
      ) : null}

      {loading || !detail ? (
        <div className="rounded-2xl border border-[var(--color-line)] bg-white p-12 text-center text-sm text-[var(--color-muted)] shadow-[var(--shadow-card)]">
          Loading tournament details…
        </div>
      ) : (
        <>
          {/* Summary KPI Cards */}
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
            <div className="rounded-2xl border border-[var(--color-line)] bg-white p-4 shadow-[var(--shadow-card)]">
              <p className="text-[11px] font-bold uppercase text-[var(--color-muted)]">Status</p>
              <p className="mt-1 text-base font-extrabold text-[var(--color-ink)]">
                {formatStatusLabel(detail.status)}
              </p>
            </div>
            <div className="rounded-2xl border border-[var(--color-line)] bg-white p-4 shadow-[var(--shadow-card)]">
              <p className="text-[11px] font-bold uppercase text-[var(--color-muted)]">Players</p>
              <p className="mt-1 text-base font-extrabold tabular-nums text-[var(--color-ink)]">
                {detail.registeredCount} / {detail.maxPlayers}
              </p>
            </div>
            <div className="rounded-2xl border border-[var(--color-line)] bg-white p-4 shadow-[var(--shadow-card)]">
              <p className="text-[11px] font-bold uppercase text-[var(--color-muted)]">Entry Fee</p>
              <p className="mt-1 text-base font-extrabold tabular-nums text-[var(--color-ink)]">
                {formatAmount(detail.entryFee, currency)}
              </p>
            </div>
            <div className="rounded-2xl border border-[var(--color-line)] bg-white p-4 shadow-[var(--shadow-card)]">
              <p className="text-[11px] font-bold uppercase text-[var(--color-muted)]">Winning Prize</p>
              <p className="mt-1 text-base font-extrabold tabular-nums text-emerald-700">
                {formatAmount(detail.prizePool, currency)}
              </p>
            </div>
            <div className="rounded-2xl border border-[var(--color-line)] bg-white p-4 shadow-[var(--shadow-card)]">
              <p className="text-[11px] font-bold uppercase text-[var(--color-muted)]">Champion</p>
              <p className="mt-1 truncate text-base font-extrabold text-amber-700">
                {detail.championName || "TBD"}
              </p>
            </div>
          </div>

          {/* 3-Round Schedule & Tables */}
          <div className="rounded-2xl border border-[var(--color-line)] bg-white p-5 shadow-[var(--shadow-card)]">
            <h3 className="text-base font-bold text-[var(--color-ink)]">3-Round Schedule &amp; Live Tables</h3>
            <div className="mt-3 grid gap-3 sm:grid-cols-3">
              <div className="rounded-xl bg-[#f4f7f5] p-3.5">
                <p className="text-[10px] font-bold uppercase text-[var(--color-muted)]">Round 1 Start</p>
                <p className="mt-0.5 text-sm font-bold text-[var(--color-ink)]">
                  {formatDateTime(detail.round1StartAt)}
                </p>
              </div>
              <div className="rounded-xl bg-[#f4f7f5] p-3.5">
                <p className="text-[10px] font-bold uppercase text-[var(--color-muted)]">Round 2 Scheduled</p>
                <p className="mt-0.5 text-sm font-bold text-[var(--color-ink)]">
                  {formatDateTime(detail.round2StartAt)}
                </p>
              </div>
              <div className="rounded-xl bg-[#f4f7f5] p-3.5">
                <p className="text-[10px] font-bold uppercase text-[var(--color-muted)]">Final Round Scheduled</p>
                <p className="mt-0.5 text-sm font-bold text-[var(--color-ink)]">
                  {formatDateTime(detail.finalStartAt)}
                </p>
              </div>
            </div>

            {Array.isArray(detail.stages) && detail.stages.length > 0 ? (
              <div className="mt-5 space-y-4">
                {detail.stages.map((stage) => (
                  <div key={stage.stageNumber} className="rounded-xl border border-[var(--color-line)] p-4">
                    <div className="flex items-center justify-between">
                      <h4 className="text-sm font-bold text-[var(--color-ink)]">
                        {stage.name} ({stage.tables?.length || 0} table{stage.tables?.length === 1 ? "" : "s"})
                      </h4>
                      <span className="text-xs font-semibold text-[var(--color-muted)]">
                        {stage.winnerCount}/{stage.tables?.length || 0} winners decided
                      </span>
                    </div>
                    <div className="mt-3 grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                      {(stage.tables || []).map((table) => (
                        <div
                          key={table.tableId}
                          className="rounded-xl border border-[var(--color-line)]/80 bg-[#f9fbfa] p-3 text-xs"
                        >
                          <div className="flex items-center justify-between">
                            <span className="font-bold text-[var(--color-ink)]">Table #{table.tableNumber}</span>
                            <span
                              className={`rounded-full px-2 py-0.5 text-[10px] font-bold uppercase ${
                                table.status === "completed"
                                  ? "bg-emerald-100 text-emerald-800"
                                  : "bg-amber-100 text-amber-800"
                              }`}
                            >
                              {table.status}
                            </span>
                          </div>
                          <div className="mt-2 flex flex-wrap gap-1">
                            {(table.players || []).map((p) => (
                              <span
                                key={p.id}
                                className={`rounded-md px-2 py-0.5 text-[11px] font-medium ${
                                  p.isWinner
                                    ? "bg-emerald-600 font-bold text-white"
                                    : "border border-[var(--color-line)] bg-white text-[var(--color-ink)]"
                                }`}
                              >
                                {p.name} {p.isWinner ? "★" : ""}
                              </span>
                            ))}
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            ) : (
              <p className="mt-4 text-xs text-[var(--color-muted)]">
                Tables will be generated automatically when Round 1 starts.
              </p>
            )}
          </div>

          {/* Per-Tournament Leaderboard */}
          <div className="rounded-2xl border border-[var(--color-line)] bg-white p-5 shadow-[var(--shadow-card)]">
            <h3 className="text-base font-bold text-[var(--color-ink)]">
              Tournament Leaderboard ({detail.leaderboard?.length || 0})
            </h3>
            <div className="mt-3 overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b border-[var(--color-line)] text-[10px] font-bold uppercase tracking-wider text-[var(--color-muted)]">
                    <th className="py-2.5 pr-3">Rank</th>
                    <th className="py-2.5 pr-3">Player</th>
                    <th className="py-2.5 pr-3">Status</th>
                    <th className="py-2.5 pr-3">Round Reached</th>
                    <th className="py-2.5 pr-3 text-right">Tables Won</th>
                    <th className="py-2.5 pr-3 text-right">Pot Won</th>
                    <th className="py-2.5 text-right">Winning Prize</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[var(--color-line)]/60">
                  {(detail.leaderboard || []).length === 0 ? (
                    <tr>
                      <td colSpan={7} className="py-8 text-center text-[var(--color-muted)]">
                        No players registered yet.
                      </td>
                    </tr>
                  ) : (
                    detail.leaderboard.map((row) => (
                      <tr key={row.playerId} className={row.rank === 1 && row.status === "champion" ? "bg-amber-50/70" : ""}>
                        <td className="py-2.5 pr-3 font-extrabold text-[var(--color-ink)]">#{row.rank}</td>
                        <td className="py-2.5 pr-3 font-semibold text-[var(--color-ink)]">{row.name}</td>
                        <td className="py-2.5 pr-3 capitalize text-[var(--color-muted)]">{row.status}</td>
                        <td className="py-2.5 pr-3">
                          {row.highestRoundReached === 3
                            ? "Final"
                            : row.highestRoundReached > 0
                              ? `Round ${row.highestRoundReached}`
                              : "Registered"}
                        </td>
                        <td className="py-2.5 pr-3 text-right tabular-nums">{row.tablesWon}</td>
                        <td className="py-2.5 pr-3 text-right tabular-nums">
                          {formatAmount(row.totalPotWon, currency)}
                        </td>
                        <td className="py-2.5 text-right font-bold tabular-nums text-emerald-700">
                          {row.prizeWon > 0 ? formatAmount(row.prizeWon, currency) : "—"}
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </>
      )}

      {/* Delete Confirm Modal */}
      {confirmDelete ? (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-[#0f2a20]/50 p-4 backdrop-blur-[2px]">
          <div className="w-full max-w-md rounded-2xl border border-[var(--color-line)] bg-white p-6 shadow-xl">
            <h3 className="text-lg font-extrabold text-[var(--color-ink)]">Delete Tournament?</h3>
            <p className="mt-2 text-sm text-[var(--color-muted)]">
              Permanently delete <strong className="text-[var(--color-ink)]">{detail?.name}</strong>? Any
              registered players in an unfinished tournament will receive entry fee refunds.
            </p>
            <div className="mt-5 flex justify-end gap-2.5">
              <button
                type="button"
                disabled={busy}
                onClick={() => setConfirmDelete(false)}
                className="rounded-xl border border-[var(--color-line)] bg-white px-4 py-2 text-xs font-semibold text-[var(--color-ink)]"
              >
                Cancel
              </button>
              <button
                type="button"
                disabled={busy}
                onClick={() => void handleDelete()}
                className="rounded-xl bg-rose-600 px-4 py-2 text-xs font-semibold text-white hover:bg-rose-700 disabled:opacity-50"
              >
                {busy ? "Deleting…" : "Delete Tournament"}
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </div>
  );
}

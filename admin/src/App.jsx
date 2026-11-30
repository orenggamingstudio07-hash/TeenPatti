import { useCallback, useEffect, useState } from "react";
import {
  fetchAdminSession,
  fetchGames,
  fetchSummary,
  fetchUsers,
  loginAdmin,
  logoutAdmin,
} from "./api/client";
import { GameDetailModal } from "./components/GameDetailModal";
import { Sidebar } from "./components/Sidebar";
import { DashboardPage } from "./pages/DashboardPage";
import { LoginPage } from "./pages/LoginPage";
import { PlatformsPage } from "./pages/PlatformsPage";
import { ProfitLossPage } from "./pages/ProfitLossPage";
import { TournamentDetailPage } from "./pages/TournamentDetailPage";
import { TournamentFormPage } from "./pages/TournamentFormPage";
import { TournamentsPage } from "./pages/TournamentsPage";

function App() {
  const [authChecked, setAuthChecked] = useState(false);
  const [admin, setAdmin] = useState(null);
  const [activePage, setActivePage] = useState("dashboard");
  const [selectedTournamentId, setSelectedTournamentId] = useState(null);
  const [profitLossSection, setProfitLossSection] = useState("games");
  const [playerFilter, setPlayerFilter] = useState("all");
  const [operatorFilter, setOperatorFilter] = useState("all");
  const [dateFrom, setDateFrom] = useState("");
  const [dateTo, setDateTo] = useState("");
  const [searchQuery, setSearchQuery] = useState("");
  const [searchBy, setSearchBy] = useState("all");
  const [mobileOpen, setMobileOpen] = useState(false);
  const [summary, setSummary] = useState(null);
  const [dashboardSummary, setDashboardSummary] = useState(null);
  const [games, setGames] = useState([]);
  const [dashboardGames, setDashboardGames] = useState([]);
  const [gamesPagination, setGamesPagination] = useState(null);
  const [users, setUsers] = useState([]);
  const [usersPagination, setUsersPagination] = useState(null);
  const [selectedGame, setSelectedGame] = useState(null);
  const [loading, setLoading] = useState(false);
  const [tableLoading, setTableLoading] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState("");

  const loadDashboard = useCallback(async () => {
    const [summaryData, gamesData] = await Promise.all([
      fetchSummary("all", "all"),
      fetchGames(1, 20, "all", "all"),
    ]);
    setDashboardSummary(summaryData);
    setDashboardGames(gamesData.data);
  }, []);

  const loadProfitLossData = useCallback(async (
    page = 1,
    filter = "all",
    operatorId = "all",
    from = "",
    to = "",
    search = "",
    field = "all",
  ) => {
    const [summaryData, gamesData, usersData] = await Promise.all([
      fetchSummary(filter, operatorId, from, to, search, field),
      fetchGames(page, 20, filter, operatorId, from, to, search, field),
      fetchUsers(1, 20, filter, operatorId, from, to, search, field),
    ]);
    setSummary(summaryData);
    setGames(gamesData.data);
    setGamesPagination(gamesData.pagination);
    setUsers(usersData.data);
    setUsersPagination(usersData.pagination);
  }, []);

  const loadGames = useCallback(async (page = 1) => {
    setTableLoading(true);
    setError("");
    try {
      const result = await fetchGames(
        page,
        20,
        playerFilter,
        operatorFilter,
        dateFrom,
        dateTo,
        searchQuery,
        searchBy,
      );
      setGames(result.data);
      setGamesPagination(result.pagination);
    } catch (loadError) {
      if (loadError.status === 401) {
        setAdmin(null);
        return;
      }
      setError(loadError.message || "Failed to load games.");
    } finally {
      setTableLoading(false);
    }
  }, [playerFilter, operatorFilter, dateFrom, dateTo, searchQuery, searchBy]);

  const loadUsers = useCallback(async (page = 1) => {
    setTableLoading(true);
    setError("");
    try {
      const result = await fetchUsers(
        page,
        20,
        playerFilter,
        operatorFilter,
        dateFrom,
        dateTo,
        searchQuery,
        searchBy,
      );
      setUsers(result.data);
      setUsersPagination(result.pagination);
    } catch (loadError) {
      if (loadError.status === 401) {
        setAdmin(null);
        return;
      }
      setError(loadError.message || "Failed to load users.");
    } finally {
      setTableLoading(false);
    }
  }, [playerFilter, operatorFilter, dateFrom, dateTo, searchQuery, searchBy]);

  useEffect(() => {
    let cancelled = false;

    async function bootstrapAuth() {
      try {
        const session = await fetchAdminSession();
        if (!cancelled) {
          setAdmin(session?.admin || null);
        }
      } catch {
        if (!cancelled) {
          setAdmin(null);
        }
      } finally {
        if (!cancelled) {
          setAuthChecked(true);
        }
      }
    }

    bootstrapAuth();
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    if (!admin) {
      return undefined;
    }

    let cancelled = false;

    async function loadInitialData() {
      setLoading(true);
      setError("");

      try {
        await Promise.all([loadDashboard(), loadProfitLossData(1, "all", "all")]);
      } catch (loadError) {
        if (!cancelled) {
          if (loadError.status === 401) {
            setAdmin(null);
            return;
          }
          setError(loadError.message || "Failed to load admin data.");
        }
      } finally {
        if (!cancelled) {
          setLoading(false);
        }
      }
    }

    loadInitialData();

    return () => {
      cancelled = true;
    };
  }, [admin, loadDashboard, loadProfitLossData]);

  const reloadFilteredProfitLoss = async (
    nextPlayerFilter,
    nextOperatorFilter,
    nextDateFrom = dateFrom,
    nextDateTo = dateTo,
    nextSearch = searchQuery,
    nextSearchBy = searchBy,
    { tableOnly = false } = {},
  ) => {
    setTableLoading(true);
    setError("");

    try {
      if (tableOnly) {
        const section = profitLossSection;
        if (section === "users") {
          const usersData = await fetchUsers(
            1,
            20,
            nextPlayerFilter,
            nextOperatorFilter,
            nextDateFrom,
            nextDateTo,
            nextSearch,
            nextSearchBy,
          );
          setUsers(usersData.data);
          setUsersPagination(usersData.pagination);
        } else {
          const gamesData = await fetchGames(
            1,
            20,
            nextPlayerFilter,
            nextOperatorFilter,
            nextDateFrom,
            nextDateTo,
            nextSearch,
            nextSearchBy,
          );
          setGames(gamesData.data);
          setGamesPagination(gamesData.pagination);
        }
      } else {
        await loadProfitLossData(
          1,
          nextPlayerFilter,
          nextOperatorFilter,
          nextDateFrom,
          nextDateTo,
          nextSearch,
          nextSearchBy,
        );
      }
    } catch (loadError) {
      if (loadError.status === 401) {
        setAdmin(null);
        return;
      }
      setError(loadError.message || "Failed to filter profit & loss data.");
    } finally {
      setTableLoading(false);
    }
  };

  const handlePlayerFilterChange = async (nextFilter) => {
    setPlayerFilter(nextFilter);
    await reloadFilteredProfitLoss(nextFilter, operatorFilter, dateFrom, dateTo, searchQuery, searchBy);
  };

  const handleOperatorFilterChange = async (nextOperator) => {
    setOperatorFilter(nextOperator);
    await reloadFilteredProfitLoss(playerFilter, nextOperator, dateFrom, dateTo, searchQuery, searchBy);
  };

  const handleDateFilterChange = async (nextDateFrom, nextDateTo) => {
    setDateFrom(nextDateFrom);
    setDateTo(nextDateTo);
    await reloadFilteredProfitLoss(
      playerFilter,
      operatorFilter,
      nextDateFrom,
      nextDateTo,
      searchQuery,
      searchBy,
    );
  };

  const handleSearchFilterChange = async (nextSearch, nextSearchBy = searchBy) => {
    setSearchQuery(nextSearch);
    setSearchBy(nextSearchBy);
    await reloadFilteredProfitLoss(
      playerFilter,
      operatorFilter,
      dateFrom,
      dateTo,
      nextSearch,
      nextSearchBy,
      { tableOnly: true },
    );
  };

  const openProfitLossForOperator = async (operatorId = "all") => {
    setActivePage("profit-loss");
    setProfitLossSection("games");
    setOperatorFilter(operatorId);
    await reloadFilteredProfitLoss(
      playerFilter,
      operatorId,
      dateFrom,
      dateTo,
      searchQuery,
      searchBy,
    );
  };

  const handleLogin = async ({ email, password }) => {
    const result = await loginAdmin({ email, password });
    setAdmin(result.admin);
    setActivePage("dashboard");
    setError("");
  };

  const refreshPage = useCallback(async (page) => {
    if (refreshing) return;

    setRefreshing(true);
    setError("");

    try {
      switch (page) {
        case "dashboard":
        case "platforms":
          await loadDashboard();
          break;
        case "profit-loss":
          await loadProfitLossData(
            gamesPagination?.page ?? 1,
            playerFilter,
            operatorFilter,
            dateFrom,
            dateTo,
            searchQuery,
            searchBy,
          );
          break;
        default:
          break;
      }
    } catch (loadError) {
      if (loadError.status === 401) {
        setAdmin(null);
        return;
      }
      setError(loadError.message || "Failed to refresh page data.");
    } finally {
      setRefreshing(false);
    }
  }, [
    refreshing,
    loadDashboard,
    loadProfitLossData,
    gamesPagination?.page,
    playerFilter,
    operatorFilter,
    dateFrom,
    dateTo,
    searchQuery,
    searchBy,
  ]);

  const handleRefreshActivePage = () => refreshPage(activePage);

  const handleNavigate = (page) => {
    setActivePage(page);
    void refreshPage(page);
  };

  const handleLogout = async () => {
    await logoutAdmin();
    setAdmin(null);
    setSummary(null);
    setDashboardSummary(null);
    setGames([]);
    setDashboardGames([]);
    setUsers([]);
    setSelectedGame(null);
    setError("");
  };

  const pageMeta = {
    dashboard: { title: "Dashboard", hint: "Live overview" },
    tournaments: { title: "Tournaments", hint: "3-round knockout & leaderboard" },
    "tournament-create": { title: "Add Tournament", hint: "Create a new 3-round tournament" },
    "tournament-edit": { title: "Edit Tournament", hint: "Update tournament settings" },
    "tournament-detail": { title: "Tournament Details", hint: "Live tables, bracket & leaderboard" },
    platforms: { title: "Platforms", hint: "Per-partner breakdown" },
    "profit-loss": { title: "Profit & Loss", hint: "Games, users & filters" },
  }[activePage] || { title: "Admin", hint: "" };

  const operators = summary?.byOperator || dashboardSummary?.byOperator || [];

  if (!authChecked) {
    return (
      <div className="flex min-h-screen items-center justify-center text-[var(--color-ink)]">
        <div className="flex flex-col items-center gap-3">
          <div className="h-9 w-9 animate-spin rounded-full border-2 border-[var(--color-line)] border-t-[var(--accent)]" />
          <p className="text-sm font-medium text-[var(--color-muted)]">Checking admin session…</p>
        </div>
      </div>
    );
  }

  if (!admin) {
    return <LoginPage onLogin={handleLogin} />;
  }

  return (
    <div className="flex min-h-screen text-[var(--color-ink)]">
      <Sidebar
        activePage={activePage.startsWith("tournament") ? "tournaments" : activePage}
        onNavigate={handleNavigate}
        mobileOpen={mobileOpen}
        onClose={() => setMobileOpen(false)}
        admin={admin}
        onLogout={handleLogout}
      />

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-30 flex items-center gap-3 border-b border-[var(--color-line)]/80 bg-white/80 px-4 py-3.5 backdrop-blur-md sm:px-6">
          <button
            type="button"
            className="rounded-xl border border-[var(--color-line)] bg-white p-2 text-[var(--color-ink)] transition-colors hover:bg-[#f4f7f5] lg:hidden"
            onClick={() => setMobileOpen(true)}
            aria-label="Open menu"
          >
            <svg className="h-5 w-5" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8">
              <path d="M4 7h16M4 12h16M4 17h16" strokeLinecap="round" />
            </svg>
          </button>
          <div className="min-w-0 flex-1">
            <p className="text-[11px] font-bold uppercase tracking-[0.14em] text-[var(--color-muted)]">
              Admin · {pageMeta.hint}
            </p>
            <h1 className="truncate text-base font-bold tracking-tight text-[var(--color-ink)]">
              {pageMeta.title}
            </h1>
          </div>
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={handleRefreshActivePage}
              disabled={refreshing}
              className="inline-flex items-center gap-1.5 rounded-xl border border-[var(--color-line)] bg-white px-3 py-1.5 text-xs font-semibold text-[var(--color-ink)] shadow-sm transition-colors hover:bg-[#f4f7f5] disabled:cursor-not-allowed disabled:opacity-50"
              aria-label={`Refresh ${pageMeta.title}`}
            >
              <svg
                className={`h-3.5 w-3.5 ${refreshing ? "animate-spin" : ""}`}
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                strokeWidth="2"
                aria-hidden
              >
                <path
                  d="M21 12a9 9 0 1 1-2.64-6.36"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
                <path d="M21 3v6h-6" strokeLinecap="round" strokeLinejoin="round" />
              </svg>
              {refreshing ? "Refreshing…" : "Refresh"}
            </button>
            <span className="hidden items-center gap-1.5 rounded-full bg-[var(--accent-soft)] px-3 py-1 text-xs font-semibold text-[var(--accent)] sm:inline-flex">
              <span className="h-1.5 w-1.5 rounded-full bg-[var(--accent)]" aria-hidden />
              Live
            </span>
          </div>
        </header>

        <main className="flex-1 px-4 py-6 sm:px-6 lg:px-8">
          {loading ? (
            <div className="flex flex-col items-center justify-center gap-3 rounded-2xl border border-[var(--color-line)] bg-white px-6 py-16 shadow-[var(--shadow-card)] animate-fade-up">
              <div className="h-9 w-9 animate-spin rounded-full border-2 border-[var(--color-line)] border-t-[var(--accent)]" />
              <p className="text-sm font-medium text-[var(--color-muted)]">Loading admin data…</p>
            </div>
          ) : null}

          {error ? (
            <div className="rounded-2xl border border-rose-200 bg-rose-50 px-6 py-4 text-rose-800 shadow-sm animate-fade-up">
              <p className="font-semibold">Something went wrong</p>
              <p className="mt-1 text-sm text-rose-700">{error}</p>
            </div>
          ) : null}

          {!loading && !error && activePage === "dashboard" ? (
            <DashboardPage
              summary={dashboardSummary}
              recentGames={dashboardGames.slice(0, 6)}
              operators={(dashboardSummary?.byOperator || []).slice(0, 4)}
              onOpenProfitLoss={() => openProfitLossForOperator("all")}
              onOpenPlatforms={() => setActivePage("platforms")}
              onSelectOperator={(operatorId) => openProfitLossForOperator(operatorId)}
              onSelectGame={setSelectedGame}
            />
          ) : null}

          {activePage === "tournaments" ? (
            <TournamentsPage
              currency={summary?.currency || dashboardSummary?.currency || "INR"}
              onAddTournament={() => {
                setSelectedTournamentId(null);
                setActivePage("tournament-create");
              }}
              onEditTournament={(id) => {
                setSelectedTournamentId(id);
                setActivePage("tournament-edit");
              }}
              onViewTournament={(id) => {
                setSelectedTournamentId(id);
                setActivePage("tournament-detail");
              }}
            />
          ) : null}

          {activePage === "tournament-create" ? (
            <TournamentFormPage
              mode="create"
              currency={summary?.currency || dashboardSummary?.currency || "INR"}
              onBack={() => setActivePage("tournaments")}
              onSaved={(created) => {
                setSelectedTournamentId(created?.id || null);
                setActivePage(created?.id ? "tournament-detail" : "tournaments");
              }}
            />
          ) : null}

          {activePage === "tournament-edit" ? (
            <TournamentFormPage
              mode="edit"
              tournamentId={selectedTournamentId}
              currency={summary?.currency || dashboardSummary?.currency || "INR"}
              onBack={() => setActivePage("tournaments")}
              onOpenDetails={(id) => {
                setSelectedTournamentId(id);
                setActivePage("tournament-detail");
              }}
              onSaved={(updated) => {
                setSelectedTournamentId(updated?.id || selectedTournamentId);
                setActivePage("tournament-detail");
              }}
            />
          ) : null}

          {activePage === "tournament-detail" ? (
            <TournamentDetailPage
              tournamentId={selectedTournamentId}
              currency={summary?.currency || dashboardSummary?.currency || "INR"}
              onBack={() => setActivePage("tournaments")}
              onEdit={(id) => {
                setSelectedTournamentId(id);
                setActivePage("tournament-edit");
              }}
              onDeleted={() => {
                setSelectedTournamentId(null);
                setActivePage("tournaments");
              }}
            />
          ) : null}

          {!loading && !error && activePage === "platforms" ? (
            <PlatformsPage
              operators={operators}
              currency={summary?.currency || dashboardSummary?.currency || "INR"}
              selectedOperatorId={operatorFilter === "all" ? null : operatorFilter}
              onSelectOperator={(operatorId) => openProfitLossForOperator(operatorId)}
              onOpenProfitLoss={openProfitLossForOperator}
            />
          ) : null}

          {!loading && activePage === "profit-loss" ? (
            <ProfitLossPage
              section={profitLossSection}
              onSectionChange={setProfitLossSection}
              playerFilter={playerFilter}
              onPlayerFilterChange={handlePlayerFilterChange}
              operatorFilter={operatorFilter}
              onOperatorFilterChange={handleOperatorFilterChange}
              dateFrom={dateFrom}
              dateTo={dateTo}
              onDateFilterChange={handleDateFilterChange}
              searchQuery={searchQuery}
              searchBy={searchBy}
              onSearchFilterChange={handleSearchFilterChange}
              operators={operators}
              summary={summary}
              games={games}
              gamesPagination={gamesPagination}
              onGamesPageChange={loadGames}
              users={users}
              usersPagination={usersPagination}
              onUsersPageChange={loadUsers}
              onSelectGame={setSelectedGame}
              tableLoading={tableLoading}
            />
          ) : null}
        </main>
      </div>

      <GameDetailModal
        game={selectedGame}
        onClose={() => setSelectedGame(null)}
      />
    </div>
  );
}

export default App;

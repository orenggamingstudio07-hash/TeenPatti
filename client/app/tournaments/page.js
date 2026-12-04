"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import TournamentsScreen from "../components/TournamentsScreen";
import { withLaunchQuery } from "../lib/platformLaunch";

export default function TournamentsPage() {
  const router = useRouter();
  const [initialTournamentId, setInitialTournamentId] = useState(null);

  useEffect(() => {
    if (typeof window === "undefined") return;
    const params = new URLSearchParams(window.location.search);
    const id = params.get("tournamentId");
    if (id) {
      setInitialTournamentId(id);
    }
  }, []);

  return (
    <TournamentsScreen
      variantId={null}
      variantLabel="Teen Patti"
      initialTournamentId={initialTournamentId}
      onBack={() => router.replace(withLaunchQuery("/"))}
    />
  );
}

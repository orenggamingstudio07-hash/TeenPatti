"use client";

import { useSearchParams } from "next/navigation";
import GameClient from "../components/GameClient";
import { isSupportedVariant } from "../lib/variants";

export default function PublicPageClient() {
  const searchParams = useSearchParams();
  const variant = String(searchParams.get("variant") || "").trim().toLowerCase();
  const roomCode = String(searchParams.get("room") || searchParams.get("roomCode") || "").trim().toUpperCase();
  const rawBoot = Number(searchParams.get("boot"));
  const initialBootAmount = Number.isFinite(rawBoot) && rawBoot > 0 ? Math.floor(rawBoot) : null;

  if (roomCode) {
    return <GameClient view="private-room" initialRoomCode={roomCode} />;
  }

  if (isSupportedVariant(variant)) {
    return <GameClient view="public-table" variant={variant} initialBootAmount={initialBootAmount} />;
  }

  return <GameClient view="public-menu" />;
}

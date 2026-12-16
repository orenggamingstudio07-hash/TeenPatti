"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";

export default function TransactionsIndexPage() {
  const router = useRouter();

  useEffect(() => {
    const search = typeof window !== "undefined" ? window.location.search : "";
    router.replace(`/transactions/history${search}`);
  }, [router]);

  return (
    <main className="relative flex h-dvh min-h-screen w-full items-center justify-center overflow-hidden bg-[linear-gradient(180deg,#041213,#010607_76%)] p-0 text-white/70">
      <p className="text-sm font-semibold tracking-[0.08em]">Opening transaction history…</p>
    </main>
  );
}

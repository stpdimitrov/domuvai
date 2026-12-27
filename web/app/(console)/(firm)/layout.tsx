import type { ReactNode } from "react";
import { isProfessional } from "@/lib/console";
import FirmSidebar from "./FirmSidebar";

/** Firm-wide screens (the portfolio and its siblings) — the firm navigation. */
export default async function FirmLayout({ children }: { children: ReactNode }) {
  const professional = await isProfessional();   // Rule: PM-PMC-014 — a self-managed deployment has no risk board
  return (
    <>
      <FirmSidebar professional={professional} />
      <main className="console-main">{children}</main>
    </>
  );
}

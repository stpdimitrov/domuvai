import type { ReactNode } from "react";
import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { occupantOnly } from "@/lib/occupant";
import "./resident.css";

/**
 * Rule: PM-SYS-015 — the resident surface's frame: a phone layout of its own, not the console's (STAGE1 §6.9), held to
 * the payload budget in `web/budget.json` by `npm run budget`. Body text 17 px, tap targets 48 px, a bottom tab bar
 * of at most four items (UIPROMPTS Prompt 1). No client script here: a link is a link. The bar lists only screens
 * that exist — the home and the assistant.
 * Rule: PM-SEC-002 — the assistant is not linked for a person who is an occupant and nothing more (WEB-172).
 */
const TABS = [{ href: "/my", label: "Начало" }, { href: "/my/assistant", label: "Асистент" }];

export default async function ResidentLayout({ children }: { children: ReactNode }) {
  await connection();
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  const tabs = occupantOnly(held?.data) ? TABS.filter((t) => t.href !== "/my/assistant") : TABS;
  return (
    <div className="resident">
      <link rel="manifest" href="/manifest.webmanifest" crossOrigin="use-credentials" />
      <main className="resident-main">{children}</main>
      <nav className="resident-tabs" aria-label="Раздели">
        {tabs.slice(0, 4).map((t) => (
          <a key={t.href} href={t.href}>{t.label}</a>
        ))}
      </nav>
    </div>
  );
}

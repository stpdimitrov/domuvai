import type { Metadata } from "next";
import Link from "next/link";
import { API_URL } from "@/lib/api/client";
import { entranceAt } from "@/lib/console";
import { unanswered } from "@/lib/refusal";
import { passedDecisions } from "../charges/decisions";
import IntakeForm from "./IntakeForm";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Внасяне на таблица — Етаж" };

/**
 * A firm's existing fee sheet brought in (ADR-012): format-agnostic — the columns are mapped onto the domain's fields
 * per import, never read as one canonical layout. This screen holds the steps up to the import recorded: upload,
 * proposal, confirmation, the dry-run, the record and the commit; the import is read and reverted on its own page (`[id]`). Who may do it is the API's (the manager or the board, G-1).
 */
export default async function IntakePage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  // Rule: PM-FEE-010 — the business multiple is sent with a decision the entrance passed, offered as the tariff screen offers it
  const offered = view.kind === "ok" ? await passedDecisions(view.entrance.id) : { passed: [] };
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Внасяне на таблица</span>
        </div>
      </div>
      <div style={{ padding: "16px 24px" }}>
        <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
          {view.kind === "ok" ? (
            <>
              {/* Rule: PM-FEE-014 — ADR-012 §7: the go-live check */}
              <p><Link href={`/entrance/intake/golive?entrance=${encodeURIComponent(view.entrance.id)}`}>Проверка преди реално начисляване →</Link></p>
              <IntakeForm entrance={view.entrance.id} offered={offered} />
            </>
          ) : (
            <>
              {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
              {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
              {view.kind === "none" && <NoEntrance />}
              {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
            </>
          )}
        </div>
      </div>
    </>
  );
}

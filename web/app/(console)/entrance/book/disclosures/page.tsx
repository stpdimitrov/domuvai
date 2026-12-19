import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { disclosureLine } from "@/lib/bookRecords";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import DisclosureForm from "../DisclosureForm";

export const metadata: Metadata = { title: "Данни от книгата за МВР — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * The book disclosed to the Ministry of Interior (WEB-108): every disclosure as recorded — the requesting officer, the
 * legal basis, the request it answered — and the form through which alone one is made (PM-SEC-003). Who may read and
 * who may disclose are the API's; a refusal is shown in its words.
 */
// Rule: PM-SEC-003, PM-SEC-004
export default async function DisclosuresPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const listed = view.kind === "ok"
    ? await reach(() => api.GET("/api/registry/entrances/{entranceId}/book/disclosures", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Данни от книгата за МВР</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Предоставени данни на МВР</div>
            {!listed?.data && <div className="as-refused" role="alert">{unansweredBy(listed, "предоставянията на данни")}</div>}
            {listed?.data?.length === 0 && <div>Няма предоставяне на данни.</div>}
            {listed?.data && listed.data.length > 0 && <ul>{listed.data.map((d) => <li key={d.id}>{disclosureLine(d)}</li>)}</ul>}
          </div>
          <DisclosureForm entrance={view.entrance.id} />
        </>
      ) : (
        <div style={BODY}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}

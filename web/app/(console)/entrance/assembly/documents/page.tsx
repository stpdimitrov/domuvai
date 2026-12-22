import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { papersOf, shownOf } from "@/lib/assemblyDocuments";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Документи на събранието — Етаж" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * The notice, the attendance sheet, the ballots, the protocol and the decision extracts of a sitting, each as the API
 * renders it from the stored dataset (WEB-115) — viewed here and printed with the browser: all of them, or the one
 * chosen. Who may read them is the API's (PM-SEC-002); a refusal is shown in its words.
 */
// Rule: PM-GA-026, PM-SEC-002
export default async function DocumentsPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; assembly?: string | string[]; doc?: string }> }) {
  const query = await searchParams;
  const view = await entranceAt(typeof query.entrance === "string" ? query.entrance : undefined);
  const assemblyId = typeof query.assembly === "string" && UUID.test(query.assembly) ? query.assembly : null;
  const read = view.kind === "ok" && assemblyId
    ? await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/minutes/documents", { params: { path: { entranceId: view.entrance.id, assemblyId } } }))
    : null;
  const papers = read?.data ? papersOf(read.data) : [];
  const at = view.kind === "ok" ? `/entrance/assembly/documents?entrance=${view.entrance.id}&assembly=${assemblyId}` : "";
  const shown = shownOf(papers, query.doc);
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Документи на събранието</span>
        </div>
      </div>
      <div style={BODY}>
        {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
        {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
        {view.kind === "none" && <NoEntrance />}
        {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        {view.kind === "ok" && !assemblyId && <>Не е посочено събрание.</>}
        {view.kind === "ok" && assemblyId && (
          <>
            <div className="no-print">
              <Link href={`/entrance/assembly?entrance=${view.entrance.id}&assembly=${assemblyId}`}>← към събранието</Link>
              <div>Всички документи се съставят от едни и същи записани данни — нищо не се преписва. За отпечатване изберете документ и натиснете Ctrl+P.</div>
              {papers.length > 0 && (
                <div>
                  <Link href={at} className="chip">Всички</Link>{" "}
                  {papers.map((p) => <span key={p.key}><Link href={`${at}&doc=${p.key}`} className="chip">{p.title}</Link>{" "}</span>)}
                </div>
              )}
            </div>
            {!read?.data && <div className="as-refused" role="alert">{unansweredBy(read, "документите на събранието")}</div>}
            {shown.map((p) => (
              <section key={p.key} className="co-card paper" style={{ marginTop: 16, padding: "12px 16px" }}>
                <div className="acct-title no-print">{p.title}</div>
                <pre style={{ whiteSpace: "pre-wrap", font: "inherit", margin: 0 }}>{p.text}</pre>
              </section>
            ))}
          </>
        )}
      </div>
    </>
  );
}

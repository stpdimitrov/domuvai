import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { entrances, eur, isPeriod, monthName, reach } from "@/lib/console";
import { held, lines } from "@/lib/monthlyReport";
import { unansweredBy } from "@/lib/refusal";

export const metadata: Metadata = { title: "Месечен отчет — Етаж" };

const date = (iso: string) => iso.split("-").reverse().join(".");
const CELL = { padding: "3px 24px 3px 0" };
const AMOUNT = { padding: "3px 0", textAlign: "right" as const, fontVariantNumeric: "tabular-nums" as const };
// Printed, the report alone: the console around it is left off the page.
const PRINT = "@media print { body * { visibility: hidden } .report, .report * { visibility: visible } .report { position: absolute; inset: 0 auto auto 0; margin: 0 !important; border: 0 !important } .no-print { display: none } }";

/**
 * One month's income and expense report, printable, as archived (WEB-94). Rule: PM-REG-009 — its figures, its day and
 * the hash that stamps it are the API's, frozen at issue and read back by month; where the journal no longer sums to it,
 * the page says so, and never shows today's figures in its place. Its posting is shown where recorded. A refusal is
 * shown in the API's words.
 */
// Rule: PM-REG-009
export default async function ReportPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; month?: string | string[] }> }) {
  const { entrance, month } = await searchParams;
  if (typeof entrance !== "string" || typeof month !== "string" || !isPeriod(month)) {
    return <div style={{ padding: "16px 24px" }}>Отчетът не е посочен. <Link href="/entrance/reports">Към месечните отчети</Link></div>;
  }
  const back = `/entrance/reports?entrance=${entrance}&to=${month}`;
  const [answer, listed] = await Promise.all([
    reach(() => api.GET("/api/money/entrances/{entranceId}/monthly-reports/{month}", { params: { path: { entranceId: entrance, month } } })),
    entrances(),
  ]);
  if (!answer?.data) {
    return <div style={{ padding: "16px 24px" }} role="alert">{unansweredBy(answer, "отчета")} <Link href={back}>Към месечните отчети</Link></div>;
  }
  const r = answer.data;
  const f = r.figures;
  const label = listed.kind === "ok" ? listed.entrances.find((e) => e.id === r.entranceId)?.label : undefined;
  const table = (rows: [string, string][], total: [string, string]) => (
    <table style={{ borderCollapse: "collapse", margin: "4px 0 12px" }}>
      <tbody>
        {rows.length === 0 && <tr><td style={CELL}>няма</td><td /></tr>}
        {rows.map(([what, amount]) => <tr key={what}><td style={CELL}>{what}</td><td style={AMOUNT}>{amount}</td></tr>)}
        <tr><td style={{ ...CELL, fontWeight: 600 }}>{total[0]}</td><td style={{ ...AMOUNT, fontWeight: 600 }}>{total[1]}</td></tr>
      </tbody>
    </table>
  );

  return (
    <>
      <style>{PRINT}</style>
      <div className="topbar no-print">
        <span className="title">Месечен отчет</span>
        <Link href={back} className="chip">← месечните отчети</Link>
        <Link href={`/entrance/reports/report/snapshots?entrance=${entrance}&month=${month}`} className="chip">снимки, корекции и експорт →</Link>
      </div>
      {!r.matchesLedger && (
        <div className="as-refused no-print" role="alert" style={{ margin: "16px 24px 0" }}>
          След издаването в месеца са осчетоводени нови движения: книгите вече не съвпадат с този отчет. Отчетът е показан такъв, какъвто е издаден.
        </div>
      )}
      <article className="report" data-report={r.id}
        style={{ margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "28px 32px", maxWidth: 720, font: "400 13px/1.6 'IBM Plex Sans'" }}>
        <h1 style={{ font: "600 17px/1.3 'IBM Plex Sans'", margin: "0 0 4px" }}>Отчет за приходите и разходите за {monthName(f.month)}</h1>
        <div style={{ color: "#5C605E" }}>по чл. 23 ЗУЕС · етажна собственост {label ? `„${label}“` : r.entranceId}</div>
        <h2 style={{ font: "600 14px/1.4 'IBM Plex Sans'", margin: "16px 0 0" }}>Приходи</h2>
        {table(lines(f, "income"), ["Общо приходи", eur(f.incomeMinor)])}
        <h2 style={{ font: "600 14px/1.4 'IBM Plex Sans'", margin: "8px 0 0" }}>Разходи</h2>
        {table(lines(f, "expense"), ["Общо разходи", eur(f.expenseMinor)])}
        <h2 style={{ font: "600 14px/1.4 'IBM Plex Sans'", margin: "8px 0 0" }}>Наличност</h2>
        <table style={{ borderCollapse: "collapse", margin: "4px 0 12px" }}>
          <thead><tr><th style={{ ...CELL, textAlign: "left" }}>Сметка</th><th style={AMOUNT}>В началото</th><th style={AMOUNT}>В края</th></tr></thead>
          <tbody>
            {held(f).map(([what, opening, closing]) => (
              <tr key={what}><td style={CELL}>{what}</td><td style={{ ...AMOUNT, paddingRight: 24 }}>{opening}</td><td style={AMOUNT}>{closing}</td></tr>
            ))}
          </tbody>
        </table>
        <p>Издаден на {date(r.issuedOn)}. Сумите са замразени при издаването.</p>
        {r.posting ? <p data-posting="">Обявен на {date(r.posting.postedOn)} · {r.posting.place}</p> : <p className="no-print">Обявяването му още не е записано.</p>}
        <div style={{ marginTop: 24, font: "400 11px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
          основание {r.basisHash} · закон {r.lawVersion} · изчислител {r.engineVersion}
        </div>
      </article>
    </>
  );
}

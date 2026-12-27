import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { isPeriod, monthName, reach } from "@/lib/console";
import { exportHref, snapshotRows } from "@/lib/monthlyReport";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { correctReport } from "../../actions";

export const metadata: Metadata = { title: "Снимки на месечния отчет — Етаж" };

const date = (iso: string) => iso.split("-").reverse().join(".");
const CARD = { margin: "16px 24px" };

/**
 * A month's snapshots, its export and the form that corrects it (WEB-145), on a screen of their own: the printable report
 * beside it stays the paper that is posted (PM-DEBT-011). Rule: PM-SYS-012 — the original first, each with the hashes and
 * versions the API stamped; a correction is a new snapshot with its reason, none is edited. Rule: PM-SEC-002 — who may
 * read is the API's; the export is a link to this server's own route. A refusal is shown in the API's words.
 */
// Rule: PM-SYS-012, PM-SEC-002
export default async function SnapshotsPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; month?: string | string[]; done?: string }> }) {
  const { entrance, month, done } = await searchParams;
  if (typeof entrance !== "string" || typeof month !== "string" || !isPeriod(month)) {
    return <div style={CARD}>Отчетът не е посочен. <Link href="/entrance/reports">Към месечните отчети</Link></div>;
  }
  const back = `/entrance/reports/report?entrance=${entrance}&month=${month}`;
  const snapshots = await reach(() =>
    api.GET("/api/money/entrances/{entranceId}/monthly-reports/{month}/snapshots", { params: { path: { entranceId: entrance, month } } }));
  return (
    <>
      <div className="topbar">
        <span className="title">Снимки на отчета за {monthName(month)}</span>
        <Link href={back} className="chip">← отчетът</Link>
      </div>
      {done === "1" && <div role="status" style={CARD}>Корекцията е записана като нова снимка.</div>}
      {!snapshots?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(snapshots, "снимките на отчета")}</div>
        : (
          <section className="co-card as-facts" style={CARD}>
            <ol data-snapshots="">
              {snapshotRows(snapshots.data).map((s) => (
                <li key={s.id}>
                  <b>{s.title}</b> · {date(s.issuedOn)} · приходи {s.income} · разходи {s.expense}
                  {s.reason && <div>Основание за корекцията: {s.reason}{s.cited > 0 && ` · нови движения в книгата: ${s.cited}`}</div>}
                  <div style={{ font: "400 11px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>{s.stamps}</div>
                </li>
              ))}
            </ol>
            <p><a href={exportHref(entrance, month)} className="chip" download data-export="">Изтегли снимката в сила (JSON)</a></p>
            <ActForm act={correctReport} hidden={{ entrance, month }} title="Корекция на отчета" button="Запиши корекцията"
              hint="Издадените снимки не се променят: корекцията добавя нова с числата от книгата днес и основанието за нея."
              fields={[{ name: "reason", label: "Основание за корекцията", type: "textarea" }]} />
          </section>
        )}
    </>
  );
}

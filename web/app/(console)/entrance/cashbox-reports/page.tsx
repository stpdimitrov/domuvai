import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { reportRows } from "@/lib/cashboxReport";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { documentsOf } from "../documents";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { fileReport } from "./actions";

export const metadata: Metadata = { title: "Отчети на контрольора — Етаж" };

/**
 * An entrance's cashbox audit reports to the general assembly (WEB-145), and the form that files one. Rule: PM-GOV-007 —
 * who may read and file is the API's. A report cites a document already stored for the entrance.
 */
// Rule: PM-GOV-007, PM-GOV-008
export default async function CashboxReportsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [reports, documents] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/compliance/entrances/{entranceId}/cashbox-reports", { params: { path: { entranceId } } })),   // Rule: PM-GOV-007
        documentsOf(entranceId),
      ])
    : [null, null];
  return (
    <EntranceShell view={view} title="Отчети на контрольора" done={asked.done}>
      {view.kind === "ok" && (
        <>
          <div style={NOTE}>Контролният съвет или контрольорът проверява касата и докладва на общото събрание (чл. 24 ЗУЕС, PM-GOV-007).</div>
          {!reports?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(reports, "отчетите на контрольора")}</div>
            : reports.data.length === 0 ? <div style={NOTE}>Няма подаден отчет за проверка на касата.</div>
            : reportRows(reports.data).map((r) => (
              <section key={r.id} className="co-card as-facts" style={CARD}>
                <div className="acct-title">Проверка на {r.audited} за периода {r.period}</div>
                <div style={{ whiteSpace: "pre-wrap" }}>{r.findings}</div>
                <div><span className="k">Документ</span>{documents?.offers.find((o) => o.value === r.document)?.label ?? r.document}</div>
                <div><span className="k">Подаден</span>{r.filed}</div>
                <div>{r.basis}</div>
                <div style={{ font: "400 11px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>{r.stamps}</div>
              </section>
            ))}
          <div style={CARD}>
            {documents?.refused && <div className="as-refused" role="alert">{documents.refused}</div>}
            <ActForm act={fileReport} hidden={{ entrance: entranceId }} title="Нов отчет" button="Подай отчета"
              hint="Подаденият отчет не се редактира."
              fields={[
                { name: "auditedOn", label: "Дата на проверката", type: "date" },
                { name: "periodFrom", label: "Проверен период от", type: "date" },
                { name: "periodTo", label: "Проверен период до", type: "date" },
                { name: "findings", label: "Констатации", type: "textarea" },
                { name: "document", label: "Съхранен документ", options: documents?.offers ?? [] },
              ]} />
          </div>
        </>
      )}
    </EntranceShell>
  );
}

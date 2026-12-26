import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { CLASS, DEFECT, URGENCY, options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { ActForm } from "@/app/(console)/ActForm";
import { convert, recordSla, resolve, triage } from "./actions";

export const metadata: Metadata = { title: "Сигнали за дефекти — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

/**
 * The defect inbox (WEB-116): each report with its status, its due day and whether it is overdue as the API reckons
 * them, its triage, its work order and its resolution; and the entrance's SLA per urgency class.
 */
// Rule: PM-MNT-014
export default async function DefectsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const path = { entranceId: view.kind === "ok" ? view.entrance.id : "" };
  const [listed, slas, units] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/defect-reports", { params: { path } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/defect-sla-settings", { params: { path } })),
        reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
      ])
    : [null, null, null];
  const unitName = (id: string) => units?.data?.find((u) => u.id === id)?.designation ?? id;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Сигнали за дефекти</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {asked.done === "1" && <div role="status" style={NOTE}>Записано.</div>}
          {!listed?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(listed, "сигналите за дефекти")}</div>}
          {listed?.data?.length === 0 && <div style={NOTE}>Няма подадени сигнали.</div>}
          {listed?.data?.map((r) => {
            const hidden = { entrance: view.entrance.id, report: r.defectReportId };
            return (
              <section key={r.defectReportId} className="co-card as-facts" style={CARD}>
                <div className="acct-title">{r.description}</div>
                <div><span className="k">Къде</span>{r.unitId ? `обект ${unitName(r.unitId)}` : r.commonPart}</div>
                <div><span className="k">Подаден</span>{dayOf(r.reportedOn)} · {r.photoDocumentIds.length} снимки</div>
                <div><span className="k">Състояние</span>{DEFECT[r.status]}{r.urgency ? ` · ${URGENCY[r.urgency]}` : ""}</div>
                <div><span className="k">Срок</span>{r.dueOn ? dayOf(r.dueOn) : "няма определен"} {r.overdue && <span className="badge crit">просрочен</span>}</div>
                {r.workOrderId && <Link href={`/entrance/work-orders?entrance=${view.entrance.id}&order=${r.workOrderId}`}>Ремонтна поръчка</Link>}
                {r.status !== "RESOLVED" && (
                  <>
                    <ActForm act={triage} hidden={hidden} button="Класифицирай" fields={[{ name: "urgency", label: "Спешност", options: options(URGENCY) }]} />
                    {!r.workOrderId && <ActForm act={convert} hidden={hidden} button="Заяви ремонт" fields={[{ name: "workClass", label: "Клас на ремонта", options: options(CLASS) }]} />}
                    <ActForm act={resolve} hidden={hidden} button="Отбележи като отстранен" />
                  </>
                )}
              </section>
            );
          })}
          <section className="co-card as-facts" style={CARD}>
            <div className="acct-title">Срокове за отстраняване</div>
            {!slas?.data && <div className="as-refused" role="alert">{unansweredBy(slas, "сроковете за отстраняване")}</div>}
            {slas?.data?.length === 0 && <div>Входът не е определил срокове.</div>}
            {slas?.data?.map((s) => <div key={s.settingId}>От {dayOf(s.effectiveFrom)}: {URGENCY[s.urgency]} — {s.days} календарни дни</div>)}
            <ActForm act={recordSla} hidden={{ entrance: view.entrance.id }} button="Запиши срока"
              fields={[{ name: "urgency", label: "Спешност", options: options(URGENCY) }, { name: "days", label: "Календарни дни от подаването" }, { name: "from", label: "В сила от", type: "date" }]} />
          </section>
        </>
      ) : (
        <div style={NOTE}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}

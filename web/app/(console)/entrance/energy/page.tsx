import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import ValidationReport from "../ValidationReport";
import { docLabel, SOURCE, STAGE } from "@/lib/compliance";
import { options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { openProgramme, recordStage } from "./actions";

export const metadata: Metadata = { title: "Енергийни програми — Етаж" };

/** Energy-efficiency programmes and their stages in order, each with its documents (WEB-119). The association gate is the API's. */
// Rule: PM-MNT-012
export default async function EnergyPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const path = { entranceId };
  const [read, orders, stored] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/energy-programmes", { params: { path } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/work-orders", { params: { path } })),
        reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path } })),
      ])
    : [null, null, null];
  const offers = (stored?.data ?? []).map((d) => ({ value: d.id, label: docLabel(d) }));
  const label = (id: string) => offers.find((o) => o.value === id)?.label ?? id.slice(0, 8);
  const file = [{ name: "document", label: "Съхранен документ", options: offers }, { name: "file", label: "или качете нов (PDF или снимка)", type: "file" as const }];
  return (
    <EntranceShell view={view} title="Енергийни програми" done={asked.done}>
      <div style={NOTE}>Саниране по държавна или европейска програма изисква сдружение на собствениците, вписано в БУЛСТАТ (чл. 25 ЗУЕС). Етапите следват един след друг: {Object.values(STAGE).join(", ")}.</div>
      {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "енергийните програми")}</div>}
      {view.kind === "ok" && !stored?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(stored, "съхранените документи")}</div>}
      {read?.data?.length === 0 && <div style={NOTE}>Няма вписани програми.</div>}
      {read?.data?.map((p) => (
        <section key={p.programmeId} className="co-card as-facts" style={CARD}>
          <div className="acct-title">{p.programmeName} — {p.programmeRef}</div>
          <div><span className="k">Източник</span>{SOURCE[p.source]}</div>
          <div><span className="k">Кандидат</span>{p.applicant.name}, БУЛСТАТ {p.applicant.bulstatCode}</div>
          <div><span className="k">Етап</span>{STAGE[p.stage]}</div>
          <ol>{p.stages.map((s) => <li key={s.stage}>{STAGE[s.stage]} — {dayOf(s.on)}: {s.documentIds.map((id, i) => <span key={id}>{i > 0 && "; "}{label(id)}<ValidationReport entrance={entranceId} doc={stored?.data?.find((d) => d.id === id)} /></span>)}{s.note ? ` (${s.note})` : ""}</li>)}</ol>
          {p.stage !== "MONITORING" && <ActForm act={recordStage} hidden={{ entrance: entranceId, programme: p.programmeId }} title="Следващ етап" button="Впиши етапа"
            fields={[
              { name: "stage", label: "Етап", options: options(STAGE).filter((o) => !p.stages.some((s) => s.stage === o.value)) },
              { name: "on", label: "Ден", type: "date" }, ...file,
              { name: "order", label: "Ремонтна поръчка (за изпълнението)", options: (orders?.data ?? []).map((o) => ({ value: o.workOrderId, label: o.description })) },
              { name: "note", label: "Бележка" },
            ]} />}
        </section>
      ))}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={openProgramme} hidden={{ entrance: entranceId }} title="Ново кандидатстване" button="Впиши кандидатстването"
            fields={[
              { name: "name", label: "Програма" }, { name: "ref", label: "Номер или обозначение" },
              { name: "source", label: "Източник на финансирането", options: options(SOURCE) },
              { name: "appliedOn", label: "Кандидатствано на", type: "date" }, ...file,
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

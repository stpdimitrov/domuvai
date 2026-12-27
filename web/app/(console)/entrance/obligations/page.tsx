import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { obligationRow, ROLE } from "@/lib/obligations";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { documentsOf } from "../documents";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { keep } from "./actions";

export const metadata: Metadata = { title: "Календар на задълженията — Етаж" };

/**
 * The entrance's compliance calendar (WEB-148): every statutory obligation as the API lists it, and the form that gives one
 * another owner or names its evidence document. Recording neither marks an obligation as met nor moves its due day.
 */
// Rule: PM-MNT-006, PM-GOV-007, PM-GOV-008
export default async function ObligationsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [calendar, documents] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/compliance/entrances/{entranceId}/obligations", { params: { path: { entranceId } } })),
        documentsOf(entranceId),
      ])
    : [null, null];
  const rows = (calendar?.data ?? []).map(obligationRow);
  return (
    <EntranceShell view={view} title="Календар на задълженията" done={asked.done}>
      {view.kind === "ok" && !calendar?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(calendar, "календара на задълженията")}</div>}
      {calendar?.data?.length === 0 && <div style={NOTE}>Няма задължения в календара.</div>}
      {!!rows.length && (
        <ul style={CARD}>
          {rows.map((r) => (
            <li key={r.id} data-obligation={r.id} style={r.overdue ? { color: "#8E2318" } : undefined}>
              {r.title} · {r.due} · отговаря {r.owner}{r.evidence && <> · доказателство <code>{r.evidence}</code></>}
            </li>
          ))}
        </ul>
      )}
      {view.kind === "ok" && calendar?.data && (
        <div style={CARD}>
          {documents?.refused && <div className="as-refused" role="alert">{documents.refused}</div>}
          <ActForm act={keep} hidden={{ entrance: entranceId }} title="Запиши към задължението" button="Запиши"
            hint="Нов отговорник, документ за доказателство или и двете. Записът се добавя, без да заменя предишните; той не отбелязва задължението като изпълнено."
            fields={[
              { name: "task", label: "Задължение", options: rows.map((r) => ({ value: r.id, label: `${r.title} · ${r.due}` })) },
              { name: "owner", label: "Нов отговорник (по избор)", options: Object.entries(ROLE).map(([value, label]) => ({ value, label: label! })) },
              { name: "document", label: "Документ за доказателство (по избор)", options: documents?.offers ?? [] },
              { name: "file", label: "или качете файл", type: "file" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

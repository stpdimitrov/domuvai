import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { RIGHT, breachRows, requestRows } from "@/lib/personalData";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { answerRequest, recordBreach, recordRequest, reportBreach } from "./actions";

export const metadata: Metadata = { title: "Лични данни — Етаж" };

/**
 * An entrance's personal-data breaches and data subjects' requests (WEB-143), each with the clock the API keeps. Who may
 * read and record is the API's; the web computes no deadline. The register of processing is on the compliance screen.
 */
// Rule: PM-SEC-007, PM-SEC-008
export default async function PersonalDataPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const path = { entranceId };
  const [breaches, requests] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/policy/entrances/{entranceId}/breaches", { params: { path } })),           // Rule: PM-SEC-008
        reach(() => api.GET("/api/policy/entrances/{entranceId}/subject-requests", { params: { path } })),   // Rule: PM-SEC-007
      ])
    : [null, null];
  return (
    <EntranceShell view={view} title="Лични данни" done={asked.done}>
      {view.kind === "ok" && (
        <>
          <div style={NOTE}><Link href={`/compliance/entrance?entrance=${encodeURIComponent(entranceId)}`}>Регистър на дейностите по обработване</Link></div>

          <div style={NOTE} className="acct-title">Нарушения на сигурността на личните данни</div>
          {!breaches?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(breaches, "нарушенията на входа")}</div>
            : breaches.data.length === 0 ? <div style={NOTE}>Няма записано нарушение.</div>
            : breachRows(breaches.data).map((b) => (
              <section key={b.id} className="co-card as-facts" style={CARD}>
                <div className={b.late ? "as-refused" : "acct-title"}>{b.status}</div>
                <div>{b.description}</div>
                <div>Открито на {b.detected}. Срок за докладване: {b.reportableBy}.{b.reported && ` Докладвано на ${b.reported}.`}</div>
                {!b.reported && (
                  <ActForm act={reportBreach} hidden={{ entrance: entranceId, incidentId: b.id }} button="Запиши докладването"
                    fields={[{ name: "reportedAt", label: "Кога е докладвано на надзорния орган", type: "datetime-local" }]} />
                )}
              </section>
            ))}
          <div style={CARD}>
            <ActForm act={recordBreach} hidden={{ entrance: entranceId }} title="Ново нарушение" button="Запиши нарушението"
              hint="Срокът тече от момента на откриването, не от записването. Системата не изпраща нищо на надзорния орган."
              fields={[
                { name: "detectedAt", label: "Кога е открито", type: "datetime-local" },
                { name: "description", label: "Какво се е случило", type: "textarea" },
              ]} />
          </div>

          <div style={NOTE} className="acct-title">Искания на субекти на данни</div>
          {!requests?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(requests, "исканията на субектите на данни")}</div>
            : requests.data.length === 0 ? <div style={NOTE}>Няма записано искане.</div>
            : requestRows(requests.data).map((r) => (
              <section key={r.id} className="co-card as-facts" style={CARD}>
                <div className={r.late ? "as-refused" : "acct-title"}>{r.status}</div>
                <div>{r.kind} — {r.reference}</div>
                <div>Получено на {r.received}. Срок за отговор: {r.due}.{r.answered && ` Отговорено на ${r.answered}.`}</div>
                {!r.answered && (
                  <ActForm act={answerRequest} hidden={{ entrance: entranceId, requestId: r.id }} button="Запиши отговора"
                    fields={[{ name: "answeredOn", label: "Дата на отговора", type: "date" }]} />
                )}
              </section>
            ))}
          <div style={CARD}>
            <ActForm act={recordRequest} hidden={{ entrance: entranceId }} title="Ново искане" button="Запиши искането"
              hint="Системата не изпраща нищо на лицето."
              fields={[
                { name: "kind", label: "Какво иска лицето", options: options(RIGHT) },
                { name: "receivedOn", label: "Получено на", type: "date" },
                { name: "reference", label: "Номер или описание на искането" },
              ]} />
          </div>
        </>
      )}
    </EntranceShell>
  );
}

import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { escalationNoticeRows, escalationRows } from "@/lib/agent";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { closeEscalation, markRead } from "./actions";
import Notices from "./Notices";

export const metadata: Metadata = { title: "Въпроси към домоуправителя — Етаж" };

/** The residents' hand-offs from the assistant to the manager (WEB-137): their notices, marked read and closed (WEB-156), under the demotion notices (WEB-154). */
// Rule: PM-AI-011
export default async function EscalationsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/agent/entrances/{entranceId}/escalations", { params: { path: { entranceId } } }))
    : null;
  const rows = read?.data && escalationRows(read.data);
  const noticed = view.kind === "ok"
    ? await reach(() => api.GET("/api/compliance/entrances/{entranceId}/escalation-notices", { params: { path: { entranceId } } }))
    : null;
  const notices = noticed?.data && escalationNoticeRows(noticed.data);
  return (
    <EntranceShell view={view} title="Въпроси към домоуправителя" done={asked.done}>
      {view.kind === "ok" && <Notices entranceId={entranceId} />}
      {view.kind === "ok" && !notices && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(noticed, "известията за предадени въпроси")}</div>}
      {notices && notices.length > 0 && (
        <section className="co-card as-facts" style={CARD}>
          <div className="acct-title">Известия за предадени въпроси</div>
          {notices.map((n) => <div key={n.id}>{n.at} — въпрос № {n.escalationId}</div>)}
        </section>
      )}
      <div style={NOTE}>Въпроси, които живущите са предали от асистента на домоуправителя. Тук се показва само въпросът; отговорът на асистента е в доказателствата за разговора.</div>
      {!rows && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "въпросите към домоуправителя")}</div>}
      {rows?.length === 0 && <div style={NOTE}>Няма предадени въпроси.</div>}
      {rows?.map((r) => (
        <section key={r.id} className="co-card as-facts" style={CARD}>
          <div className="acct-title">{r.at} — {r.capability}</div>
          <div>Въпрос № {r.id}</div>
          <div style={{ whiteSpace: "pre-wrap" }}>{r.question}</div>
          {r.readAt && <div>Отбелязан като прочетен на {r.readAt}.</div>}
          {/* a plain anchor: every read of the evidence is kept, so nothing may prefetch it */}
          <div><a href={`/entrance/escalations/evidence?entrance=${encodeURIComponent(entranceId)}&interaction=${encodeURIComponent(r.interactionId)}`}>Доказателства за разговора</a></div>
          {r.closed
            ? <div style={{ whiteSpace: "pre-wrap" }}>Затворен на {r.closed.at}: {r.closed.reason}</div>
            : (
              <>
                {/* one read mark per person, and readAt is only the first of them: offered while open */}
                <ActForm act={markRead} hidden={{ entrance: entranceId, escalation: r.id }} button="Отбележи като прочетен" />
                <ActForm act={closeEscalation} hidden={{ entrance: entranceId, escalation: r.id }} fields={[{ name: "reason", label: "Основание за затваряне (до 500 знака)", type: "textarea" }]} button="Затвори въпроса" />
              </>
            )}
        </section>
      ))}
    </EntranceShell>
  );
}

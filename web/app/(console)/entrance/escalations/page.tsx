import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { escalationRows } from "@/lib/agent";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import Notices from "./Notices";

export const metadata: Metadata = { title: "Въпроси към домоуправителя — Етаж" };

/** The residents' open hand-offs from the assistant to the manager (WEB-137), read only, under the demotion notices (WEB-154). */
// Rule: PM-AI-011
export default async function EscalationsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/agent/entrances/{entranceId}/escalations", { params: { path: { entranceId } } }))
    : null;
  const rows = read?.data && escalationRows(read.data);
  return (
    <EntranceShell view={view} title="Въпроси към домоуправителя" done={asked.done}>
      {view.kind === "ok" && <Notices entranceId={entranceId} />}
      <div style={NOTE}>Въпроси, които живущите са предали от асистента на домоуправителя. Показва се само въпросът, не и отговорът на асистента.</div>
      {!rows && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "въпросите към домоуправителя")}</div>}
      {rows?.length === 0 && <div style={NOTE}>Няма предадени въпроси.</div>}
      {rows?.map((r) => (
        <section key={r.id} className="co-card as-facts" style={CARD}>
          <div className="acct-title">{r.at} — {r.capability}</div>
          <div style={{ whiteSpace: "pre-wrap" }}>{r.question}</div>
        </section>
      ))}
    </EntranceShell>
  );
}

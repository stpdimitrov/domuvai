import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { evidenceParts, evidenceSources, releaseRows } from "@/lib/agent";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import EntranceShell, { CARD, NOTE } from "../../EntranceShell";

export const metadata: Metadata = { title: "Доказателства за разговора — Етаж" };

/** One interaction's evidence, read only (WEB-156). Who may read it is the API's, which keeps every attempt. */
// Rule: PM-AI-007
export default async function EvidencePage({ searchParams }: { searchParams: Promise<{ entrance?: string; interaction?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const interactionId = asked.interaction ?? "";
  const read = view.kind === "ok" && interactionId
    ? await reach(() => api.GET("/api/agent/entrances/{entranceId}/interactions/{interactionId}/evidence", { params: { path: { entranceId, interactionId } } }))
    : null;
  const parts = read?.data && evidenceParts(read.data);
  const releases = read?.data && releaseRows(read.data);
  const sources = read?.data ? evidenceSources(read.data) : [];
  return (
    <EntranceShell view={view} title="Доказателства за разговора">
      {view.kind === "ok" && !interactionId && <div style={NOTE}>Не е посочен разговор.</div>}
      {view.kind === "ok" && interactionId && !parts && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "доказателствата за разговора")}</div>}
      {parts && <div style={NOTE}>Разговор № {interactionId}. При прочита системата сверява текстовете с пазения хеш и при несъответствие не ги подава. Всеки прочит се записва.</div>}
      {parts && [...parts, ...sources].map((p) => (
        <section key={p.title} className="co-card as-facts" style={CARD}>
          <div className="acct-title">{p.title}</div>
          <div style={{ whiteSpace: "pre-wrap" }}>{p.text ?? "Няма такъв текст в записа."}</div>
        </section>
      ))}
      {releases?.length === 0 && <div style={NOTE}>Няма запис за одобрение от човек.</div>}
      {releases?.map((r) => (
        <section key={r.ref} className="co-card as-facts" style={CARD}>
          <div className="acct-title">Одобрено от човек на {r.at}</div>
          <div>Одобрил: {r.by}</div>
          <div>Запис: {r.ref}</div>
          <div>Хеш на съдържанието: {r.hash}</div>
          <div>Хеш с ключ: {r.keyed}</div>
          <div>Поправен преди одобрение: {r.corrected}</div>
        </section>
      ))}
    </EntranceShell>
  );
}

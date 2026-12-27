import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { MODE, MODE_MEANS, modeState } from "@/lib/agent";
import { entranceAt, reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { recordMode } from "./actions";

export const metadata: Metadata = { title: "Режим на асистента — Етаж" };

/** The entrance's processing mode in force, its dated history, and the form that records a new one (WEB-137). */
// Rule: PM-AI-013
export default async function AssistantModePage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/agent/entrances/{entranceId}/processing-mode", { params: { path: { entranceId } } }))
    : null;
  const mode = read?.data && modeState(read.data);
  return (
    <EntranceShell view={view} title="Режим на асистента" done={asked.done}>
      {!mode && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "режима на асистента")}</div>}
      {mode && (
        <section className="co-card as-facts" style={CARD}>
          <div className="acct-title">Към {mode.on}: {mode.inForce}</div>
          <div>{mode.means}</div>
          {mode.lapsed && <div className="as-refused">{mode.lapsed}</div>}
          {mode.history.length === 0 && <div>Още не е записван режим.</div>}
          <ol>{mode.history.map((r) => <li key={r.id}>{r.mode} — от {r.from}: {r.reason} ({r.by}, записано на {r.at})</li>)}</ol>
        </section>
      )}
      <div style={NOTE}>{Object.values(MODE).map((name, i) => <div key={name}>{name}: {Object.values(MODE_MEANS)[i]}</div>)}</div>
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={recordMode} hidden={{ entrance: entranceId }} title="Нов режим" button="Запиши режима"
            hint="Новият режим действа от днес."
            fields={[
              { name: "mode", label: "Режим", options: options(MODE) },
              { name: "reason", label: "Основание (напр. решение на общото събрание)", type: "textarea" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

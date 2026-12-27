import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { NATURE, STRUCTURE, historyRows } from "@/lib/commonParts";
import { entranceAt, reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { unansweredBy } from "@/lib/refusal";
import { ActForm, type Field } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { addPart, correctPart, seedParts, withdrawPart } from "./actions";

export const metadata: Metadata = { title: "Общи части — Етаж" };

const fields = (part?: { name: string; nature: string; costCentre?: string }): Field[] => [
  { name: "name", label: "Наименование", value: part?.name },
  { name: "nature", label: "Обща", options: options(NATURE), value: part?.nature },
  { name: "costCentre", label: "Разходен център (по желание)", value: part?.costCentre },
];

/**
 * An entrance's catalogue of common parts and its history (WEB-144). Who may read and enter is the API's; an entry is
 * never edited or removed — a correction or a withdrawal is a new one.
 */
// Rule: PM-ORG-008, PM-SEC-004
export default async function CommonPartsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const path = { entranceId };
  const [parts, history] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/registry/entrances/{entranceId}/common-parts", { params: { path } })),
        reach(() => api.GET("/api/registry/entrances/{entranceId}/common-parts/history", { params: { path } })),
      ])
    : [null, null];
  const hidden = { entrance: entranceId };
  return (
    <EntranceShell view={view} title="Общи части" done={asked.done}>
      {!parts?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(parts, "общите части на входа")}</div>
        : parts.data.length === 0 ? <div style={NOTE}>Регистърът на общите части е празен.</div>
        : parts.data.map((p) => (
          <section key={p.partId} className="co-card as-facts" style={CARD}>
            <div className="acct-title">{p.name}</div>
            <div><span className="k">Обща</span>{NATURE[p.nature] ?? p.nature}</div>
            <div><span className="k">Разходен център</span>{p.costCentre ?? "не е посочен"}</div>
            <details>
              <summary>Поправи или извади от регистъра</summary>
              <ActForm key={p.entryId} act={correctPart} hidden={{ ...hidden, part: p.partId }} button="Запиши поправката"
                hint="Попълват се всички данни. Предишният запис остава в историята." fields={fields(p)} />
              <ActForm act={withdrawPart} hidden={{ ...hidden, part: p.partId }} button="Извади от регистъра" />
            </details>
          </section>
        ))}

      {/* seeded only with no entry at all: a catalogue whose parts are all withdrawn still has them */}
      {history?.data?.length === 0 && (
        <div style={CARD}>
          <ActForm act={seedParts} hidden={hidden} title="Начално попълване" button="Попълни по подразбиране"
            hint="Вписват се покрив, фасада и стълбище, а при сграда с асансьор и асансьорна шахта."
            fields={[{ name: "structureType", label: "Вид сграда", options: options(STRUCTURE) }]} />
        </div>
      )}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={addPart} hidden={hidden} title="Нова обща част" button="Впиши частта" fields={fields()} />
        </div>
      )}

      {view.kind === "ok" && (
        <>
          <div style={NOTE} className="acct-title">История на регистъра</div>
          {!history?.data ? <div className="as-refused" role="alert" style={CARD}>{unansweredBy(history, "историята на регистъра")}</div>
            : history.data.length === 0 ? <div style={NOTE}>Няма записи.</div>
            : (
              <section className="co-card as-facts" style={CARD}>
                <ul>{historyRows(history.data).map((h) => (
                  <li key={h.id}>{h.at} — {h.did}: {h.name}, обща {h.nature}{h.costCentre ? `, разходен център ${h.costCentre}` : ""}{h.by ? `; вписал ${h.by}` : ""}</li>
                ))}</ul>
              </section>
            )}
        </>
      )}
    </EntranceShell>
  );
}

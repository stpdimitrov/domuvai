import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { PASSPORT, TASK } from "@/lib/assets";
import { entranceAt, eur, reach } from "@/lib/console";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { passedDecisions } from "../charges/decisions";
import { certificateFields } from "../certificates";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { recordPassport } from "./actions";

export const metadata: Metadata = { title: "Технически паспорт — Етаж" };

/** The entrance's technical passports, their measures and the tasks they became (WEB-117). */
// Rule: PM-MNT-005, PM-MNT-006
export default async function PassportPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [read, decisions, certificate] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/technical-passports", { params: { path: { entranceId } } })),
        passedDecisions(entranceId),
        certificateFields(entranceId),
      ])
    : [null, null, null];
  const standing = read?.data;
  const offers = decisions && "passed" in decisions ? decisions.passed.map((d) => ({ value: d.id, label: d.label })) : [];
  return (
    <EntranceShell view={view} title="Технически паспорт" done={asked.done}>
      {!standing && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "техническите паспорти")}</div>}
      {standing && <div style={NOTE}>Към {dayOf(standing.on)}: <span className={`badge ${standing.status === "VALID" ? "calm" : "warn"}`}>{PASSPORT[standing.status]}</span></div>}
      {standing?.passports.map((p) => (
        <section key={p.passportId} className="co-card as-facts" style={CARD}>
          <div className="acct-title">Паспорт от {dayOf(p.issuedOn)} — {p.issuer}{p.passportId === standing.current ? " (текущ)" : ""}</div>
          <div><span className="k">Валиден до</span>{p.validUntil ? dayOf(p.validUntil) : "без посочен срок"}</div>
          {p.measures.length === 0 && <div>Паспортът не предписва мерки.</div>}
          <ol>{p.measures.map((m) => (
            <li key={m.seq}>{m.description} — срок {dayOf(m.dueOn)}, от фонда {eur(m.fundEstimateMinor)}
              {m.taskState && <> · <span className={`badge ${m.taskState === "OVERDUE" ? "crit" : "calm"}`}>{TASK[m.taskState]}</span></>}</li>
          ))}</ol>
        </section>
      ))}
      {view.kind === "ok" && certificate && (
        <div style={CARD}>
          {decisions && "refused" in decisions && <div className="as-refused" role="alert">{decisions.refused}</div>}
          {certificate.refused && <div className="as-refused" role="alert">{certificate.refused}</div>}
          <ActForm act={recordPassport} hidden={{ entrance: entranceId }} title="Нов технически паспорт" button="Впиши паспорта"
            hint="Мерките се пишат по една на ред: „срок; сума в евро; какво се предписва“. Всяка става задача в календара."
            fields={[
              { name: "decision", label: "Решение на общото събрание за възлагането", options: offers },
              { name: "other", label: "или идентификатор на друго решение" },
              { name: "issuedOn", label: "Издаден на", type: "date" },
              { name: "issuer", label: "Издател" },
              { name: "validUntil", label: "Валиден до (ако е посочено)", type: "date" },
              ...certificate.fields,
              { name: "measures", label: "Предписани мерки", type: "textarea" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

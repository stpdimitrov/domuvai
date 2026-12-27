import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import ValidationReport from "../ValidationReport";
import { docLabel, VIOLATION, VIOLATION_STATUS } from "@/lib/compliance";
import { options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import PartyPicker from "../PartyPicker";
import { protocol, record, step } from "./actions";

export const metadata: Metadata = { title: "Нарушения — Етаж" };

/** The violation register: what was seen, its photos, the house rules then in force and the constative protocol (WEB-119). */
// Rule: PM-MNT-011, PM-DOC-004
export default async function ViolationsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const path = { entranceId };
  const [read, units, stored] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/violations", { params: { path } })),
        reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
        reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path } })),
      ])
    : [null, null, null];
  const offers = (stored?.data ?? []).map((d) => ({ value: d.id, label: docLabel(d) }));
  const photos = (stored?.data ?? []).filter((d) => d.kind === "DEFECT_PHOTO").map((d) => ({ value: d.id, label: docLabel(d) }));
  const label = (id: string) => { const d = stored?.data?.find((x) => x.id === id); return d ? docLabel(d) : id.slice(0, 8); };
  const unit = (id: string) => units?.data?.find((u) => u.id === id)?.designation ?? id.slice(0, 8);
  return (
    <EntranceShell view={view} title="Нарушения" done={asked.done}>
      {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "регистъра на нарушенията")}</div>}
      {read?.data?.length === 0 && <div style={NOTE}>Няма вписани нарушения.</div>}
      {read?.data?.map((v) => (
        <section key={v.violationId} className="co-card as-facts" style={CARD}>
          <div className="acct-title">{v.description}</div>
          <div><span className="k">Вид</span>{VIOLATION[v.kind]}</div>
          <div><span className="k">Видяно на</span>{dayOf(v.observedOn)}{v.unitId ? `, обект ${unit(v.unitId)}` : ""}</div>
          <div><span className="k">Състояние</span>{VIOLATION_STATUS[v.status]}</div>
          <div><span className="k">Правилник</span>{v.houseRules ? `редакция ${v.houseRules.number} към този ден` : "няма действаща редакция към този ден"}</div>
          <div><span className="k">Снимки</span>{v.photoDocumentIds.map((id, i) => <span key={id}>{i > 0 && "; "}{label(id)}<ValidationReport entrance={entranceId} doc={stored?.data?.find((d) => d.id === id)} /></span>)}</div>
          <ul>{v.steps.map((s, i) => <li key={i}>{dayOf(s.on)} — {VIOLATION_STATUS[s.status]}{s.protocolDocumentId ? `, ${label(s.protocolDocumentId)}` : ""}<ValidationReport entrance={entranceId} doc={stored?.data?.find((d) => d.id === s.protocolDocumentId)} />{s.note ? `: ${s.note}` : ""}</li>)}</ul>
          <ActForm act={step} hidden={{ entrance: entranceId, violation: v.violationId }} title="Следваща стъпка" button="Впиши стъпката"
            hint="Констатирано се вписва с констативния протокол; след това нарушението е отстранено или предадено."
            fields={[
              { name: "status", label: "Ново състояние", options: options(VIOLATION_STATUS).filter((o) => o.value !== "OPEN") },
              { name: "on", label: "Ден", type: "date" },
              { name: "document", label: "Констативен протокол или друг документ", options: offers },
              { name: "note", label: "Бележка" },
            ]} />
        </section>
      ))}
      {view.kind === "ok" && !stored?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(stored, "съхранените документи")}</div>}
      {view.kind === "ok" && (
        <div style={NOTE}><Link href={`/entrance/constative-protocols?entrance=${entranceId}`}>Съставяне и подписване на констативен протокол от вписано нарушение</Link></div>
      )}
      {view.kind === "ok" && (
        <div style={CARD}>
          <PartyPicker id="parties-breach" entrance={entranceId} />
          <ActForm act={protocol} hidden={{ entrance: entranceId }} title="Констативен протокол" button="Качи протокола"
            hint="След качването протоколът се избира при стъпката „констатирано“."
            fields={[
              { name: "party", label: "Нарушител (идентификатор на лицето)", list: "parties-breach" },
              { name: "description", label: "Какво е нарушението", type: "textarea" },
              { name: "occurredAt", label: "Кога е извършено", type: "datetime-local" },
              { name: "location", label: "Къде е извършено" },
              { name: "file", label: "Протоколът (PDF или снимка)", type: "file" },
              { name: "paperLocation", label: "Къде се пази оригиналът" },
              { name: "paperCustodian", label: "Кой пази оригинала" },
            ]} />
        </div>
      )}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={record} hidden={{ entrance: entranceId }} title="Ново нарушение" button="Впиши нарушението"
            fields={[
              { name: "kind", label: "Вид на нарушението", options: options(VIOLATION) },
              { name: "unit", label: "Обект (ако е известен)", options: (units?.data ?? []).map((u) => ({ value: u.id, label: u.designation })) },
              { name: "description", label: "Какво е видяно", type: "textarea" },
              { name: "observedOn", label: "Видяно на", type: "date" },
              { name: "document", label: "Съхранена снимка", options: photos },
              { name: "file", label: "Нови снимки", type: "file", multiple: true },
              { name: "capturedAt", label: "Кога са направени (ако снимката не носи час), ГГГГ-ММ-ДДTчч:мм" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

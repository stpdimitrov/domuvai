import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import ValidationReport from "../ValidationReport";
import { docLabel, VIOLATION } from "@/lib/compliance";
import { entranceAt, reach } from "@/lib/console";
import { protocolView } from "@/lib/constativeProtocol";
import { myProtocolHref } from "@/lib/myProtocol";
import { unansweredBy } from "@/lib/refusal";
import { dayOf } from "@/lib/registers";
import { ActForm } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import PartyPicker from "../PartyPicker";
import { draw, sign } from "./actions";

export const metadata: Metadata = { title: "Констативни протоколи — Етаж" };

/**
 * The constative protocols of breaches (WEB-146): the stored ones, one opened with its signatories, signatures and text,
 * and the form that draws a new one from the violation register. Nothing drawn or signed is edited.
 */
// Rule: PM-DOC-003, PM-SYS-003
export default async function ConstativeProtocolsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; document?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const path = { entranceId };
  const [stored, violations] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path, query: { kind: "CONSTATIVE_PROTOCOL" } } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/violations", { params: { path } })),
      ])
    : [null, null];
  const documentId = view.kind === "ok" ? asked.document : undefined;
  const protocol = documentId
    ? await reach(() => api.GET("/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}", { params: { path: { entranceId, documentId } } }))
    : null;
  const text = documentId && protocol?.data
    ? await reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents/{documentId}/content", { params: { path: { entranceId, documentId } }, parseAs: "text" }))
    : null;
  const p = protocol?.data ? protocolView(protocol.data) : null;
  const open = (violations?.data ?? []).filter((v) => v.status === "OPEN")
    .map((v) => ({ value: v.violationId, label: `${VIOLATION[v.kind]} · ${dayOf(v.observedOn)} · ${v.description}` }));
  return (
    <EntranceShell view={view} title="Констативни протоколи" done={asked.done}>
      {view.kind === "ok" && !stored?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(stored, "съхранените протоколи")}</div>}
      {stored?.data?.length === 0 && <div style={NOTE}>Няма съхранени констативни протоколи.</div>}
      {!!stored?.data?.length && (
        <ul style={CARD}>
          {stored.data.map((d) => <li key={d.id}><Link href={`/entrance/constative-protocols?entrance=${entranceId}&document=${d.id}`}>{docLabel(d)}</Link><ValidationReport entrance={entranceId} doc={d} /></li>)}
        </ul>
      )}
      {documentId && !p && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(protocol, "протокола")}</div>}
      {p && documentId && (
        <section className="co-card as-facts" style={CARD}>
          <div className="acct-title">Протокол, съставен на {p.drawnOn}: {p.state}</div>
          <div><span className="k">Нарушение</span><code>{p.violation}</code></div>
          <div><span className="k">Хеш</span><code>{p.hash}</code></div>
          <div><span className="k">Изискуеми подписи</span></div>
          <ul>{p.required.map((r) => <li key={r}>{r}</li>)}</ul>
          <div><span className="k">Положени подписи</span>{p.signatures.length === 0 && "още няма"}</div>
          <ul>{p.signatures.map((s) => <li key={s.party}>{s.capacity} · <code>{s.party}</code> · {s.signedAt} · хеш <code>{s.signedHash}</code></li>)}</ul>
          {typeof text?.data === "string" ? <pre style={{ whiteSpace: "pre-wrap" }}>{text.data}</pre>
            : <div className="as-refused" role="alert">{unansweredBy(text, "текста на протокола")}</div>}
          <div><span className="k">Връзка за подписващите</span><Link href={myProtocolHref(entranceId, documentId) ?? ""}>страницата за подпис</Link></div>
          {p.offersSigning && (
            <ActForm act={sign} hidden={{ entrance: entranceId, document: documentId }} button="Подпиши"
              hint="Подписвате от свое име, веднъж; подписът не се изтрива." />
          )}
        </section>
      )}
      {view.kind === "ok" && (
        <div style={CARD}>
          {!violations?.data && <div className="as-refused" role="alert">{unansweredBy(violations, "регистъра на нарушенията")}</div>}
          <PartyPicker id="parties-protocol" entrance={entranceId} />
          <ActForm act={draw} hidden={{ entrance: entranceId }} title="Нов констативен протокол" button="Състави протокола"
            hint="Текстът се съставя от системата на български език от вписаното нарушение; кой трябва да го подпише се определя в деня на съставянето."
            fields={[
              { name: "violation", label: "Открито нарушение", options: open },
              { name: "party", label: "Извършител (идентификатор на лицето)", list: "parties-protocol" },
              { name: "location", label: "Къде е нарушението" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}

import type { Metadata } from "next";
import { randomUUID } from "node:crypto";
import { api } from "@/lib/api/client";
import { entrances, inTurn, isProfessional, reach } from "@/lib/console";
import { BILLED_TO, firmsOf, invoiceRows } from "@/lib/firmInvoices";
import { options } from "@/lib/maintenance";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import NoEntrance from "@/app/(console)/NoEntrance";
import { issueInvoice } from "./actions";

export const metadata: Metadata = { title: "Фактури на фирмата — Етаж" };
export const dynamic = "force-dynamic";   // the series is read per request, as the person signed in — never at build

const CARD = { margin: "16px 24px" } as const;

/**
 * The firm's own invoices to the condominiums it manages (WEB-142): its own series, apart from any entrance's fund.
 * The firm is the one the entrances' mandates name. Who may read or issue is the API's, shown in its words. A
 * self-managed deployment has no firm and no invoicing.
 */
// Rule: PM-PMC-009
// Rule: PM-PMC-014
export default async function InvoicesPage({ searchParams }: { searchParams: Promise<{ done?: string }> }) {
  const bar = (
    <div className="topbar">
      <span className="meta">Фактури на фирмата към етажните собствености — отделна серия от фондовете на входовете</span>
    </div>
  );
  if (!(await isProfessional())) return <>{bar}<div style={CARD}>В самоуправление няма фирма и фактуриране.</div></>;

  const [asked, listed] = await Promise.all([searchParams, entrances()]);
  if (listed.kind !== "ok") {
    return <>{bar}<div className="as-refused" role="alert" style={CARD}>{unanswered(listed.kind === "unlisted" ? listed : null, "списъка на входовете")}</div></>;
  }
  if (!listed.entrances.length) return <>{bar}<div style={CARD}><NoEntrance /></div></>;

  const names = Object.fromEntries(listed.entrances.map((e) => [e.id, e.label]));
  const contracts = await inTurn(listed.entrances, async (e) => ({
    entrance: e,
    read: await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/firm-contract", { params: { path: { entranceId: e.id } } })),
  }));
  const unread = contracts.filter((c) => !c.read?.data);
  const managed = contracts.filter((c) => c.read?.data?.partyId);
  const series = await inTurn(firmsOf(managed.map((c) => c.read!.data!)), async (firmId) => ({
    firmId,
    read: await reach(() => api.GET("/api/money/firms/{firmId}/invoices", { params: { path: { firmId } } })),
  }));

  return (
    <>
      {bar}
      {asked.done && <div role="status" style={CARD}>Издадена е фактура № {asked.done}.</div>}
      {unread.map((c) => (
        <div key={c.entrance.id} className="as-refused" role="alert" style={CARD}>{c.entrance.label}: {unansweredBy(c.read, "договора с фирмата")}</div>
      ))}
      {!managed.length && !unread.length && <div style={CARD}>Нито един вход няма действащ договор с фирмата.</div>}
      {series.map(({ firmId, read }) => (
        <section key={firmId} className="co-card as-facts" style={CARD}>
          <div className="acct-title">Серия на фирмата {firmId.slice(0, 8)}</div>
          {!read?.data ? <div className="as-refused" role="alert">{unansweredBy(read, "фактурите")}</div> : !read.data.length ? <div>Още няма издадена фактура.</div> : (
            <ol>
              {invoiceRows(read.data, names).map((r) => (
                <li key={r.id} value={r.number}>
                  <div className="acct-title">№ {r.number} · {r.entrance} · {r.period} · {r.amount}</div>
                  <div>До: {r.billedTo}; издадена на {r.issuedOn}</div>
                  <div>{r.description}</div>
                </li>
              ))}
            </ol>
          )}
          <div className="as-hint">ДДС не е приложен: ставката и данъчното третиране трябва първо да се потвърдят от счетоводител.</div>
        </section>
      ))}
      {managed.length > 0 && (
        <div style={CARD}>
          <ActForm act={issueInvoice} hidden={{ key: randomUUID() }} title="Нова фактура" button="Издай"
            hint="Издадена фактура не се променя. Номерът е следващият в серията на фирмата. Плащането не става през системата."
            fields={[
              { name: "entrance", label: "Вход", options: managed.map((c) => ({ value: c.entrance.id, label: c.entrance.label })) },
              { name: "billedTo", label: "На кого", options: options(BILLED_TO) },
              { name: "period", label: "За месец (ГГГГ-ММ)" },
              { name: "description", label: "За какво" },
              { name: "amount", label: "Сума в евро (например 120,50)" },
            ]} />
        </div>
      )}
    </>
  );
}

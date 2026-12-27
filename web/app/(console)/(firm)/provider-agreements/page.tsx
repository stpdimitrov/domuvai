import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { agreementRows, LOCALITY } from "@/lib/providerAgreements";
import { options } from "@/lib/maintenance";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { recordAgreement } from "./actions";

export const metadata: Metadata = { title: "Споразумения с доставчици на модел — Етаж" };
export const dynamic = "force-dynamic";   // the records are read per request, as the person signed in — never at build

const CARD = { margin: "16px 24px" } as const;

// Rule: PM-SYS-004
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Sofia" }).format(new Date());

/**
 * The deployment's record of its model providers' processing agreements, and the form that records a new one or an end
 * (WEB-139). Offered whoever signs in: only the deployment's administrator may read or record, and the API's refusal is
 * shown in its words.
 */
// Rule: PM-AI-013
export default async function ProviderAgreementsPage({ searchParams }: { searchParams: Promise<{ done?: string }> }) {
  const [asked, read] = await Promise.all([searchParams, reach(() => api.GET("/api/agent/provider-agreements"))]);
  const rows = read?.data && agreementRows(read.data, today());
  return (
    <>
      <div className="topbar">
        <span className="meta">Споразумения с доставчици на модел за обработване на лични данни</span>
      </div>
      {asked.done && <div role="status" style={CARD}>Записано.</div>}
      {!rows && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "споразуменията")}</div>}
      {rows && (
        <section className="co-card as-facts" style={CARD}>
          {rows.length === 0 && <div>Още не е записвано споразумение.</div>}
          <ol>
            {rows.map((r) => (
              <li key={r.id}>
                <div className="acct-title">{r.provider} — {r.locality}</div>
                <div>Споразумение {r.reference}; от {r.from}; {r.until}</div>
                {r.replaced && <div>{r.replaced}</div>}
                <div>SHA-256: <code style={{ overflowWrap: "anywhere" }}>{r.hash}</code></div>
              </li>
            ))}
          </ol>
        </section>
      )}
      <div style={CARD}>
        <ActForm act={recordAgreement} hidden={{}} title="Нов запис" button="Запиши"
          hint="Записите не се променят. Край на споразумение е нов запис за същия доставчик с „Невалидно от“; ако тази дата съвпада с първия ден, споразумението е оттеглено и никога не влиза в сила. Кой може да записва, решава системата."
          fields={[
            { name: "provider", label: "Доставчик" },
            { name: "locality", label: "Къде работи моделът", options: options(LOCALITY) },
            { name: "agreementRef", label: "Номер на споразумението" },
            { name: "documentHash", label: "SHA-256 на подписания документ (64 знака)" },
            { name: "validFrom", label: "Валидно от", type: "date" },
            { name: "validTo", label: "Невалидно от (празно, ако няма край)", type: "date" },
          ]} />
      </div>
    </>
  );
}

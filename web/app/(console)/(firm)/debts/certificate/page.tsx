import type { Metadata } from "next";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { entrances, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { figures } from "@/lib/certificate";
import { signatories } from "../certificates";

export const metadata: Metadata = { title: "Удостоверение за задължения — Етаж" };

const date = (iso: string) => iso.split("-").reverse().join(".");
// Printed, the certificate alone: the console around it is left off the page.
const PRINT = "@media print { body * { visibility: hidden } .certificate, .certificate * { visibility: visible } .certificate { position: absolute; inset: 0 auto auto 0; margin: 0 !important; border: 0 !important } .no-print { display: none } }";

/**
 * One certificate of a unit's outstanding obligations, printable (WEB-90). Rule: PM-DEBT-007 — dated and signed, for use
 * on sale: its day, its frozen figures and its signatory are the API's as issued, read back by its id (the read is the
 * API's to log); never the unit's arrears of today. What pins its basis is printed with it. A refusal is shown in the
 * API's words.
 */
// Rule: PM-DEBT-007
export default async function CertificatePage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; unit?: string | string[]; id?: string | string[] }> }) {
  const { entrance, unit, id } = await searchParams;
  if (typeof entrance !== "string" || typeof unit !== "string" || typeof id !== "string") {
    return <div style={{ padding: "16px 24px" }}>Удостоверението не е посочено. <Link href="/debts">Към задълженията</Link></div>;
  }
  const path = { entranceId: entrance, unitId: unit, certificateId: id };
  const [answer, units, listed] = await Promise.all([
    reach(() => api.GET("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates/{certificateId}", { params: { path } })),
    reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId: entrance } } })),
    entrances(),
  ]);
  if (!answer?.data) {
    return <div style={{ padding: "16px 24px" }} role="alert">{unansweredBy(answer, "удостоверението")} <Link href="/debts">Към задълженията</Link></div>;
  }
  const c = answer.data;
  const signer = (await signatories(entrance, [c])).get(c.certificateId);
  const designation = units?.data?.find((u) => u.id === c.unitId)?.designation ?? `обект ${c.unitId}`;
  const label = listed.kind === "ok" ? listed.entrances.find((e) => e.id === c.entranceId)?.label : undefined;

  return (
    <>
      <style>{PRINT}</style>
      <div className="topbar no-print">
        <span className="title">Удостоверение за задължения</span>
        <Link href={`/debts?entrance=${entrance}&cert=${unit}#cert`} className="chip">← удостоверенията на обекта</Link>
      </div>
      <article className="certificate" data-certificate={c.certificateId}
        style={{ margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "28px 32px", maxWidth: 720, font: "400 13px/1.6 'IBM Plex Sans'" }}>
        <h1 style={{ font: "600 17px/1.3 'IBM Plex Sans'", margin: "0 0 4px" }}>Удостоверение за наличието или липсата на задължения</h1>
        <div style={{ color: "#5C605E" }}>по чл. 23 ЗУЕС · №&nbsp;{c.certificateId}</div>
        <p>
          Етажната собственост {label ? `„${label}“` : c.entranceId} удостоверява, че към <strong>{date(c.issuedOn)}</strong> задълженията
          на обект <strong>{designation}</strong> към нея са:
        </p>
        <table style={{ borderCollapse: "collapse", margin: "8px 0 16px" }}>
          <tbody>
            {figures(c).map(([what, amount]) => (
              <tr key={what}>
                <td style={{ padding: "3px 24px 3px 0" }}>{what}</td>
                <td style={{ padding: "3px 0", textAlign: "right", fontVariantNumeric: "tabular-nums", fontWeight: 500 }}>{amount}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <p>Сумите са замразени при издаването: плащане или начисление след {date(c.issuedOn)} не ги променя.</p>
        <p style={{ marginTop: 28 }}>Дата: {date(c.issuedOn)}<br />Подписано от: {signer}</p>
        <p style={{ marginTop: 28 }}>Подпис: ..................................</p>
        <div style={{ marginTop: 24, font: "400 11px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
          основание {c.basisHash} · закон {c.lawVersion} · изчислител {c.engineVersion}
          {c.issuedAt && <> · издадено {c.issuedAt.slice(0, 16).replace("T", " ")} UTC</>}
        </div>
      </article>
    </>
  );
}

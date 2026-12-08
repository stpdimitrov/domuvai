"use client";

import Link from "next/link";
import { useActionState } from "react";
import { issueCertificate, type CertificateState } from "./actions";

/**
 * A unit's certificates of outstanding obligations, and a new one issued (WEB-90). Works without a script — the server's
 * action takes the person to the certificate as issued, or answers with the API's refusal. Each line is the API's, as
 * issued: its day, what was owed and who signed it; it opens the certificate, ready to print.
 */
// Rule: PM-DEBT-007, PM-SEC-001
export default function CertificateForm({ entrance, unit, designation, issued, unread, mintedKey }: {
  entrance: string; unit: string; designation: string; issued: { id: string; line: string }[]; unread?: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<CertificateState, FormData>(issueCertificate, {});
  return (
    <form id="cert" action={act} className="as-form" style={{ margin: "8px 16px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="unit" value={unit} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <div className="wide acct-title">Удостоверения за задължения · {designation}</div>
      <div className="wide as-hint">
        Удостоверение за наличието или липсата на задължения на обекта, за продажба (чл. 23 ЗУЕС, PM-DEBT-007): с днешна дата,
        подписано от вас, сумата — задълженията на обекта днес, замразени при издаването.
      </div>
      {unread ? <div className="wide as-refused" role="alert">{unread}</div> : (
        <ol className="wide" data-certificates="">
          {issued.length === 0 ? <li>Няма издадени удостоверения.</li> : issued.map((c) => (
            <li key={c.id}><Link href={`/debts/certificate?entrance=${entrance}&unit=${unit}&id=${c.id}`}>{c.line}</Link></li>
          ))}
        </ol>
      )}
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Издава се…" : "Издай удостоверение"}</button>
      </div>
    </form>
  );
}

"use client";

import { useActionState } from "react";
import { adoptStatement, type FormState } from "./actions";

/** The draft recorded as the GA adopted it (WEB-114). Works without a script. Recorded once said, never edited. */
// Rule: PM-REG-006, PM-SEC-001
export default function AdoptForm({ entrance, year, asOf, offers }: { entrance: string; year: number; asOf: string; offers: { id: string; label: string }[] }) {
  const [state, act, pending] = useActionState<FormState, FormData>(adoptStatement, {});
  const input = state.input ?? {};
  return (
    <form action={act} key={JSON.stringify(state.input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="year" value={year} />
      <input type="hidden" name="asOf" value={asOf} />
      <div className="wide acct-title">Записване на приетата справка</div>
      <div className="wide as-hint">Общото събрание приема справката (PM-REG-006). Записват се редовете към {asOf.split("-").reverse().join(".")} и решението; записът не се променя.</div>
      <label className="wide">Решение на общото събрание
        <select name="decision" defaultValue={input.decision ?? ""}>
          <option value="">— изберете —</option>
          {offers.map((o) => <option key={o.id} value={o.id}>{o.label}</option>)}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши приетата справка"}</button></div>
    </form>
  );
}

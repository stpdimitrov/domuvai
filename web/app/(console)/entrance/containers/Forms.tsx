"use client";

import { useActionState } from "react";
import { acknowledge, fileApplication, type FormState } from "./actions";

/** A new application under a GA decision (WEB-114). Works without a script. */
// Rule: PM-REG-007, PM-SEC-001
export function ApplicationForm({ entrance, offers }: { entrance: string; offers: { id: string; label: string }[] }) {
  const [state, act, pending] = useActionState<FormState, FormData>(fileApplication, {});
  const input = state.input ?? {};
  return (
    <form action={act} key={JSON.stringify(state.input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Записване на подадено заявление</div>
      <div className="wide as-hint">Общото събрание решава колко контейнера да се поискат (PM-REG-007). Записва се решението, броят и денят на подаване в общината; записът не се променя.</div>
      <label className="wide">Решение на общото събрание
        <select name="decision" defaultValue={input.decision ?? ""}>
          <option value="">— изберете —</option>
          {offers.map((o) => <option key={o.id} value={o.id}>{o.label}</option>)}
        </select>
      </label>
      <label>Брой контейнери<input name="containers" defaultValue={input.containers} inputMode="numeric" /></label>
      <label>Подадено на<input type="date" name="submittedOn" defaultValue={input.submittedOn} /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши заявлението"}</button></div>
    </form>
  );
}

/** The municipality's acknowledgement slot of one application: filled once. */
// Rule: PM-REG-007, PM-SEC-001
export function AcknowledgeForm({ entrance, application }: { entrance: string; application: string }) {
  const [state, act, pending] = useActionState<FormState, FormData>(acknowledge, {});
  const input = state.input ?? {};
  return (
    <form action={act} key={JSON.stringify(state.input ?? null)} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="application" value={application} />
      <label>Входящ номер от общината<input name="reference" defaultValue={input.reference} /></label>
      <label>Потвърдено на<input type="date" name="acknowledgedOn" defaultValue={input.acknowledgedOn} /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip" disabled={pending}>{pending ? "Записва се…" : "Впиши потвърждението"}</button></div>
    </form>
  );
}

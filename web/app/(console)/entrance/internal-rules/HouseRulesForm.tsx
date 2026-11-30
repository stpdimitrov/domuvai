"use client";

import { useActionState } from "react";
import { record, type HouseRulesState } from "./actions";
import VersionRecord from "./VersionRecord";

/**
 * A version of the internal rules recorded from the protocol that adopted it (WEB-68) — works without a script.
 * Offered whoever signs in: only the deployment's administrator may (Rule: PM-SEC-001), and the API's refusal is shown
 * in its words with the fields kept. What a version must hold is the API's too (Rule: PM-GOV-017).
 */
// Rule: PM-GOV-017, PM-SEC-001
export default function HouseRulesForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<HouseRulesState, FormData>(record, {});
  const v = state.values;
  return (
    <form action={act} key={JSON.stringify(v ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Записване на редакция на правилника</div>
      <div className="wide as-hint">
        Редакцията се записва по протокола, с който е приета, и след записването не се променя; следващата влиза в сила от по-късна дата.
        Кой може да записва и какво е задължително, решава системата.
      </div>
      <label className="wide">Текст на правилника<textarea name="text" defaultValue={v?.text} rows={12} required /></label>
      <label>Протокол, с който е приет<input type="text" name="protocolRef" defaultValue={v?.protocolRef} required autoComplete="off" /></label>
      <label>Приет на<input type="date" name="adoptedOn" defaultValue={v?.adoptedOn} required /></label>
      <label>В сила от<input type="date" name="inForceFrom" defaultValue={v?.inForceFrom} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Редакцията е записана. <VersionRecord version={state.done} /></div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши редакцията"}</button></div>
    </form>
  );
}

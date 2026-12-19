"use client";

import { useActionState } from "react";
import { correct, type CorrectionState } from "./actions";
import PaperRecord from "./PaperRecord";

/**
 * A mis-recorded decision corrected by a new record with a reason (WEB-108) — works without a script. The old record is
 * kept and shown as superseded; who may correct is the API's (PM-SEC-001), its refusal shown in its words, the form kept.
 */
// Rule: PM-SEC-004, PM-FEE-012
export default function CorrectionForm({ entrance, mintedKey, decisions }: { entrance: string; mintedKey: string; decisions: string[] }) {
  const [state, act, pending] = useActionState<CorrectionState, FormData>(correct, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <div className="wide acct-title">Поправка на вписано решение</div>
      <div className="wide as-hint">Грешно вписаното решение не се изтрива и не се променя: поправката го заменя и се пази с причината. Маркировките за разход и опрощаване не се пренасят.</div>
      <label>Номер на решението<input name="decision" list="paper-decision-ids" defaultValue={v.decision} required autoComplete="off" /></label>
      <datalist id="paper-decision-ids">{decisions.map((d) => <option key={d} value={d} />)}</datalist>
      <label>Причина за поправката<input name="reason" defaultValue={v.reason} required autoComplete="off" /></label>
      <label className="wide">Текст на решението<textarea name="decisionText" defaultValue={v.decisionText} rows={3} required /></label>
      <label>Дата на протокола<input type="date" name="protocolDate" defaultValue={v.protocolDate} required /></label>
      <label>Протокол (номер или описание)<input name="protocolRef" defaultValue={v.protocolRef} required autoComplete="off" /></label>
      <label>Къде се пази оригиналът<input name="archiveLocation" defaultValue={v.archiveLocation} required autoComplete="off" /></label>
      <label>Кой пази оригинала<input name="custodian" defaultValue={v.custodian} required autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Поправката е вписана. <PaperRecord decision={state.done} /></div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши поправката"}</button></div>
    </form>
  );
}

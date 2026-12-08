"use client";

import { useActionState } from "react";
import { STEP_LABEL, STEPS, dunningText, type DunningLine, type Step } from "@/lib/dunning";
import { recordDunningStep, type DunningState } from "./actions";

/**
 * A unit's dunning history and its next step, recorded (WEB-89). Works without a script — the server's action takes the
 * person back to the unit's row, or answers with the API's refusal and the form as it was. Every stage is offered, the
 * form opening on the next one: a stage may be repeated, never skipped — that is the API's to refuse. A DECISION cites
 * one of this entrance's passed decisions, chosen, never typed; every other step a stored document by its id.
 */
// Rule: PM-DEBT-009, PM-SEC-001
export default function DunningForm({ entrance, unit, designation, asOf, history, unreadHistory, next, decisions, unread, today, mintedKey }: {
  entrance: string; unit: string; designation: string; asOf: string; history: DunningLine[]; unreadHistory?: string; next: Step | null;
  decisions: { id: string; label: string }[]; unread?: string; today: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<DunningState, FormData>(recordDunningStep, {});
  const input = state.input;
  return (
    <form id="dun" action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "8px 16px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <input type="hidden" name="unit" value={unit} />
      <input type="hidden" name="asOf" value={asOf} />
      <div className="wide acct-title">Стъпки по събирането · {designation}</div>
      <div className="wide as-hint">
        Събирането върви по стъпки (PM-DEBT-009): {STEPS.map((s) => STEP_LABEL[s]).join(" → ")}. Всяка стъпка е с дата и доказателство —
        решението на ОС за „{STEP_LABEL.DECISION}“, съхранен документ за останалите. Стъпка не се прескача.
      </div>
      {unreadHistory ? <div className="wide as-refused" role="alert">{unreadHistory}</div> : (
        <ol className="wide" data-dunning-history="">
          {history.length === 0 ? <li>Няма записани стъпки.</li> : history.map((s, i) => <li key={i}>{dunningText(s)}</li>)}
        </ol>
      )}
      {unread && <div className="wide as-refused" role="alert">{unread}</div>}
      <label>Стъпка
        <select name="step" defaultValue={input?.step ?? next ?? "ART_410"}>
          {STEPS.map((s) => <option key={s} value={s}>{STEP_LABEL[s]}</option>)}
        </select>
      </label>
      <label>Дата<input type="date" name="stepDate" defaultValue={input?.stepDate ?? today} /></label>
      <label className="wide">Решение на ОС (само за „{STEP_LABEL.DECISION}“)
        <select name="decision" defaultValue={input?.decision ?? ""}>
          <option value="">— няма</option>
          {decisions.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
        </select>
      </label>
      <label className="wide">Документ — идентификатор на съхранения документ
        <input name="document" defaultValue={input?.document} placeholder="xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx" />
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши стъпката"}</button>
      </div>
    </form>
  );
}

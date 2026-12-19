"use client";

import { useActionState } from "react";
import { enterCourtAct, type CourtActState } from "./actions";

const KIND: Record<string, string> = { CHALLENGE: "оспорване (не спира изпълнението)", STAY: "спиране от съда", LIFTING: "отмяна на спирането" };

/** A court's act entered against the task (WEB-108) — works without a script; whether it pauses the clock is the API's. */
// Rule: PM-GA-024
export default function CourtActForm({ entrance, task, stays, mintedKey }: { entrance: string; task: string; stays: { id: string; label: string }[]; mintedKey: string }) {
  const [state, act, pending] = useActionState<CourtActState, FormData>(enterCourtAct, {});
  return (
    <form action={act} className="as-form" style={{ margin: "8px 0 0" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="task" value={task} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <label>Акт
        <select name="kind" defaultValue="CHALLENGE">{Object.entries(KIND).map(([k, w]) => <option key={k} value={k}>{w}</option>)}</select>
      </label>
      <label>Дата<input type="date" name="actedOn" required /></label>
      <label>Съд<input name="court" /></label>
      <label>Дело №<input name="caseNumber" /></label>
      {stays.length > 0 && (
        <label>Отменя спирането
          <select name="lifts" defaultValue=""><option value="">—</option>{stays.map((s) => <option key={s.id} value={s.id}>{s.label}</option>)}</select>
        </label>
      )}
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши съдебния акт"}</button>
      </div>
    </form>
  );
}

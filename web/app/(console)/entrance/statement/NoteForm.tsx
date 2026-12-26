"use client";

import { useActionState } from "react";
import { NOTE_KIND } from "@/lib/chargeNote";
import { issueNote, type NoteState } from "./actions";

/**
 * A credit or debit note against one statement line (WEB-129). Rule: PM-FEE-015 — an issued bill is corrected only by
 * a note, with its reason. Works without a script; a refusal comes back in the API's words with the note as typed.
 */
// Rule: PM-FEE-015
export default function NoteForm({ entrance, unit, asOf, chargeLineId, today, mintedKey }: {
  entrance: string; unit: string; asOf: string; chargeLineId: string; today: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<NoteState, FormData>(issueNote, {});
  const input = state.input;
  return (
    <details open={state.refused ? true : undefined}>
      <summary>Кредитно или дебитно известие</summary>
      <form action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "8px 0" }}>
        <input type="hidden" name="entrance" value={entrance} />
        <input type="hidden" name="unit" value={unit} />
        <input type="hidden" name="asOf" value={asOf} />
        <input type="hidden" name="chargeLineId" value={chargeLineId} />
        <input type="hidden" name="key" value={state.key ?? mintedKey} />
        <label>Вид
          <select name="kind" defaultValue={input?.kind ?? ""}>
            <option value="">— изберете</option>
            {Object.entries(NOTE_KIND).map(([code, words]) => <option key={code} value={code}>{words}</option>)}
          </select>
        </label>
        <label>Сума, €<input name="amount" defaultValue={input?.amount} placeholder="0,00" inputMode="decimal" /></label>
        <label>Дата на известието<input type="date" name="valueDate" defaultValue={input?.valueDate ?? today} /></label>
        <label className="wide">Основание<input name="reason" defaultValue={input?.reason} /></label>
        <div className="wide as-hint">Начислението не се променя — известието се записва отделно и не се редактира след това.</div>
        {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
        <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Издава се…" : "Издай известието"}</button></div>
      </form>
    </details>
  );
}

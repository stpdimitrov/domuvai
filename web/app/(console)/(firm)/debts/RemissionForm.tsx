"use client";

import { useActionState } from "react";
import { recordRemission, type RemissionState } from "./actions";

/**
 * A unit's debt remitted by the general assembly, recorded (WEB-83). Works without a script — the server's action takes
 * the person to the unit's statement, or answers with the API's refusal and the form as it was. The decision is chosen
 * from this entrance's passed ones, never typed; the API refuses one whose remission mark does not name the unit.
 */
// Rule: PM-DEBT-010, PM-SEC-001
export default function RemissionForm({ entrance, unit, designation, decisions, unread, today, mintedKey }: {
  entrance: string; unit: string; designation: string; decisions: { id: string; label: string }[]; unread?: string; today: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<RemissionState, FormData>(recordRemission, {});
  const input = state.input;
  return (
    <form id="remit" action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "8px 16px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <input type="hidden" name="unit" value={unit} />
      <div className="wide acct-title">Опрощаване на дълг · {designation}</div>
      <div className="wide as-hint">
        Опрощава се само по решение на общото събрание (PM-DEBT-010), което назовава обекта — сумата не е плащане и не се въвежда на ръка в
        задълженията. Опростеното погасява най-старото задължение първо и не може да надхвърли откритото.
      </div>
      {unread && <div className="wide as-refused" role="alert">{unread}</div>}
      <label>Сума, €<input name="amount" defaultValue={input?.amount} placeholder="0,00" inputMode="decimal" /></label>
      <label>Дата<input type="date" name="valueDate" defaultValue={input?.valueDate ?? today} /></label>
      <label className="wide">Решение на ОС
        <select name="decision" defaultValue={input?.decision ?? ""}>
          <option value="">— изберете</option>
          {decisions.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши опрощаването"}</button>
      </div>
    </form>
  );
}

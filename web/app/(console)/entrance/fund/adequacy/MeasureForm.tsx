"use client";

import { useActionState } from "react";
import { recordMeasure, type MeasureState } from "./actions";

/**
 * A remedial measure of the technical passport recorded (WEB-107) — works without a script. The code is the text a
 * passport-measure disbursement names, so what the fund pays for it is taken off its estimate. Whether the code is
 * already planned and who may record it are the API's.
 */
// Rule: PM-FUND-011, PM-SEC-001
export default function MeasureForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MeasureState, FormData>(recordMeasure, {});
  const input = state.input;
  return (
    <form action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Мярка от техническия паспорт</div>
      <div className="wide as-hint">
        Фондът се планира срещу мерките, предписани в техническия паспорт на сградата (PM-FUND-011). Кодът е същият текст, който носи разходът
        от фонда за мярката — платеното по него се приспада от прогнозната стойност. Записана мярка не се променя.
      </div>
      <label>Код<input type="text" name="code" defaultValue={input?.code} autoComplete="off" /></label>
      <label>Мярка<input type="text" name="title" defaultValue={input?.title} /></label>
      <label>Планирана година<input type="text" name="plannedYear" defaultValue={input?.plannedYear} inputMode="numeric" autoComplete="off" /></label>
      <label>Прогнозна стойност, евро<input type="text" name="cost" defaultValue={input?.cost} inputMode="decimal" autoComplete="off" /></label>
      <label>Място в техническия паспорт<input type="text" name="passportReference" defaultValue={input?.passportReference} /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши мярката"}</button>
      </div>
    </form>
  );
}

"use client";

import { useActionState } from "react";
import type { Step } from "@/lib/expulsion";
import { recordExpulsionStep, type ExpulsionState } from "./actions";

/**
 * A passed expulsion's execution (WEB-99): its three steps as the API recorded them, then the written warning's form
 * and the court filing's — the filing's disabled until the warning is on record. It works without a script: the
 * server's action answers either with the assembly's page or with the refusal in plain words, the form kept.
 */
// Rule: PM-DEBT-005
// Rule: PM-SYS-014 (the key the action sends)
export default function ExpulsionForms({ entrance, assembly, decision, steps, warningOpen, filingOpen, mintedKey }: {
  entrance: string; assembly: string; decision: string; steps: Step[]; warningOpen: boolean; filingOpen: boolean; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<ExpulsionState, FormData>(recordExpulsionStep, {});
  const v = state.values;
  const hidden = (step: string) => (
    <>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="assembly" value={assembly} />
      <input type="hidden" name="decision" value={decision} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <input type="hidden" name="step" value={step} />
    </>
  );
  const shown = (step: string) => state.refused && v?.step === step;
  return (
    <div className="co-card" style={{ marginTop: 12 }} data-expulsion="">
      <div className="acct-title">Изпълнение на решението за изключване (PM-DEBT-005)</div>
      <ol>
        {steps.map((s) => <li key={s.key} data-step={s.key}>{s.done ? "✓" : "○"} {s.title} — {s.line}</li>)}
      </ol>
      {warningOpen && (
        <form action={act} className="as-form" key={`w-${JSON.stringify(v ?? null)}`}>
          {hidden("warning")}
          <label>Връчено на<input type="date" name="givenOn" defaultValue={v?.givenOn} /></label>
          <label className="wide">Документ — идентификатор на съхранения документ
            <input name="document" defaultValue={v?.document} placeholder="xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx" />
          </label>
          {shown("warning") && <div className="wide as-refused" role="alert">{state.refused}</div>}
          <div className="wide">
            <button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Впиши предупреждението"}</button>
          </div>
        </form>
      )}
      {!steps[2].done && (
        <form action={act} className="as-form" key={`f-${JSON.stringify(v ?? null)}`}>
          {hidden("filing")}
          {filingOpen && <input type="hidden" name="warned" value="on" />}
          <fieldset disabled={!filingOpen} className="wide as-form" style={{ border: 0, padding: 0 }}>
            <label>Подадена на<input type="date" name="filedOn" defaultValue={v?.filedOn} /></label>
            <label>Съд<input name="court" defaultValue={v?.court} /></label>
            <label>Дело<input name="caseReference" defaultValue={v?.caseReference} /></label>
            {shown("filing") && <div className="wide as-refused" role="alert">{state.refused}</div>}
            <div className="wide">
              <button type="submit" className="chip active" disabled={pending || !filingOpen}>{pending ? "Записва се…" : "Впиши исковата молба"}</button>
              {!filingOpen && <span className="as-hint">Исковата молба се вписва след писменото предупреждение — то се прилага към нея.</span>}
            </div>
          </fieldset>
        </form>
      )}
    </div>
  );
}

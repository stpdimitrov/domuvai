"use client";

import { useActionState } from "react";
import { KINDS } from "@/lib/annualAccounts";
import { STREAMS } from "@/lib/tariff";
import { approveAccounts, recordBudget, type FormState } from "./actions";

const HINT = "wide as-hint";

/**
 * The year's budget recorded (WEB-76). Works without a script. Amounts in euro, one line per charge kind, every one typed;
 * the decision is its id as typed. A recorded budget is never edited here: the API keeps one per year.
 */
// Rule: PM-FEE-013, PM-SEC-001
export function BudgetForm({ entrance, year }: { entrance: string; year: number }) {
  const [state, act, pending] = useActionState<FormState, FormData>(recordBudget, {});
  const input = state.input ?? {};
  return (
    <form action={act} key={JSON.stringify(state.input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Записване на бюджета за годината</div>
      <div className={HINT}>Бюджетът се приема от общото събрание (PM-FEE-013): посочвате решението и по ред за всеки вид разход. Записан бюджет не се променя.</div>
      <label>Година<input name="year" defaultValue={input.year ?? String(year)} inputMode="numeric" /></label>
      <label>Решение на общото събрание<input name="decision" defaultValue={input.decision} placeholder="номер на решението" /></label>
      <fieldset className="wide">
        <legend>Приходи и разходи по бюджета, в евро</legend>
        {KINDS.map((kind) => (
          <div key={kind} style={{ display: "flex", flexWrap: "wrap", gap: 8, marginBottom: 6, alignItems: "center" }}>
            <span style={{ minWidth: 180 }}>{STREAMS[kind]}</span>
            <input name={`income-${kind}`} defaultValue={input[`income-${kind}`]} placeholder="приход € 0,00" inputMode="decimal" aria-label={`${STREAMS[kind]}: приход в евро`} />
            <input name={`expense-${kind}`} defaultValue={input[`expense-${kind}`]} placeholder="разход € 0,00" inputMode="decimal" aria-label={`${STREAMS[kind]}: разход в евро`} />
          </div>
        ))}
      </fieldset>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши бюджета"}</button></div>
    </form>
  );
}

/**
 * The year's accounts approved (WEB-76): the decision that approved them, cited — no toggle. Whether the year has ended
 * and whether the decision passed are the API's, shown in its words.
 */
// Rule: PM-REG-011, PM-SEC-001
export function AccountsForm({ entrance, year }: { entrance: string; year: number }) {
  const [state, act, pending] = useActionState<FormState, FormData>(approveAccounts, {});
  const input = state.input ?? {};
  return (
    <form action={act} key={JSON.stringify(state.input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Приемане на годишния отчет</div>
      <div className={HINT}>Отчетът се приема с решение на общото събрание (PM-REG-011), за изтекла година. Цифрите се замразяват такива, каквито са в книгите при приемането.</div>
      <label>Година<input name="year" defaultValue={input.year ?? String(year)} inputMode="numeric" /></label>
      <label>Решение на общото събрание<input name="decision" defaultValue={input.decision} placeholder="номер на решението" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши приемането"}</button></div>
    </form>
  );
}

"use client";

import { useActionState } from "react";
import { KIND, ROLE, ROWS, TARGET, UNIT } from "@/lib/firmContract";
import { recordAgreement, recordTier, type FirmState } from "./actions";

const FORM = { margin: "16px 24px" } as const;
const options = (labels: Record<string, string>) => Object.entries(labels).map(([value, label]) => <option key={value} value={value}>{label}</option>);

/** The firm's data role and the agreement's stored document — a refusal keeps the fields. */
// Rule: PM-SEC-006
export function AgreementForm({ entrance, mandate }: { entrance: string; mandate: string }) {
  const [state, act, pending] = useActionState<FirmState, FormData>(recordAgreement, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="mandate" value={mandate} />
      <div className="wide acct-title">Договор за личните данни</div>
      <label>Роля на фирмата<select name="role" defaultValue={v.role ?? ""}><option value="">—</option>{options(ROLE)}</select></label>
      <label>Номер на съхранения документ на договора<input type="text" name="document" defaultValue={v.document} maxLength={36} autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">{state.done}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши договора"}</button></div>
    </form>
  );
}

/** A service tier: its name, first day and services with their targets; an empty row is left out. */
// Rule: PM-PMC-012
export function TierForm({ entrance, mandate }: { entrance: string; mandate: string }) {
  const [state, act, pending] = useActionState<FirmState, FormData>(recordTier, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="mandate" value={mandate} />
      <div className="wide acct-title">Ново ниво на обслужване</div>
      <div className="wide as-hint">Сроковете са по договора с фирмата. Промяна означава ново ниво от по-късен ден. Класът може да остане празен — тогава срокът важи за всички класове.</div>
      <label>Име на нивото<input type="text" name="tier" defaultValue={v.tier} maxLength={200} required /></label>
      <label>В сила от<input type="date" name="from" defaultValue={v.from} required /></label>
      {Array.from({ length: ROWS }, (_, i) => (
        <fieldset key={i} className="wide">
          <legend>Услуга {i + 1}</legend>
          <label>Услуга<input type="text" name={`service${i}`} defaultValue={v[`service${i}`]} maxLength={200} /></label>
          <label>Вид<select name={`kind${i}`} defaultValue={v[`kind${i}`] ?? "DEFECT_REPORT"}>{options(KIND)}</select></label>
          <label>Клас (по избор)<input type="text" name={`class${i}`} defaultValue={v[`class${i}`]} autoComplete="off" /></label>
          <label>Цел<select name={`target${i}`} defaultValue={v[`target${i}`] ?? "RESPONSE"}>{options(TARGET)}</select></label>
          <label>Срок<input type="number" name={`amount${i}`} min={1} max={999999} step={1} defaultValue={v[`amount${i}`]} /></label>
          <label>Мярка<select name={`unit${i}`} defaultValue={v[`unit${i}`] ?? "HOURS"}>{options(UNIT)}</select></label>
        </fieldset>
      ))}
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">{state.done}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши нивото"}</button></div>
    </form>
  );
}

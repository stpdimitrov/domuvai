"use client";

import { useActionState } from "react";
import { assign, endAssignment, recordPowers, type StaffState } from "./actions";

const FORM = { margin: "16px 24px" } as const;

/** A staff assignment recorded from the firm's written assignment — works without a script; a refusal keeps the fields. */
// Rule: PM-PMC-007
export function AssignForm({ entrance, mandate }: { entrance: string; mandate?: string }) {
  const [state, act, pending] = useActionState<StaffState<{ assignmentId: string }>, FormData>(assign, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Назначаване на служител в този вход</div>
      <label>Номер на мандата на фирмата<input type="text" name="mandate" defaultValue={v.mandate ?? mandate} maxLength={36} required autoComplete="off" /></label>
      <label>Номер на служителя (лицето)<input type="text" name="person" defaultValue={v.person} maxLength={36} required autoComplete="off" /></label>
      <label>Първи ден<input type="date" name="from" defaultValue={v.from} required /></label>
      <label>Последен ден (по избор)<input type="date" name="lastDay" defaultValue={v.lastDay} /></label>
      <label className="wide">Писмено назначаване от фирмата<input type="text" name="ref" defaultValue={v.ref} maxLength={500} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Назначаването е вписано. Номер: <code>{state.done.assignmentId}</code>.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши назначаването"}</button></div>
    </form>
  );
}

// Rule: PM-PMC-007
export function EndAssignmentForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<StaffState<{ assignmentId: string }>, FormData>(endAssignment, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Край на назначаване</div>
      <label>Номер на назначаването<input type="text" name="assignment" defaultValue={v.assignment} maxLength={36} required autoComplete="off" /></label>
      <label>Не важи от (ден)<input type="date" name="on" defaultValue={v.on} required /></label>
      <label className="wide">Писмен акт на фирмата<input type="text" name="ref" defaultValue={v.ref} maxLength={500} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Краят е вписан.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши края"}</button></div>
    </form>
  );
}

/** A checklist of delegated powers: a change is a new list from a later day, the earlier ones stay. */
// Rule: PM-PMC-005, PM-PMC-017
export function PowersForm({ entrance, mandate }: { entrance: string; mandate?: string }) {
  const [state, act, pending] = useActionState<StaffState<{ inForceFrom: string }>, FormData>(recordPowers, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Нов списък с възложени правомощия</div>
      <div className="wide as-hint">Въведете пълния списък, който важи от избрания ден. Кое действие може да се възлага, решава системата — отказът се показва с нейните думи.</div>
      <label>Номер на мандата на фирмата<input type="text" name="mandate" defaultValue={v.mandate ?? mandate} maxLength={36} required autoComplete="off" /></label>
      <label>В сила от<input type="date" name="from" defaultValue={v.from} required /></label>
      <label className="wide">Правомощия — код на действие, по един на ред<textarea name="powers" defaultValue={v.powers} rows={4} /></label>
      <label className="wide"><input type="checkbox" name="none" defaultChecked={v.none === "on"} /> Не се възлага нищо</label>
      <label className="wide">Решение на общото събрание<input type="text" name="decision" defaultValue={v.decision} maxLength={500} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Списъкът е вписан, в сила от {state.done.inForceFrom}.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши списъка"}</button></div>
    </form>
  );
}

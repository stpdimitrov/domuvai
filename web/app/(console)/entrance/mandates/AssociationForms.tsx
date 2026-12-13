"use client";

import { useActionState } from "react";
import { contract, found, type MandateState } from "./actions";

const FORM = { margin: "16px 24px" } as const;

/**
 * The owners' association's founding agreement (WEB-100) — works without a script. Rule: PM-GOV-013 — name, seat, purpose,
 * decision-making order, and each body's composition and mandate, one a line. Rule: PM-GOV-011 — the founding owners by
 * party id (the administrator reads no book, so there is no list to pick from); whether they hold enough is the API's.
 */
// Rule: PM-GOV-011, PM-GOV-013
export function AssociationForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MandateState<{ agreementId: string; foundersPct: number }>, FormData>(found, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Споразумение за учредяване на сдружение на собствениците</div>
      <div className="wide as-hint">По подписаното споразумение (чл. 25 и чл. 28 ЗУЕС). Дали учредителите притежават нужния дял от идеалните части, решава системата.</div>
      <label>Наименование<input type="text" name="name" defaultValue={v.name} required autoComplete="off" /></label>
      <label>Седалище<input type="text" name="seat" defaultValue={v.seat} required autoComplete="off" /></label>
      <label>Ден на споразумението<input type="date" name="agreedOn" defaultValue={v.agreedOn} required /></label>
      <label className="wide">Цел<textarea name="purpose" defaultValue={v.purpose} rows={2} required /></label>
      <label className="wide">Ред за вземане на решения<textarea name="decisionOrder" defaultValue={v.decisionOrder} rows={3} required /></label>
      <label className="wide">Органи — по един на ред: име | състав | мандат<textarea name="bodies" defaultValue={v.bodies} rows={3} required placeholder="Управителен съвет | трима собственици | три години" /></label>
      <label className="wide">Учредители — номерата на лицата, разделени с интервал или запетая<textarea name="founders" defaultValue={v.founders} rows={3} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Споразумението е записано; учредителите притежават {state.done.foundersPct}% от идеалните части. Номер: <code>{state.done.agreementId}</code>. Опреснете страницата, за да го видите.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Запиши споразумението"}</button></div>
    </form>
  );
}

/**
 * A closed complex's management contract (WEB-100) — works without a script. Rule: PM-ORG-006 — the notary deed, its day
 * and the stored copy, superseding the latest record (offered here as the API listed it). Rule: PM-ORG-007 — the Registry
 * Agency's entry reference and day, both or neither.
 */
// Rule: PM-ORG-006, PM-ORG-007
export function ContractForm({ entrance, latest }: { entrance: string; latest?: string }) {
  const [state, act, pending] = useActionState<MandateState<{ id: string; registered: boolean }>, FormData>(contract, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Договор за управление на затворения комплекс</div>
      <div className="wide as-hint">Нотариално заверен договор (чл. 2 ЗУЕС). Невписан в Агенцията по вписванията, той не може да се противопостави на нови купувачи.</div>
      <label>Нотариален акт<input type="text" name="notaryDeed" defaultValue={v.notaryDeed} required autoComplete="off" /></label>
      <label>Ден на акта<input type="date" name="deedDate" defaultValue={v.deedDate} required /></label>
      <label>Номер на вписването<input type="text" name="entryReference" defaultValue={v.entryReference} autoComplete="off" /></label>
      <label>Ден на вписването<input type="date" name="entryDate" defaultValue={v.entryDate} /></label>
      <label>Номер на сканирания договор<input type="text" name="document" defaultValue={v.document} maxLength={36} required autoComplete="off" /></label>
      <label>Заменя запис<input type="text" name="supersedes" defaultValue={v.supersedes ?? latest} maxLength={36} autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Договорът е записан{state.done.registered ? "" : " — без вписване в Агенцията по вписванията"}. Номер: <code>{state.done.id}</code>. Опреснете страницата, за да го видите.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Запиши договора"}</button></div>
    </form>
  );
}

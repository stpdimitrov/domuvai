"use client";

import { useActionState } from "react";
import { bulstat, contract, found, insure, type MandateState } from "./actions";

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

/**
 * The association's BULSTAT registration (WEB-106) — works without a script. Rule: PM-REG-005 — the code, the day and the
 * registering authority's reference; whether the code is a BULSTAT is the API's. A correction supersedes the last.
 */
// Rule: PM-REG-005
export function BulstatForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MandateState<{ code: string; registeredOn: string }>, FormData>(bulstat, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">БУЛСТАТ на сдружението</div>
      <div className="wide as-hint">По удостоверението за регистрация (чл. 29 ЗУЕС). Без БУЛСТАТ сдружението не може да кандидатства за финансиране.</div>
      <label>Код по БУЛСТАТ<input type="text" name="code" defaultValue={v.code} required inputMode="numeric" autoComplete="off" /></label>
      <label>Ден на регистрацията<input type="date" name="registeredOn" defaultValue={v.registeredOn} required /></label>
      <label>Орган и номер на вписването<input type="text" name="authorityRef" defaultValue={v.authorityRef} required autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">БУЛСТАТ {state.done.code} е записан, вписан на {state.done.registeredOn}. Опреснете страницата, за да го видите.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Запиши БУЛСТАТ"}</button></div>
    </form>
  );
}

/**
 * The professional manager's liability insurance (WEB-106) — works without a script. Rule: PM-PMC-003 — on the firm's own
 * mandate, offered as the API names it; the deadlines to conclude and submit, and any gap in cover, are the API's.
 */
// Rule: PM-PMC-003
export function InsuranceForm({ entrance, mandate }: { entrance: string; mandate?: string }) {
  const [state, act, pending] = useActionState<MandateState<{ policyId: string; policyNo: string }>, FormData>(insure, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Застраховка „Професионална отговорност“ на управителя</div>
      <div className="wide as-hint">По полицата (Наредба за ЕИСЕС). Подновената полица е нов запис; поправка заменя посочения запис.</div>
      <label>Номер на мандата на управителя<input type="text" name="mandate" defaultValue={v.mandate ?? mandate} maxLength={36} required autoComplete="off" /></label>
      <label>Застраховател<input type="text" name="insurer" defaultValue={v.insurer} required autoComplete="off" /></label>
      <label>Номер на полицата<input type="text" name="policyNo" defaultValue={v.policyNo} required autoComplete="off" /></label>
      <label>Покритие от<input type="date" name="coverFrom" defaultValue={v.coverFrom} required /></label>
      <label>Покритие до<input type="date" name="coverTo" defaultValue={v.coverTo} required /></label>
      <label>Сключена на<input type="date" name="concludedOn" defaultValue={v.concludedOn} required /></label>
      <label>Представена на (по избор)<input type="date" name="submittedOn" defaultValue={v.submittedOn} /></label>
      <label>Заменя запис (по избор)<input type="text" name="supersedes" defaultValue={v.supersedes} maxLength={36} autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Полица {state.done.policyNo} е записана. Номер: <code>{state.done.policyId}</code>. Опреснете страницата, за да я видите.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Запиши полицата"}</button></div>
    </form>
  );
}

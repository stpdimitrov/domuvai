"use client";

import { useActionState } from "react";
import { FIRM } from "@/lib/mandate";
import { GROUND } from "@/lib/serviceRefusal";
import { elect, end, record, refuse, register, tie, untie, type MandateState } from "./actions";

const FORM = { margin: "16px 24px" } as const;

/**
 * A mandate recorded from its protocol (WEB-49) — works without a script. Offered whoever signs in: only the deployment's
 * administrator may (Rule: PM-SEC-001), the API's refusal is shown in its words and the fields kept. The term a mandate may
 * run (Rule: PM-GOV-004) is the API's, and so is what it succeeds, and whether another chair stands (Rule: PM-FUND-004).
 * The professional manager's mandate is offered as an office and rests on the general assembly's delegation decision
 * (Rule: PM-GOV-010, PM-PMC-004): its id is typed — the administrator reads no book, so there is no list of decisions to
 * pick from (PM-SEC-002) — and whether it is a passed decision of this entrance is the API's to say.
 * The offices are the deployment's (Rule: PM-PMC-014): where they hold no firm's office, neither is its delegation field offered.
 */
// Rule: PM-GOV-004, PM-FUND-004, PM-GOV-010, PM-PMC-004, PM-PMC-014
export function RecordForm({ entrance, offices }: { entrance: string; offices: Record<string, string> }) {
  const [state, act, pending] = useActionState<MandateState<{ mandateId: string; succeeded: string[] }>, FormData>(record, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Записване на мандат</div>
      <div className="wide as-hint">Мандатът се вписва по протокола, с който е даден. Колко дълъг може да бъде и кои мандати наследява, решава системата.</div>
      <label>Длъжност
        <select name="body" defaultValue={v.body || "CTL"}>
          {Object.entries(offices).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      <label>Номер на лицето<input type="text" name="party" defaultValue={v.party} maxLength={36} required autoComplete="off" /></label>
      <label className="check wide">
        <input type="checkbox" name="chair" defaultChecked={v.chair === "on"} /> председател на управителния съвет (отбелязва се само при член на управителния съвет)
      </label>
      {FIRM in offices && (
        <>
          <label className="wide">Решение на общото събрание за възлагане (само при професионален управител)<input type="text" name="delegation" defaultValue={v.delegation} maxLength={200} autoComplete="off" /></label>
          <div className="wide as-hint">Професионалният управител се вписва само по прието на заседание решение на общото събрание на този вход, с което му е възложено управлението. Посочете номера на решението, както го дава системата; решение по протокол на хартия не стига.</div>
        </>
      )}
      <label>От (първи ден)<input type="date" name="validFrom" defaultValue={v.validFrom} required /></label>
      <label>До (ден)<input type="date" name="validTo" defaultValue={v.validTo} required /></label>
      <label className="wide">Протокол<input type="text" name="protocolRef" defaultValue={v.protocolRef} maxLength={200} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && (
        <div className="wide" role="status">
          Мандатът е вписан. Номер: <code>{state.done.mandateId}</code>.{state.done.succeeded.length > 0 && <> Приключва мандатите: {state.done.succeeded.map((s) => <code key={s}>{s} </code>)}</>}
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши мандата"}</button></div>
    </form>
  );
}

/**
 * A management board elected as one act from its protocol (WEB-71) — works without a script. The page holds no size of a
 * board and checks none (Rule: PM-GOV-003): the API's refusal is shown in its words and the fields kept. The members are
 * typed, as on the one-member form: only the administrator records a mandate, and the administrator reads no book, so
 * there is no party read to pick from (Rule: PM-SEC-001, PM-SEC-002). One chair field: one chair at most (PM-FUND-004).
 */
// Rule: PM-GOV-003, PM-FUND-004, PM-SEC-001, PM-SEC-002
export function BoardForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MandateState<{ mandateIds: string[]; succeeded: string[] }>, FormData>(elect, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Избор на управителен съвет</div>
      <div className="wide as-hint">Целият съвет се вписва наведнъж, по протокола за избора. Колко членове може да има, решава системата. За попълване на едно място използвайте формата за един мандат.</div>
      <label className="wide">Номера на лицата, членове на съвета (по един на ред)<textarea name="members" defaultValue={v.members} rows={5} spellCheck={false} /></label>
      <label className="wide">Номер на председателя (по избор, един от членовете)<input type="text" name="chair" defaultValue={v.chair} maxLength={36} autoComplete="off" /></label>
      <label>От (първи ден)<input type="date" name="validFrom" defaultValue={v.validFrom} required /></label>
      <label>До (ден)<input type="date" name="validTo" defaultValue={v.validTo} required /></label>
      <label className="wide">Протокол<input type="text" name="protocolRef" defaultValue={v.protocolRef} maxLength={200} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && (
        <div className="wide" role="status">
          Управителният съвет е вписан. Мандати: {state.done.mandateIds.map((m) => <code key={m}>{m} </code>)}{state.done.succeeded.length > 0 && <> Приключва мандатите: {state.done.succeeded.map((s) => <code key={s}>{s} </code>)}</>}
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши управителния съвет"}</button></div>
    </form>
  );
}

/** A mandate's end (WEB-49): its id from the list above, the day, the protocol — once, and not in the future: the API's rules (Rule: PM-GOV-004). */
// Rule: PM-GOV-004
export function EndForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MandateState<{ mandateId: string; on: string }>, FormData>(end, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Край на мандат</div>
      <label>Номер на мандата<input type="text" name="mandate" defaultValue={v.mandate} maxLength={36} required autoComplete="off" /></label>
      <label>Приключил на<input type="date" name="on" defaultValue={v.on} required /></label>
      <label className="wide">Протокол или акт<input type="text" name="protocolRef" defaultValue={v.protocolRef} maxLength={200} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Мандат <code>{state.done.mandateId}</code> е приключен на {state.done.on}.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : "Запиши края"}</button></div>
    </form>
  );
}

/**
 * The professional manager's entry in the register kept in the ЕИСЕС (WEB-95) — works without a script. Rule: PM-PMC-001 —
 * it goes on the firm's own mandate, given here when the API names the one in force; whether the mandate is the firm's,
 * and what the entry must hold, are the API's (its 400 in its words). Only the administrator may (Rule: PM-SEC-001).
 */
// Rule: PM-PMC-001, PM-SEC-001
export function RegisterForm({ entrance, mandate }: { entrance: string; mandate?: string }) {
  const [state, act, pending] = useActionState<MandateState<{ entryId: string; registerNo: string; validUntil: string }>, FormData>(register, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Вписване на професионалния управител в регистъра на ЕИСЕС</div>
      <div className="wide as-hint">По удостоверението за вписване (чл. 47а ЗУЕС). Подновеното удостоверение е ново вписване — предишното не се променя.</div>
      <label>Номер на мандата на управителя<input type="text" name="mandate" defaultValue={v.mandate ?? mandate} maxLength={36} required autoComplete="off" /></label>
      <label>ЕИК на търговеца<input type="text" name="traderEik" defaultValue={v.traderEik} required inputMode="numeric" autoComplete="off" /></label>
      <label>Номер в регистъра<input type="text" name="registerNo" defaultValue={v.registerNo} required autoComplete="off" /></label>
      <label>Валидно до (ден)<input type="date" name="validUntil" defaultValue={v.validUntil} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Вписването е записано: № {state.done.registerNo}, валидно до {state.done.validUntil}. Номер: <code>{state.done.entryId}</code>.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Запиши вписването"}</button></div>
    </form>
  );
}

/**
 * A refusal to serve on the board (WEB-85) — works without a script. Rule: PM-GOV-009 — the ground is a choice of the
 * statute's two and nothing else, none chosen to begin with: declining requires one. Offered whoever signs in; only the
 * deployment's administrator may record it (Rule: PM-SEC-001), the API's refusal shown in its words and the fields kept.
 */
// Rule: PM-GOV-009, PM-SEC-001
export function RefusalForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<MandateState<{ refusalId: string; on: string }>, FormData>(refuse, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Отказ от участие в управителния съвет</div>
      <div className="wide as-hint">Отказ се вписва само на законово основание (чл. 20 ЗУЕС), по протокола, в който е отбелязан.</div>
      <label>Номер на лицето<input type="text" name="party" defaultValue={v.party} maxLength={36} required autoComplete="off" /></label>
      <label>Ден на отказа<input type="date" name="on" defaultValue={v.on} required /></label>
      <fieldset className="wide">
        <legend>Основание</legend>
        {Object.entries(GROUND).map(([value, label]) => (
          <label key={value} className="check"><input type="radio" name="reason" value={value} defaultChecked={v.reason === value} required /> {label}</label>
        ))}
      </fieldset>
      <label className="wide">Протокол<input type="text" name="protocolRef" defaultValue={v.protocolRef} maxLength={200} required /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Отказът е вписан. Номер: <code>{state.done.refusalId}</code>, ден {state.done.on}.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши отказа"}</button></div>
    </form>
  );
}

/** A login tied to a registered party (WEB-49b): the party's id (typed, #300) and the login's subject. Offered whoever signs in; the administrator-only refusal is the API's (Rule: PM-SEC-001). */
// Rule: PM-SEC-001
export function TieForm() {
  const [state, act, pending] = useActionState<MandateState<{ partyId: string; subject: string }>, FormData>(tie, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <div className="wide acct-title">Свързване на вход с лице</div>
      <div className="wide as-hint">Кой може да свързва входове и кои връзки се допускат, решава системата.</div>
      <label>Номер на лицето<input type="text" name="party" defaultValue={v.party} maxLength={36} required autoComplete="off" /></label>
      <label>Вход (субект)<input type="text" name="subject" defaultValue={v.subject} maxLength={200} required autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">Входът <code>{state.done.subject}</code> е свързан с лице <code>{state.done.partyId}</code>.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Свързва се…" : "Свържи входа"}</button></div>
    </form>
  );
}

/** A login untied (WEB-49b): its subject; the issuer only to clear what a changed issuer URL left. A login tied to none is said so (Rule: PM-SEC-001). */
// Rule: PM-SEC-001
export function UntieForm() {
  const [state, act, pending] = useActionState<MandateState<{ untied: boolean; subject: string }>, FormData>(untie, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <div className="wide acct-title">Развързване на вход</div>
      <label>Вход (субект)<input type="text" name="subject" defaultValue={v.subject} maxLength={200} required autoComplete="off" /></label>
      <label>Издател (по избор)<input type="text" name="issuer" defaultValue={v.issuer} maxLength={500} autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && (
        <div className="wide" role="status">
          {state.done.untied ? <>Входът <code>{state.done.subject}</code> е развързан.</> : <>Входът <code>{state.done.subject}</code> не е бил свързан с лице — нищо не е променено.</>}
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Развързва се…" : "Развържи входа"}</button></div>
    </form>
  );
}

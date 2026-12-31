"use client";

import { useActionState } from "react";
import { KIND, OUTCOME, stateText, undatableText } from "@/lib/declaration";
import { applyRetention, decide, file, type DecisionState, type DeclarationState, type RetentionState } from "./actions";

export type UnitChoice = { id: string; designation: string };

const FORM = { margin: "16px 24px" } as const;

/**
 * A declaration filed for the book (WEB-47) — works without a script. The unit and what it is for; no date and no
 * template: the system dates the declaration and files it on the template in force (Rule: PM-BOOK-003, PM-BOOK-004).
 * A declarant is typed only by the manager or the board, recording one handed in (Rule: PM-BOOK-005).
 */
// Rule: PM-BOOK-003, PM-BOOK-004, PM-BOOK-005
export function DeclarationForm({ entrance, units, parties }: { entrance: string; units: UnitChoice[]; parties: string }) {
  const [state, act, pending] = useActionState<DeclarationState, FormData>(file, {});
  const input = state.input;
  return (
    <form action={act} key={JSON.stringify(input ?? null)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Подаване на декларация</div>
      <div className="wide as-hint">
        Собствениците и ползвателите подават декларация за вписване в книгата при придобиване и при всяка промяна (чл. 7, ал. 3 ЗУЕС). Датата на подаване
        и образецът са на системата.
      </div>
      <label>Обект
        <select name="unit" defaultValue={input?.unit ?? ""}>
          <option value="">— изберете —</option>
          {units.map((u) => <option key={u.id} value={u.id}>{u.designation}</option>)}
        </select>
      </label>
      <label>За какво е
        <select name="kind" defaultValue={input?.kind ?? ""}>
          <option value="">— изберете —</option>
          {Object.entries(KIND).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      <label className="wide">Номер на декларанта<input type="text" name="declarant" list={parties} defaultValue={input?.declarant} /></label>
      <div className="wide as-hint">
        Празно — подавате за себе си. Управителят и управителният съвет вписват декларация, предадена им от собственик или ползвател, като посочват номера
        му; системата проверява дали той държи обекта.
      </div>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.filed && (
        <div className="wide" role="status">
          Декларацията е подадена на {state.filed.filedOn}, по образец {state.filed.templateVersion}. Номер: <code>{state.filed.id}</code>
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Подава се…" : "Подай декларацията"}</button></div>
    </form>
  );
}

/**
 * The retention run (WEB-47): one button, behind a confirmation — the anonymising cannot be taken back. The window
 * and the day are the API's (Rule: PM-BOOK-010); the figures shown are what it answered.
 */
// Rule: PM-BOOK-010
export function RetentionForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<RetentionState, FormData>(applyRetention, {});
  return (
    <form action={act} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Срок на съхранение</div>
      <div className="wide as-hint">
        Личните данни в книгата се пазят, докато има основание за това. Пускането заличава връзките на живущите с поименни лица, номерата на ветеринарните
        паспорти на животните, временно пребиваващите и контактите на бивши живущи, на които срокът е изтекъл. Срокът и денят са на системата. Могат да го пуснат управителят и управителният съвет.
      </div>
      <label className="check wide">
        <input type="checkbox" name="confirm" value="yes" required /> Разбирам, че заличаването е необратимо
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.applied && (
        <div className="wide" role="status">
          Заличаването е пуснато за {state.applied.on}: развързани са {state.applied.householdUnlinked} живущи, изчистени са {state.applied.animalPassportsCleared} паспорта, заличени са {state.applied.temporaryOccupantsAnonymised} временно
          пребиваващи и са изчистени контактите на {state.applied.contactsCleared} лица.
          <div>{undatableText(state.applied.contactsUndatable)}</div>
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Пуска се…" : "Пусни заличаването"}</button></div>
    </form>
  );
}

/**
 * A declaration a resident filed online, waiting for the answer (WEB-113): approve or reject, a reason either way. Once
 * the API has recorded the answer the form is gone and what it recorded is shown — never offered again (Rule:
 * PM-BOOK-009, PM-SEC-004). Works without a script: the button pressed is the answer.
 */
// Rule: PM-BOOK-009, PM-SEC-004
export function DecisionForm({ entrance, declaration }: { entrance: string; declaration: string }) {
  const [state, act, pending] = useActionState<DecisionState, FormData>(decide, {});
  if (state.decided) {
    return (
      <div role="status">
        Решението е записано{state.decided.decidedOn ? ` на ${state.decided.decidedOn}` : ""}: {stateText(state.decided)}.
      </div>
    );
  }
  return (
    <form action={act} key={state.reason ?? ""} style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="declaration" value={declaration} />
      <input type="text" name="reason" required placeholder="Причина" aria-label="Причина" defaultValue={state.reason} style={{ minWidth: 260 }} />
      {Object.entries(OUTCOME).map(([value, label]) => (
        <button key={value} type="submit" name="outcome" value={value} className="chip" disabled={pending}>{label}</button>
      ))}
      {state.refused && <div className="as-refused" role="alert" style={{ flexBasis: "100%" }}>{state.refused}</div>}
    </form>
  );
}

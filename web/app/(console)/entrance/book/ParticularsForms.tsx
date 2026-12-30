"use client";

import { useActionState } from "react";
import type { Schemas } from "@/lib/api/client";
import { partyLine } from "@/lib/book";
import { enterContact, enterIdentifiers, type ParticularsState } from "./actions";

const FORM = { margin: "16px 24px" } as const;

/**
 * The building's identifiers for the municipal filing (WEB-109) — works without a script. Rule: PM-REG-003 — the
 * cadastral identifier and the construction register's code; Rule: PM-REG-006 — the municipality code. A field left
 * blank keeps what stands. Shown to whoever opens the book: who may enter is the API's (Rule: PM-SEC-001), its refusal in its words.
 */
// Rule: PM-REG-003, PM-REG-006, PM-SEC-001
export function IdentifiersForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<ParticularsState, FormData>(enterIdentifiers, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Идентификатори на сградата</div>
      <div className="wide as-hint">За регистрацията в общината (чл. 47е ал. 1 ЗУЕС). Празно поле запазва вписаното досега. Кодът на общината определя срока на справката по ЗМДТ. Всяко вписване остава в историята.</div>
      <label>Кадастрален идентификатор<input type="text" name="cadastralId" defaultValue={v.cadastralId} autoComplete="off" /></label>
      <label>Код в единния строителен регистър<input type="text" name="eisCode" defaultValue={v.eisCode} autoComplete="off" /></label>
      <label>Код на общината (ЕКАТТЕ)<input type="text" name="municipalityCode" defaultValue={v.municipalityCode} placeholder="SOF46" autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">{state.done}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши идентификаторите"}</button></div>
    </form>
  );
}

/**
 * A party's contacts for the municipal filing (WEB-109) — works without a script, under the book just read. Rule:
 * PM-REG-003 — the management body's members' phone and e-mail; the party is chosen from the book, never typed. Rule:
 * PM-BOOK-011 — the contacts are typed here and shown in no list: the form keeps neither after an answer, and what is
 * said back names neither. Who may enter is the API's (Rule: PM-SEC-001).
 */
// Rule: PM-REG-003, PM-BOOK-011, PM-SEC-001
export function ContactForm({ entrance, units }: { entrance: string; units: Schemas["BookUnitEntry"][] }) {
  const [state, act, pending] = useActionState<ParticularsState, FormData>(enterContact, {});
  const v = state.values ?? {};
  const parties = [...new Map(units.flatMap((u) => u.parties.map((p) => [p.partyId, `${u.designation} · ${partyLine(p)}`] as const))).entries()];
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={FORM}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Контакти на член на управителния орган</div>
      <div className="wide as-hint">За регистрацията в общината (чл. 47е ал. 1 ЗУЕС). Телефонът и имейлът се вписват наведнъж — празно поле не остава вписано — и не се показват в никакъв списък.</div>
      <label className="wide">Лице
        <select name="party" defaultValue={v.party ?? ""}>
          <option value="">— изберете —</option>
          {parties.map(([id, label]) => <option key={id} value={id}>{label}</option>)}
        </select>
      </label>
      <label>Телефон<input type="tel" name="phone" autoComplete="off" /></label>
      <label>Имейл<input type="email" name="email" autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && <div className="wide" role="status">{state.done}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши контактите"}</button></div>
    </form>
  );
}

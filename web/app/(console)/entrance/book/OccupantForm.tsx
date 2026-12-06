"use client";

import { useActionState } from "react";
import type { Schemas } from "@/lib/api/client";
import { occupantLine } from "@/lib/temporaryOccupants";
import { occupy, type OccupantState } from "./actions";

/**
 * A unit's temporary occupant entered in the book (WEB-77) — works without a script. The units and the entries a
 * correction may name are the book's, as just read; the name and the stay's days are sent as typed, and a correction
 * names the entry it replaces (Rule: PM-BOOK-002). The new entry is seen by reading the book again.
 */
// Rule: PM-BOOK-002
export default function OccupantForm({ entrance, units }: { entrance: string; units: Schemas["BookUnitEntry"][] }) {
  const [state, act, pending] = useActionState<OccupantState, FormData>(occupy, {});
  const input = state.input;
  return (
    <form action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Вписване на временен обитател</div>
      <div className="wide as-hint">
        Име и дните на престоя — без ЕГН и без адрес. Вписването не се променя: поправката е ново вписване, което посочва поправяното.
      </div>
      <label>Обект
        <select name="unit" defaultValue={input?.unit ?? ""}>
          <option value="">— изберете —</option>
          {units.map((u) => <option key={u.unitId} value={u.unitId}>{u.designation}</option>)}
        </select>
      </label>
      <label className="wide">Име<input type="text" name="displayName" defaultValue={input?.displayName} autoComplete="off" /></label>
      <label>От дата<input type="date" name="from" defaultValue={input?.from} /></label>
      <label>До дата<input type="date" name="to" defaultValue={input?.to} /></label>
      <label className="wide">Поправя вписване
        <select name="corrects" defaultValue={input?.corrects ?? ""}>
          <option value="">— ново вписване —</option>
          {units.flatMap((u) => u.temporaryOccupants.map((o) => (
            <option key={o.entryId} value={o.entryId}>{u.designation} · {occupantLine(o)}</option>
          )))}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.entered && <div className="wide" role="status">Вписано е под номер <code>{state.entered}</code>. Прочетете книгата отново, за да го видите в нея.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши временния обитател"}</button></div>
    </form>
  );
}

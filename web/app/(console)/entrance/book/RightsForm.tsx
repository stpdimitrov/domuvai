"use client";

import { useActionState } from "react";
import type { Schemas } from "@/lib/api/client";
import { partyLine } from "@/lib/book";
import { rightsLine } from "@/lib/ownerUserRights";
import { agree, type RightsState } from "./actions";

/**
 * Agreed owner–user rights entered in the book (WEB-79) — works without a script. The units, the parties and the
 * entries a correction may name are the book's, as just read; the day and the terms are sent as typed, and a
 * correction names the entry it replaces (Rule: PM-BOOK-002). The new entry is seen by reading the book again.
 */
// Rule: PM-BOOK-002
export default function RightsForm({ entrance, units }: { entrance: string; units: Schemas["BookUnitEntry"][] }) {
  const [state, act, pending] = useActionState<RightsState, FormData>(agree, {});
  const input = state.input;
  const parties = units.flatMap((u) => u.parties.map((p) => ({ key: `${u.unitId}:${p.partyId}`, partyId: p.partyId, label: `${u.designation} · ${partyLine(p)}` })));
  return (
    <form action={act} key={JSON.stringify(input ?? null)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Вписване на права между собственик и ползвател</div>
      <div className="wide as-hint">
        Денят на съгласието, двете страни и договореното с кратък текст — по показаното споразумение. Вписването не се променя: поправката е ново вписване, което посочва поправяното.
      </div>
      <label>Обект
        <select name="unit" defaultValue={input?.unit ?? ""}>
          <option value="">— изберете —</option>
          {units.map((u) => <option key={u.unitId} value={u.unitId}>{u.designation}</option>)}
        </select>
      </label>
      <label>Договорено на<input type="date" name="agreedOn" defaultValue={input?.agreedOn} /></label>
      {(["owner", "user"] as const).map((side) => (
        <label key={side} className="wide">{side === "owner" ? "Собственик" : "Ползвател"}
          <select name={side} defaultValue={input?.[side] ?? ""}>
            <option value="">— изберете —</option>
            {parties.map((p) => <option key={p.key} value={p.partyId}>{p.label}</option>)}
          </select>
        </label>
      ))}
      <label className="wide">Договорени права<textarea name="terms" defaultValue={input?.terms} rows={3} /></label>
      <label className="wide">Документ (по избор)<input type="text" name="documentRef" defaultValue={input?.documentRef} autoComplete="off" /></label>
      <label className="wide">Поправя вписване
        <select name="corrects" defaultValue={input?.corrects ?? ""}>
          <option value="">— ново вписване —</option>
          {units.flatMap((u) => u.ownerUserRights.map((r) => (
            <option key={r.entryId} value={r.entryId}>{u.designation} · {rightsLine(r)}</option>
          )))}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.entered && <div className="wide" role="status">Вписано е под номер <code>{state.entered}</code>. Прочетете книгата отново, за да го видите в нея.</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши правата"}</button></div>
    </form>
  );
}

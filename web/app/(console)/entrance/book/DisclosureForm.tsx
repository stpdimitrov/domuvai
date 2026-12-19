"use client";

import { useActionState } from "react";
import { disclosureLine } from "@/lib/bookRecords";
import { disclose, type DisclosureState } from "./actions";

/**
 * A lawful request of the Ministry of Interior answered from the book (WEB-108) — works without a script. Every field
 * of the request is recorded with the disclosure; who may disclose is the API's (PM-SEC-003), its refusal in its words.
 */
// Rule: PM-SEC-003
export default function DisclosureForm({ entrance }: { entrance: string }) {
  const [state, act, pending] = useActionState<DisclosureState, FormData>(disclose, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form" style={{ margin: "16px 24px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <div className="wide acct-title">Предоставяне на данни на МВР</div>
      <div className="wide as-hint">Само по писмено искане с правно основание. Искането, служителят и основанието се вписват завинаги заедно с предоставеното извлечение.</div>
      <label>Орган<input name="requestingBody" defaultValue={v.requestingBody} required autoComplete="off" /></label>
      <label>Служител<input name="officerName" defaultValue={v.officerName} required autoComplete="off" /></label>
      <label>Длъжност<input name="officerPosition" defaultValue={v.officerPosition} required autoComplete="off" /></label>
      <label>Правно основание<input name="legalBasis" defaultValue={v.legalBasis} required autoComplete="off" /></label>
      <label>Номер на искането<input name="requestReference" defaultValue={v.requestReference} required autoComplete="off" /></label>
      <label>Дата на искането<input type="date" name="requestDate" defaultValue={v.requestDate} required /></label>
      <label className="check"><input type="checkbox" name="allUnits" /> Всички обекти</label>
      <label>Или обекти (идентификатори, със запетая)<input name="unitIds" defaultValue={v.unitIds} autoComplete="off" /></label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      {state.done && (
        <div className="wide" role="status">
          Вписано: {disclosureLine(state.done.disclosure)} · извлечение към {state.done.extract.asOf}: {state.done.extract.units.length} обект(а)
          <pre style={{ whiteSpace: "pre-wrap", font: "400 11.5px/1.5 'IBM Plex Mono', monospace" }}>{JSON.stringify(state.done.extract.units, null, 1)}</pre>
        </div>
      )}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши и предостави"}</button></div>
    </form>
  );
}

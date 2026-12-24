"use client";

import { useActionState } from "react";
import { addAgendaItem, type AgendaState } from "./actions";
import { TYPES } from "@/lib/itemTypes";

/**
 * The form for one agenda item (PM-GA-006, PM-VOTE-004). It works without a script: the server's action answers
 * either with the assembly's page, the item on its agenda, or with the api's refusal and the fields as they were filled.
 */
// Rule: PM-VOTE-006 (the respondent an expulsion names)
// Rule: PM-VOTE-008 (a works item marked necessary and urgent)
export default function AgendaForm({ entrance, assembly, parties }: { entrance: string; assembly: string; parties: string }) {
  const [state, act, pending] = useActionState<AgendaState, FormData>(addAgendaItem, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(v)} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="assembly" value={assembly} />
      <label className="wide">
        Точка
        <input type="text" name="text" defaultValue={v.text} required maxLength={2000} />
      </label>
      <label className="wide">
        Вид
        <select name="itemType" defaultValue={v.itemType || "GENERAL"}>
          {TYPES.map((t) => <option key={t.value} value={t.value}>{t.label}</option>)}
        </select>
      </label>
      <label className="wide">   {/* Rule: PM-VOTE-006 — only an expulsion names one; the picker beside the form fills it */}
        Лице, което се изключва (само при изключване)
        <input type="text" name="respondent" list={parties} defaultValue={v.respondent} autoComplete="off" placeholder="идентификатор от книгата" />
      </label>
      <label className="wide">   {/* Rule: PM-VOTE-008 — only a major repair or renewal takes one; the GA may not then refuse it */}
        Необходим и неотложен разход — защо (само при основен ремонт или основно обновяване)
        <input type="text" name="necessaryReason" defaultValue={v.necessaryReason} maxLength={2000} placeholder="напр. течащ покрив над общото стълбище" />
      </label>
      <label className="check wide">   {/* Rule: PM-GA-017 — the drafter tags the item; the platform keeps no statutory list */}
        <input type="checkbox" name="absenteeEligible" defaultChecked={v.absenteeEligible === "on"} /> Допуска неприсъствено гласуване след заседанието, ако събранието реши да се проведе
      </label>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Добавя се…" : "Добави точка"}</button>
        <span className="as-hint">Мнозинството за точката, правото да я добавите и дали дневният ред е още отворен ги преценява системата по закона.</span>
      </div>
    </form>
  );
}

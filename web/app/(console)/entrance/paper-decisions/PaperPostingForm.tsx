"use client";

import { useActionState } from "react";
import { postedFacts, type Posted } from "@/lib/protocol";
import { postPaper, type PaperPostingState } from "./actions";

/**
 * The posting of a paper decision's protocol (WEB-92): the day, the visible and publicly accessible place of the notice
 * that the minutes were drawn up, and the last day to seek annulment — all as the API answers them. Works without a
 * script. [read]: the posting the page read — shown, no form. [open]: the API answered that none is entered. A refusal
 * stays on screen whichever the next read says.
 */
// Rule: PM-GA-020, PM-SYS-014 (the key the action sends)
export default function PaperPostingForm({ entrance, decision, mintedKey, read, open }: { entrance: string; decision: string; mintedKey: string; read?: Posted; open: boolean }) {
  const [state, act, pending] = useActionState<PaperPostingState, FormData>(postPaper, {});
  const v = state.values ?? {};
  const posted = read ?? state.posted;
  if (posted) {
    return (
      <>
        {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
        <div className="as-facts" role="status">
          {postedFacts(posted).map(([name, value]) => <div key={name}><span className="k">{name}</span>{value}</div>)}
        </div>
      </>
    );
  }
  if (!open && !state.refused) return null;
  return (
    <form action={act} key={JSON.stringify(state)} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="decision" value={decision} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <label>
        Протоколът е обявен на
        <input type="date" name="postedOn" defaultValue={v.postedOn} required />
      </label>
      <label>
        Съобщението за изготвения протокол е поставено на (видно и общодостъпно място)
        <input type="text" name="place" defaultValue={v.place} required />
      </label>
      <label className="check wide">
        <input type="checkbox" name="final" required /> Вписвам деня и мястото на обявяване — вписват се веднъж и от деня тече срокът за обжалване
      </label>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши обявяването"}</button>
        <span className="as-hint">Дали денят е между протокола и днес и кой може да го впише — преценява системата.</span>
      </div>
    </form>
  );
}

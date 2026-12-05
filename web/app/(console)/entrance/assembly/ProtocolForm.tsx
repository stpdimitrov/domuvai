"use client";

import { useActionState } from "react";
import { postedFacts, type Posted } from "@/lib/protocol";
import { postProtocol, type ProtocolState } from "./actions";

/**
 * Entering the day the assembly's protocol was posted, and the visible, publicly accessible place of the notice
 * (PM-GA-020): the time to seek annulment of its decisions runs from it (PM-GA-023), and it is entered once, so the
 * person confirms it first. It works without a script: the server's action answers either with the posting as the api
 * entered it — day, place and the last day to seek annulment — or with the api's refusal and the fields as filled.
 * [read]: the posting as the page read it from the api — shown, with no form. [open]: the api answered that the protocol
 * is not posted yet. A refusal or an unclear outcome stays on screen whichever the next read says.
 */
// Rule: PM-GA-020
// Rule: PM-GA-023
// Rule: PM-SYS-014 (the key the action sends)
export default function ProtocolForm({ entrance, assembly, mintedKey, read, open }: { entrance: string; assembly: string; mintedKey: string; read?: Posted; open: boolean }) {
  const [state, act, pending] = useActionState<ProtocolState, FormData>(postProtocol, {});
  const v = state.values ?? {};
  const posted = read ?? state.posted;
  if (posted) {
    return (
      <>
        {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
        <div className="co-card as-facts" style={{ marginTop: 12 }} role="status">
          {postedFacts(posted).map(([name, value]) => <div key={name}><span className="k">{name}</span>{value}</div>)}
        </div>
      </>
    );
  }
  if (!open && !state.refused) return null;
  return (
    <div className="co-card" style={{ marginTop: 12 }}>
      <form action={act} key={JSON.stringify(state)} className="as-form">
        <input type="hidden" name="entrance" value={entrance} />
        <input type="hidden" name="assembly" value={assembly} />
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
          <span className="as-hint">Дали денят е между заседанието и днес и кой може да го впише — преценява системата. Без него решенията остават предварителни.</span>
        </div>
      </form>
    </div>
  );
}

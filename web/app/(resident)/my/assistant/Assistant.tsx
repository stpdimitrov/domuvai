"use client";

import { useActionState, useEffect, useRef, useState } from "react";
import { ENTRY_NOTICE, firstContact, type Asked, type Handed } from "@/lib/myAssistant";
import { askAssistant, askManager } from "./actions";

/**
 * Rule: PM-AI-011 — a notice on opening the screen, once per browser session, the question, the answer as returned,
 * the server's disclosure under it, and the control that hands it to the manager, on the screen at all times.
 * TODO(legal): PM-AI-011 — the form the disclosure must take is unconfirmed; the wording is the API's once it answers.
 */
export function Assistant({ entranceId }: { entranceId: string }) {
  const [state, ask, asking] = useActionState<Asked, FormData>(askAssistant, {});
  const [hand, handOff, handing] = useActionState<Handed, FormData>(askManager, {});
  const [first, setFirst] = useState(true);   // rendered by the server: shown without a script too
  const looked = useRef(false);
  const notice = state.disclosure?.text;
  const interaction = state.disclosure?.escalation.interactionId;
  const shown = hand.interactionId && (!interaction || hand.interactionId === interaction) ? hand : undefined;

  useEffect(() => {
    if (looked.current) return;   // once: a second run would find its own flag and hide the notice
    looked.current = true;
    try { setFirst(firstContact(sessionStorage)); } catch { /* storage blocked: every visit is a first */ }
  }, []);

  return (
    <>
      {first && <p className="said first-contact" role="note">{notice ?? ENTRY_NOTICE}</p>}
      <form action={ask}>
        <input type="hidden" name="entrance" value={entranceId} />
        <label className="field">Вашият въпрос
          <textarea name="question" rows={4} required maxLength={2000} key={state.question} defaultValue={state.question} />
        </label>
        <button type="submit" disabled={asking}>{asking ? "Пита се…" : "Попитай"}</button>
      </form>

      {state.refused && <p className="said" role="alert">{state.refused}</p>}
      {state.answer && (
        <section className="period">
          <p className="said rules-text">{state.answer.text}</p>
          {state.answer.grounded && state.answer.ruleIds.length > 0 && <p>Правила: {state.answer.ruleIds.join(", ")}</p>}
          {state.answer.grounded && state.answer.sourceIds.length > 0 && <p>Записи, на които се основава: {state.answer.sourceIds.join(", ")}</p>}
        </section>
      )}
      {notice && <p><small>{notice}</small></p>}

      <form action={handOff}>
        <input type="hidden" name="entrance" value={entranceId} />
        <input type="hidden" name="interaction" value={interaction ?? ""} />
        <button type="submit" disabled={!interaction || handing}>Попитай управителя</button>
      </form>
      {!interaction && !shown && <p><small>Управителят получава зададен въпрос: първо попитайте.</small></p>}
      {shown && <p className="said" role="status">{shown.said ?? shown.refused}</p>}
    </>
  );
}

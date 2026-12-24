"use client";

import { useActionState } from "react";
import { closeItem, type CloseState } from "./actions";
import SpendingFields from "@/app/(console)/SpendingFields";
import RemissionFields, { type BookUnit } from "@/app/(console)/RemissionFields";

/**
 * Closing one item of the agenda (PM-VOTE-014, PM-VOTE-016): the api tallies its votes and stores the decision; after
 * it no vote on the item is taken, so the person confirms it first. It works without a script: the server's action
 * answers either with the assembly's page, the decision as the api stored it, or with the api's refusal.
 */
// Rule: PM-VOTE-014
// Rule: PM-VOTE-016
// Rule: PM-SYS-014 (the key the action sends)
// Rule: PM-FUND-006 (the spending mark the decision may carry)
// Rule: PM-DEBT-010 (the remission mark: the units it remits, picked from the book)
// Rule: PM-GA-017 (on an item tagged for absentee ballots: whether the sitting decided to hold them, asked, never assumed)
export default function CloseForm({ entrance, assembly, item, mintedKey, eligible, units, unread }: {
  entrance: string; assembly: string; item: string; mintedKey: string; eligible: boolean; units: BookUnit[] | null; unread?: string;
}) {
  const [state, act, pending] = useActionState<CloseState, FormData>(closeItem, {});
  return (
    <form action={act} key={JSON.stringify(state.values ?? {})} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="assembly" value={assembly} />
      <input type="hidden" name="item" value={item} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <SpendingFields values={state.values} />
      <RemissionFields units={units} unread={unread} values={state.values} />
      {eligible && (   // Rule: PM-GA-017 — neither answer is filled in: the person says which the minutes record
        <fieldset className="wide">
          <legend>Реши ли общото събрание по точката да се проведе неприсъствено гласуване и записано ли е в протокола?</legend>
          {[["yes", "Да — решено е и е записано в протокола"], ["no", "Не — без неприсъствено гласуване"]].map(([value, label]) => (
            <label key={value} className="check">
              <input type="radio" name="absenteeHeld" value={value} defaultChecked={state.values?.absenteeHeld === value} required /> {label}
            </label>
          ))}
        </fieldset>
      )}
      <label className="check wide">
        <input type="checkbox" name="final" required /> Приключвам точката — гласовете се преброяват и по нея повече не се гласува
      </label>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Приключва се…" : "Приключи точката"}</button>
        <span className="as-hint">
          Кой може да приключи точката, дали заседанието е открито днес и с какво мнозинство се решава — преценява системата.
        </span>
      </div>
    </form>
  );
}

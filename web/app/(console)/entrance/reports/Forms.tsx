"use client";

import { useActionState } from "react";
import { issueReport, postReport, type ReportState } from "./actions";

/** An ended month's report issued (WEB-94). Works without a script; the month is the API's key — one report per month. */
// Rule: PM-REG-009, PM-SEC-001
export function IssueForm({ entrance, month }: { entrance: string; month: string }) {
  const [state, act, pending] = useActionState<ReportState, FormData>(issueReport, {});
  return (
    <form id={`issue-${month}`} action={act} style={{ display: "inline" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="month" value={month} />
      <button type="submit" className="chip active" disabled={pending}>{pending ? "Издава се…" : "Издай отчета"}</button>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
    </form>
  );
}

/** An issued report's posting at a visible, public place recorded (WEB-94): the place named, the day it went up. */
// Rule: PM-REG-009, PM-SEC-001
export function PostingForm({ entrance, month, today }: { entrance: string; month: string; today: string }) {
  const [state, act, pending] = useActionState<ReportState, FormData>(postReport, {});
  return (
    <form id={`post-${month}`} action={act} key={JSON.stringify(state.input ?? null)} style={{ display: "flex", flexWrap: "wrap", gap: 6, alignItems: "center" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="month" value={month} />
      <input name="place" defaultValue={state.input?.place} placeholder="място, напр. таблото във входа" aria-label="Място на обявяване" />
      <input type="date" name="postedOn" defaultValue={state.input?.postedOn ?? today} aria-label="Ден на обявяване" />
      <button type="submit" className="chip" disabled={pending}>{pending ? "Записва се…" : "Обявен"}</button>
      {state.refused && <div className="as-refused" role="alert" style={{ flexBasis: "100%" }}>{state.refused}</div>}
    </form>
  );
}

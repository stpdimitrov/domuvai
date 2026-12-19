"use client";

import { useActionState } from "react";
import { SIDE } from "@/lib/handoverSigning";
import { signSide, type SignState } from "./signing";

/** One side signs the statement's basis hash (WEB-107) — works without a script; the API decides who may. */
// Rule: PM-FUND-010, PM-SEC-001
export default function SignForm({ entrance, statement }: { entrance: string; statement: string }) {
  const [state, act, pending] = useActionState<SignState, FormData>(signSide, {});
  return (
    <form action={act} className="as-form" style={{ margin: "8px 0 0" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="statement" value={statement} />
      <label>Подписвам като
        <select name="side" defaultValue="OUTGOING">
          {Object.entries(SIDE).map(([code, w]) => <option key={code} value={code}>{w}</option>)}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Подписва се…" : "Подпиши хеша на отчета"}</button>
      </div>
    </form>
  );
}

"use client";

import { useActionState } from "react";
import { issuePacket, type PacketState } from "../actions";

/**
 * A new чл. 410 packet for one debtor alone, under the same decision (WEB-163). Rule: PM-DEBT-012 — the claim against
 * that person is the API's to work out; a refusal is shown in its words. The key is the form's, as in `PacketForm`.
 */
// Rule: PM-DEBT-004, PM-DEBT-012
export default function DebtorOnlyForm({ entrance, unit, decision, debtor, name, mintedKey }: {
  entrance: string; unit: string; decision: string; debtor: string; name: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<PacketState, FormData>(issuePacket, {});
  return (
    <form action={act} data-debtor-only={debtor} style={{ marginTop: 6 }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="unit" value={unit} />
      <input type="hidden" name="decision" value={decision} />
      <input type="hidden" name="debtor" value={debtor} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <button type="submit" className="chip" disabled={pending}>{pending ? "Издава се…" : `Издай само за ${name}`}</button>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
    </form>
  );
}

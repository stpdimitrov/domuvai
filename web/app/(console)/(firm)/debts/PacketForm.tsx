"use client";

import Link from "next/link";
import { useActionState } from "react";
import { issuePacket, type PacketState } from "./actions";

/**
 * A unit's чл. 410 ал. 1 т. 1 ГПК packets, and a new one issued under a passed decision (WEB-91). Works without a
 * script — the server's action takes the person to the packet as issued, or answers with the API's refusal (a decision
 * with no announcement act, nothing claimed) and the decision kept. The decision is chosen, never typed; each line
 * opens the packet, ready to print.
 */
// Rule: PM-DEBT-003, PM-DEBT-004, PM-SEC-001
export default function PacketForm({ entrance, unit, designation, issued, unreadPackets, decisions, unread, mintedKey }: {
  entrance: string; unit: string; designation: string; issued: { id: string; line: string }[]; unreadPackets?: string;
  decisions: { id: string; label: string }[]; unread?: string; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<PacketState, FormData>(issuePacket, {});
  return (
    <form id="pkt" action={act} key={state.decision ?? ""} className="as-form" style={{ margin: "8px 16px" }}>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="unit" value={unit} />
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <div className="wide acct-title">Заявление по чл. 410 ГПК · {designation}</div>
      <div className="wide as-hint">
        Пакет за заповед за изпълнение по чл. 410 ал. 1 т. 1 ГПК (чл. 38 ал. 2 ЗУЕС, PM-DEBT-003): решението на ОС с преброяването, актът
        за обявяването му, длъжниците и поименната претенция (PM-DEBT-004) — замразени при издаването. Без акт за обявяване пакет не се издава.
      </div>
      {unreadPackets ? <div className="wide as-refused" role="alert">{unreadPackets}</div> : (
        <ol className="wide" data-packets="">
          {issued.length === 0 ? <li>Няма издадени пакети.</li> : issued.map((p) => (
            <li key={p.id}><Link href={`/debts/packet?entrance=${entrance}&unit=${unit}&id=${p.id}`}>{p.line}</Link></li>
          ))}
        </ol>
      )}
      {unread && <div className="wide as-refused" role="alert">{unread}</div>}
      <label className="wide">Решение на ОС, което не е изпълнено
        <select name="decision" defaultValue={state.decision ?? decisions[0]?.id ?? ""}>
          {decisions.length === 0 && <option value="">— няма приети решения</option>}
          {decisions.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
        </select>
      </label>
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Издава се…" : "Издай пакета"}</button>
      </div>
    </form>
  );
}

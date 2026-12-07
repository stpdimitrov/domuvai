/**
 * A remission as the person typed it, made the API's body, and a recorded one shown (WEB-83). Pure: no import but
 * `minorOf`, so it is tested on Node's own runner. It reads euros to minor units and sends the decision cited as
 * chosen; whether the decision remits this unit's debt, its ceiling, and how much is still open are all the API's.
 */
import { minorOf } from "./money.ts";

export type RemissionInput = { unit: string; amount: string; decision: string; valueDate: string };
export type RemissionBody = { unitId: string; amountMinor: number; decisionId: string; valueDate: string };
export type RemissionLine = { valueDate: string; decisionId: string; amountMinor: number };

/**
 * Rule: PM-DEBT-010 — the GA MAY resolve to remit: a remission is recorded only against the decision it cites, never
 * as a hand edit of what is owed; with no decision chosen nothing is sent. Rule: PM-FEE-016 — euros as typed are
 * integer minor units, no float. A zero is sent as typed: a non-positive amount is the API's 400.
 */
// Rule: PM-DEBT-010, PM-FEE-016
export function remissionOf(input: RemissionInput): RemissionBody | { refused: string } {
  const amountMinor = minorOf(input.amount);
  if (!input.unit) return { refused: "Изберете обекта, чийто дълг се опрощава." };
  if (amountMinor == null) return { refused: `„${input.amount}“ не е сума в евро — например 120 или 120,50.` };
  if (!input.decision.trim()) return { refused: "Посочете решението на общото събрание, с което дългът се опрощава (PM-DEBT-010)." };
  if (!input.valueDate) return { refused: "Посочете датата на опрощаването." };
  return { unitId: input.unit, amountMinor, decisionId: input.decision.trim(), valueDate: input.valueDate };
}

/**
 * Rule: PM-DEBT-010 — a remission is said as one, „опростено“, with the decision it cites — never as a payment, and
 * the web adds it to nothing: the balance and what is owed are the API's.
 */
// Rule: PM-DEBT-010
export const remissionText = (r: RemissionLine, money: (minor: number) => string) =>
  `${r.valueDate.split("-").reverse().join(".")} · опростено ${money(r.amountMinor)} · по решение ${r.decisionId}`;

/**
 * A resident starts a test payment for their unit, from Моята сметка (WEB-174). Pure: no import but the pure helpers, so
 * it is tested on Node's own runner. The rail is the sandbox only (ADR-007: no live provider before counsel answers), and
 * the page says so. The destination is the API's alone — the entrance's special fund account (PM-FUND-004): the web never
 * asks for it and shows only the last four characters the API names. The answer rides back to the page in a short-lived
 * cookie (no client script, PM-SYS-015), never in the address.
 */
import { eur, minorOf } from "./money.ts";

/** The cookie the answer rides back in: scoped to the statement pages, httpOnly, and gone within the minute. */
export const PAYMENT_COOKIE = "domuvai-my-payment";
export const PAYMENT_SECONDS = 60;

export const SANDBOX = "Тестово плащане (sandbox): не се превеждат истински пари и задължението ви не се променя.";
export const BAD_AMOUNT = "Въведете сума в евро, по-голяма от нула, с най-много два знака след запетаята — например 12,50.";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Rule: PM-FEE-016 — euros as typed to whole cents, the digits joined and never a float; zero and below are refused. */
// Rule: PM-FEE-016
export const centsOf = (typed: string): number | null => {
  const minor = minorOf(typed);
  return minor !== null && minor > 0 ? minor : null;
};

export type Initiated = { intentId: string; amountMinor: number; destinationIbanLast4: string };
/** What the page is told. `key` and `amount` come back only when nobody knows whether the intent was recorded. */
export type PaymentAnswer = { unit: string; initiated?: Initiated; refused?: string; key?: string; amount?: string };

/**
 * The key the form is rendered with: a fresh one, unless the last send got no clear answer — then the same one again, so
 * that sending once more returns the intent already recorded and initiates nothing twice.
 */
export const formKey = (answer: PaymentAnswer | null, fresh: () => string): string => answer?.key ?? fresh();

/** No answer, or a server failure: the intent may be recorded. A 4xx is a refusal that stored nothing. */
export const outcomeUnknown = (status: number | null): boolean => status === null || status >= 500;

/** Rule: PM-FUND-004 — the intent as recorded: the amount, the destination's last four characters and its number. */
// Rule: PM-FUND-004, PM-FEE-016
export const initiatedText = (i: Initiated): string =>
  `Тестовото плащане от ${eur(i.amountMinor)} е заявено към сметката на фонда, завършваща на ${i.destinationIbanLast4}. Номер: ${i.intentId}.`;

export const encodePayment = (a: PaymentAnswer): string => encodeURIComponent(JSON.stringify(a));

/** The answer read back for [unit]: an answer for another unit, or one this page did not write, is no answer. */
export function decodePayment(raw: string | undefined, unit: string): PaymentAnswer | null {
  if (!raw) return null;
  let a: unknown;
  try { a = JSON.parse(decodeURIComponent(raw)); } catch { return null; }
  if (typeof a !== "object" || a === null || (a as PaymentAnswer).unit !== unit) return null;
  const { initiated: i, refused, key, amount } = a as PaymentAnswer;
  if (i && typeof i === "object" && UUID.test(String(i.intentId)) && Number.isSafeInteger(i.amountMinor) && i.amountMinor > 0 && /^[0-9A-Z]{4}$/i.test(String(i.destinationIbanLast4))) {
    return { unit, initiated: { intentId: i.intentId, amountMinor: i.amountMinor, destinationIbanLast4: i.destinationIbanLast4 } };
  }
  if (typeof refused !== "string" || !refused.trim()) return null;
  return UUID.test(String(key)) && typeof amount === "string" && centsOf(amount) !== null
    ? { unit, refused: refused.trim(), key, amount } : { unit, refused: refused.trim() };
}

/**
 * A unit's statutory default interest as the API computes it (WEB-107). Pure: no import but `eur` and `refusal`, so it
 * is tested on Node's own runner. The rate is the law module's dated configuration, never the web's: while it holds
 * no confirmed value the API answers 409 naming PM-DEBT-006, and the page says the rate awaits counsel and shows no
 * figure — never a zero.
 */
import { eur } from "./money.ts";
import { refused, unanswered } from "./refusal.ts";

type Segment = { from: string; through: string; baseMinor: number; interestMinor: number };
type ChargeInterest = { debtDate: string; dueOn: string; unpaidMinor: number; interestMinor: number; segments: Segment[] };
export type UnitInterest = { on: string; totalMinor: number; charges: ChargeInterest[]; basisHash: string; lawVersion: string; engineVersion: string };
type Answer = { data?: UnitInterest; error?: unknown; response: { status: number } };

/** What the page says while the law holds no confirmed rate. */
export const AWAITING = "Законната лихва за забава не се изчислява: размерът ѝ още чака потвърждение от юрист и не е въведен в системата (PM-DEBT-006). Няма показана сума — нула не стои вместо липсващ размер.";

const day = (iso: string) => iso.slice(0, 10).split("-").reverse().join(".");

/**
 * Rule: PM-DEBT-006 — the API's answer read: its figures; or, on its 409 naming PM-DEBT-006, that the rate awaits
 * counsel, with no figure; or any other refusal in its words.
 */
// Rule: PM-DEBT-006
export function interestOf(answer: Answer | null): { kind: "figures"; interest: UnitInterest } | { kind: "awaiting" } | { kind: "refused"; message: string } {
  if (answer?.data) return { kind: "figures", interest: answer.data };
  const by = answer ? refused(answer) : null;
  if (by?.status === 409 && by.message.includes("PM-DEBT-006")) return { kind: "awaiting" };
  return { kind: "refused", message: unanswered(by, "лихвата за забава") };
}

/**
 * Rule: PM-DEBT-006 — each charge from the day after it fell due, one line per base it bore interest on: a partial
 * payment lowers the base from its value date, so the segments are shown as the API cut them.
 */
// Rule: PM-DEBT-006
export const chargeLines = (c: ChargeInterest): string[] => [
  `Начисление ${day(c.debtDate)} · падеж ${day(c.dueOn)} · неплатено ${eur(c.unpaidMinor)} · лихва ${eur(c.interestMinor)}`,
  ...c.segments.map((s) => `${day(s.from)} – ${day(s.through)}: върху ${eur(s.baseMinor)} → ${eur(s.interestMinor)}`),
];

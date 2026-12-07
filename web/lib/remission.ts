/**
 * A remission as the person typed it, made the API's body, and a recorded one shown (WEB-83). Pure: no import but
 * `minorOf`, so it is tested on Node's own runner. It reads euros to minor units and sends the decision cited as
 * chosen; whether the decision remits this unit's debt, its ceiling, and how much is still open are all the API's.
 */
import { eur, minorOf } from "./money.ts";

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

/** The remission mark a decision may carry (WEB-86), as the API names it: the units whose debt it remits, a ceiling each only where one was voted. */
export type RemissionMark = { units: { unitId: string; ceilingMinor?: number }[] };
/** One row of the form's mark: a unit picked from the book (or, where the book cannot be read, its id typed) and a ceiling in euros. */
export type RemitRow = { unit: string; ceiling: string };
/** The rows offered for typed unit ids where the book's units cannot be read — a form's layout, no legal number. */
export const TYPED_ROWS = 3;

const UNIT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The form's rows, as its fields name them (`remitUnit.<n>`, `remitCeiling.<n>`), `remitRows` of them — never more than a book could hold. */
export const remitRowsOf = (field: (name: string) => string): RemitRow[] =>
  Array.from({ length: Math.min(Math.max(Number(field("remitRows")) || 0, 0), 2000) }, (_, n) => ({ unit: field(`remitUnit.${n}`), ceiling: field(`remitCeiling.${n}`) }));

/**
 * Rule: PM-DEBT-010 — the GA MAY resolve to remit: the decision carries the units it remits, each once, each with a
 * ceiling only where one was voted; nothing picked and nothing typed is no mark, the body carries none. Rule: PM-FEE-016
 * — a ceiling in euros goes as integer minor units, the digits joined. A ceiling with no unit, a unit that is no id, a
 * unit twice or a ceiling that is not an amount is refused before any call; a ceiling of nothing is the API's 400.
 */
// Rule: PM-DEBT-010, PM-FEE-016
export function remissionMarkOf(rows: RemitRow[]): { mark?: RemissionMark } | { refused: string } {
  const units: RemissionMark["units"] = [];
  for (const row of rows) {
    const unitId = row.unit.trim();
    const typed = row.ceiling.trim();
    if (unitId === "") {
      if (typed !== "") return { refused: "Таван на опрощаването се посочва само за обекта, чийто дълг се опрощава." };
      continue;
    }
    if (!UNIT_ID.test(unitId)) return { refused: `„${unitId}“ не е обект от книгата — посочете го с идентификатора му.` };
    if (units.some((u) => u.unitId === unitId)) return { refused: "Всеки обект се посочва в опрощаването веднъж." };
    if (typed === "") { units.push({ unitId }); continue; }
    const ceilingMinor = minorOf(typed);
    if (ceilingMinor === null) return { refused: "Таванът на опрощаването е сума в евро, с най-много два знака след десетичната запетая." };
    units.push({ unitId, ceilingMinor });
  }
  return units.length === 0 ? {} : { mark: { units } };
}

/** Rule: PM-DEBT-010 — the mark on a decision, in words: each unit by its designation where the book named it, else its id, and its ceiling or none voted. */
// Rule: PM-DEBT-010
export const remissionMarkLine = (mark: RemissionMark, designation: (unitId: string) => string | undefined = () => undefined) =>
  mark.units.map((u) => `${designation(u.unitId) ?? u.unitId}${u.ceilingMinor !== undefined ? ` · до ${eur(u.ceilingMinor)}` : " · без гласуван таван"}`).join("; ");

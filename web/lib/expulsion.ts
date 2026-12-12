/**
 * What the console says and sends of a passed expulsion's execution (WEB-99): the decision, the written warning under
 * чл. 45 ал. 2 ЗС, then the court filing with that warning attached. Pure: types and pure helpers only, so it is tested
 * on Node's own runner. Every day, hash and order is the API's: the web adds no day, compares none with today, and only
 * refuses what is plainly incomplete — a filing before the warning is on record is not offered at all.
 */
import type { components } from "./api/schema.d.ts";
import { day } from "./execution.ts";
import { undone, type Refused } from "./refusal.ts";

type View = components["schemas"]["ExpulsionView"];
type WarningBody = components["schemas"]["RecordExpulsionWarning"];
type FilingBody = components["schemas"]["RecordExpulsionFiling"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const ISO = /^\d{4}-\d{2}-\d{2}$/;

export type Step = { key: "decision" | "warning" | "filing"; title: string; done: boolean; line: string };

/**
 * The three steps as the API recorded them: the decision (passed — the page shows this only for one), the warning and
 * the filing, each done or not, with what the API stored. The filing is open only once the warning is on record.
 */
// Rule: PM-DEBT-005
export function stepsOf(view: View) {
  const w = view.warning, f = view.filing;
  const steps: Step[] = [
    { key: "decision", title: "Решение на общото събрание за изключване", done: true, line: "прието" },
    {
      key: "warning", title: "Писмено предупреждение по чл. 45, ал. 2 ЗС", done: !!w,
      line: w ? `${day(w.givenOn)} · документ ${w.documentId} · SHA-256 ${w.documentHash}` : "не е вписано",
    },
    {
      key: "filing", title: "Искова молба до съда, с приложено предупреждение", done: !!f,
      line: f ? `${day(f.filedOn)} · ${f.court}, дело ${f.caseReference} · предупреждение от ${day(f.warning.givenOn)}`
        : w ? "не е вписана" : "след писменото предупреждение",
    },
  ];
  return { steps, warningOpen: !w, filingOpen: !!w && !f };
}

export type WarningInput = { givenOn: string; document: string };
export type FilingInput = { filedOn: string; court: string; caseReference: string };

/** The warning's body: a day and the stored document by its id — refused before any call when either is missing. */
// Rule: PM-DEBT-005
export function warningOf(input: WarningInput): WarningBody | { refused: string } {
  const givenOn = input.givenOn.trim(), document = input.document.trim();
  if (!ISO.test(givenOn)) return { refused: "Посочете деня, в който е връчено писменото предупреждение." };
  if (!UUID.test(document)) return { refused: "Предупреждението се доказва със съхранен документ (PM-DEBT-005): посочете идентификатора му." };
  return { givenOn, documentId: document };
}

/**
 * The filing's body: a day, the court and the case reference. With no warning on record nothing is sent: the filing
 * comes after the warning, with it attached (PM-DEBT-005).
 */
// Rule: PM-DEBT-005
export function filingOf(input: FilingInput, warned: boolean): FilingBody | { refused: string } {
  if (!warned) return { refused: "Първо се вписва писменото предупреждение по чл. 45, ал. 2 ЗС — исковата молба се подава с него (PM-DEBT-005)." };
  const filedOn = input.filedOn.trim(), court = input.court.trim(), caseReference = input.caseReference.trim();
  if (!ISO.test(filedOn)) return { refused: "Посочете деня, в който е подадена исковата молба." };
  if (!court || !caseReference) return { refused: "Посочете съда и номера на делото." };
  return { filedOn, court, caseReference };
}

/**
 * A refused step, in plain words. The API's 409 naming PM-DEBT-005 is a step out of the workflow's order — not a passed
 * expulsion, a filing before the warning, a step entered twice or dated before the one it follows or after today: said
 * so, with the API's own words after. Anything else is said as every other refused act is.
 */
// Rule: PM-DEBT-005
export function expulsionRefused(by: Refused, act: string): string {
  if (by.status === 409 && by.message.includes("PM-DEBT-005")) {
    return "Стъпката не е по реда на изпълнението: решение за изключване → писмено предупреждение → искова молба с приложено " +
      `предупреждение, всяка веднъж и не по-рано от предходната. Нищо не е вписано. (${by.message})`;
  }
  return undone(by, act);
}

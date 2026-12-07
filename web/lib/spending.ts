/**
 * The fund spending mark a decision may carry (WEB-80): its purpose and, only where one was voted, a ceiling. Typed on the
 * forms that close an item and record a paper decision, shown on the decision as the API stored it. Pure: no import but the
 * money helpers, so it is tested on Node's own runner. The web decides nothing here: which decision may fund a disbursement
 * is the money side's, and a ceiling of nothing is the API's to refuse (Rule: PM-FUND-006, enforced there).
 */
import { eur, minorOf } from "./money.ts";

export type SpendingMark = { purpose: "WORKS" | "PASSPORT_MEASURE" | "GA_PURPOSE"; ceilingMinor?: number };

/** The three purposes the law lets fund monies go to, as the API names them. */
// Rule: PM-FUND-006
export const PURPOSES: { value: SpendingMark["purpose"]; label: string }[] = [
  { value: "WORKS", label: "дейности по чл. 48–49 ЗУЕС и оборудване" },
  { value: "PASSPORT_MEASURE", label: "мярка по техническия паспорт на сградата" },
  { value: "GA_PURPOSE", label: "друга цел, решена от общото събрание" },
];

/**
 * The mark as typed: a purpose and a ceiling in euros, both optional. Nothing chosen and nothing typed is no mark — the body
 * carries none. A ceiling goes as integer minor units, the digits joined (PM-FEE-016); one typed with no purpose, a purpose
 * the API does not name, or a ceiling that is not an amount is refused before any call, the form kept.
 */
// Rule: PM-FUND-006, PM-FEE-016
export function spendingOf(purpose: string, ceiling: string): { mark?: SpendingMark } | { refused: string } {
  const typed = ceiling.trim();
  if (purpose === "") return typed === "" ? {} : { refused: "Таван на разхода се посочва само с целта, за която е гласуван." };
  const named = PURPOSES.find((p) => p.value === purpose);
  if (!named) return { refused: "Посочете една от целите, за които може да се харчи от фонда." };
  if (typed === "") return { mark: { purpose: named.value } };
  const ceilingMinor = minorOf(typed);
  return ceilingMinor === null
    ? { refused: "Таванът е сума в евро, с най-много два знака след десетичната запетая." }
    : { mark: { purpose: named.value, ceilingMinor } };
}

/** The mark on a decision, in words: its purpose, and its ceiling where one was voted. A purpose the list does not name is shown as it came. */
// Rule: PM-FUND-006
export const spendingLine = (mark: SpendingMark) =>
  `${PURPOSES.find((p) => p.value === mark.purpose)?.label ?? mark.purpose}${mark.ceilingMinor !== undefined ? ` · до ${eur(mark.ceilingMinor)}` : " · без гласуван таван"}`;

/**
 * The respondent an agenda item names (PM-VOTE-006): sent only when one is typed, so the API says in its words that an
 * expulsion needs one and that no other item takes one. A text that is not a party's id is refused before any call.
 */
// Rule: PM-VOTE-006
export function respondentOf(typed: string): { respondentPartyId?: string } | { refused: string } {
  const id = typed.trim();
  if (id === "") return {};
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)
    ? { respondentPartyId: id }
    : { refused: "Лицето, за което се отнася изключването, се посочва с идентификатора му от книгата." };
}

/**
 * The mark that a works item is a necessary and urgent expense (PM-VOTE-008), in words: sent only when typed, so the API
 * says in its words that only a major repair or renewal takes one. The web decides nothing: a close that would refuse a
 * marked item is the API's to refuse, and the page shows that refusal as it came, the item left open.
 */
// Rule: PM-VOTE-008
export function necessaryOf(typed: string): { necessaryReason?: string } {
  const reason = typed.trim();
  return reason === "" ? {} : { necessaryReason: reason };
}

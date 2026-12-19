/**
 * The fund planned against the technical passport (WEB-107): a remedial measure as typed made the API's body, the
 * fund's three figures as the API gives them, and the multi-year projection said in words. Pure: no import but `eur`,
 * `minorOf` and `refusal`, so it is tested on Node's own runner. Every figure is the API's — the web projects nothing,
 * sums nothing and holds no legal number.
 */
import { eur, minorOf } from "./money.ts";
import { refused, undone } from "./refusal.ts";

export type MeasureInput = { code: string; title: string; plannedYear: string; cost: string; passportReference: string };
export type MeasureBody = { code: string; title: string; plannedYear: number; costMinor: number; passportReference: string };
type Year = { year: number; openingMinor: number; inflowMinor: number; measuresMinor: number; closingMinor: number; gapMinor: number; underfunded: boolean };
type Adequacy = { years: Year[]; firstUnderfundedYear?: number; largestGapMinor: number };

/**
 * Rule: PM-FUND-011 — a measure of the technical passport: its code (the text a passport-measure disbursement names),
 * a title, the year it is planned for, its estimated cost in euro and where in the passport it comes from. Each is
 * required; the cost is whole cents (PM-FEE-016). Whether the code is already planned and whether the person may
 * record it are the API's (its 409 and 403).
 */
// Rule: PM-FUND-011, PM-FEE-016
export function measureOf(input: MeasureInput): MeasureBody | { refused: string } {
  const [code, title, year, cost, passportReference] = [input.code, input.title, input.plannedYear, input.cost, input.passportReference].map((s) => s.trim());
  if (!code) return { refused: "Посочете кода на мярката — същия текст, който ще носи разходът от фонда за нея." };
  if (!title) return { refused: "Посочете какво е мярката." };
  if (!/^\d{4}$/.test(year)) return { refused: `„${year}“ не е година — например 2028.` };
  const costMinor = minorOf(cost);
  if (costMinor == null || costMinor <= 0) return { refused: `„${cost}“ не е сума в евро над нула — например 12000 или 12000,00.` };
  if (!passportReference) return { refused: "Посочете къде в техническия паспорт е предписана мярката." };
  return { code, title, plannedYear: Number(year), costMinor, passportReference };
}

/**
 * Rule: PM-FUND-009 — the fund's balance and its available are two figures, both shown: available is the balance net
 * of committed but unpaid work, as the API computed it — never recomputed here.
 */
// Rule: PM-FUND-009
export const fundFigures = (fund: { balanceMinor: number; committedMinor: number; availableMinor: number }) => [
  { label: "Салдо", value: eur(fund.balanceMinor) },
  { label: "Поети, неплатени", value: eur(fund.committedMinor) },
  { label: "Разполагаемо", value: eur(fund.availableMinor) },
];

/** Rule: PM-FUND-011 — the funding gap indicator: the first year the API flags underfunded and its largest gap, or that none is. */
// Rule: PM-FUND-011
export function gapLine(adequacy: Adequacy): string {
  const last = adequacy.years.at(-1)?.year;
  if (adequacy.firstUnderfundedYear == null) return `Недостиг няма: фондът покрива плануваните мерки до ${last ?? "—"}.`;
  return `Недостиг от ${adequacy.firstUnderfundedYear}: най-големият е ${eur(adequacy.largestGapMinor)}.`;
}

/** Rule: PM-FUND-011 — one year of the plan: opening + inflow − measures = closing, and its gap when the API flags it. */
// Rule: PM-FUND-011
export const yearLine = (y: Year): string =>
  `${eur(y.openingMinor)} + ${eur(y.inflowMinor)} − ${eur(y.measuresMinor)} = ${eur(y.closingMinor)}` + (y.underfunded ? ` · недостиг ${eur(y.gapMinor)}` : "");

/** Rule: PM-SEC-001 — who may record a measure is the API's (the manager or the board): its 403, 400 and 409 in its words. */
// Rule: PM-SEC-001
export const measureRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undone(refused(answer), "запишете мярка от техническия паспорт");

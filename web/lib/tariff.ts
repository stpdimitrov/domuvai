/**
 * A tariff version as the person typed it, made the API's `RecordTariffVersion` body (WEB-61). Pure: no import but
 * `minorOf`, so it is tested on Node's own runner. Euro figures are typed in euro and become integer minor units by digit
 * arithmetic — no float reaches money (PM-FEE-016). The months go out as typed: whether they are valid, whether a version
 * already begins that month and whether the decision is the entrance's passed one are the API's (400, 409).
 */
import type { components } from "./api/schema.d.ts";
import { minorOf } from "./money.ts";

type Schemas = components["schemas"];
export type TariffBody = Schemas["RecordTariffVersion"];

/** The streams and keys a line may have, the API's codes in words (the API's own list; it refuses any other). */
export const STREAMS: Record<string, string> = { MANAGEMENT: "управление", MAINTENANCE: "поддръжка на общи части", REPAIR_FUND: "фонд „Ремонт“" };
export const KEYS: Record<string, string> = { PER_PERSON: "на живущ", PER_UNIT: "на обект", BY_IDEAL_PARTS: "по идеални части" };

/** The assembly's item type a split key rests on, the API's code (Rule: PM-FEE-003). */
export const RUNNING_COST_SPLIT = "RUNNING_COST_SPLIT";

/** A line that takes the choice of key away from per person: only management and maintenance have it (Rule: PM-FEE-002). */
const otherKey = (l: Schemas["AdoptedLine"]) => (l.stream === "MANAGEMENT" || l.stream === "MAINTENANCE") && l.key !== "PER_PERSON";

/**
 * Whether a decision is offered as the one that chose a split key (Rule: PM-FEE-003): of the split type, and shown to
 * have met a majority — a sitting's counted under that type's rule and not annulled, a paper protocol's only where it
 * states the parts in favour. Whether the majority suffices for the month is the API's (409).
 */
// Rule: PM-FEE-003
export const carriesSplit = (
  d: { itemType?: string; forParts?: string; majorityRuleId?: string; status?: string },
  on: "sitting" | "paper",
) => d.itemType === RUNNING_COST_SPLIT &&
  (on === "paper" ? !!d.forParts : d.status !== "ANNULLED" && !!d.majorityRuleId?.startsWith(`${RUNNING_COST_SPLIT}@`));

/** The API's PM-FEE-003 refusal (a 409 naming the rule) in plain words; null for any other answer, shown as it came. */
// Rule: PM-FEE-003
export function splitRefusal(answer: { error?: unknown; response: { status: number } }): string | null {
  const rule = (answer.error as { rule?: unknown } | undefined)?.rule;
  if (answer.response.status !== 409 || rule !== "PM-FEE-003") return null;
  return "Ключ, различен от „на живущ“, за управление или поддръжка изисква прието решение за разпределянето на разходите с мнозинството по закон — " +
    "преброено на общо събрание или по протокол на хартия с посочени идеални части „за“. Посоченото решение не е такова. Тарифата не е записана (PM-FEE-003).";
}

/** How many rows the form offers; an empty row is skipped. */
export const LINE_ROWS = 6;
export const PRICE_ROWS = 3;

/** What the form holds: one string per field, named `line-<field>-<n>`, `price-<field>-<n>`, `decision`, `keyDecision`, `validFrom`, `validTo`, `multiple-<unitId>`. */
export type TariffInput = Record<string, string>;

const field = (input: TariffInput, name: string) => (input[name] ?? "").trim();

/** The units a multiple may be set for: business or professional use reached through the common parts (Rule: PM-FEE-010). */
// Rule: PM-FEE-010
export const multipleUnits = <U extends Pick<Schemas["UnitView"], "businessUse" | "separateEntrance">>(units: U[]) =>
  units.filter((u) => u.businessUse && !u.separateEntrance);

/**
 * Rule: PM-FEE-012 — the version is the lines and metered prices the assembly adopted, under a decision of the entrance
 * chosen from its passed ones ([passed], read again on this write), never a decision typed: without one nothing is sent.
 * A line is a stream, a key, and a rate or a total in euro (exactly one, as its `kind` says); a row half filled is
 * refused, not guessed. Rule: PM-FEE-016 — every amount is integer minor units.
 * Rule: PM-FEE-002, PM-FEE-003 — `keyDecisionId` goes only where a management or maintenance line is keyed other than
 * per person, chosen from [splits]; none chosen leaves the API to read the version's own decision. A choice no line
 * needs is refused, not dropped.
 * Rule: PM-FEE-010 — a unit's multiple goes out as typed, under the version's decision; an empty one is left out. Whether
 * it is in the law's range, and whether the unit may have one, is the API's (400): no figure is held here.
 */
// Rule: PM-FEE-012, PM-FEE-016, PM-FEE-002, PM-FEE-003, PM-FEE-010
export function tariffOf(input: TariffInput, passed: string[], splits: string[] = []): TariffBody | { refused: string } {
  const decisionId = field(input, "decision");
  if (!decisionId) return { refused: "Изберете решението на общото събрание, по което е тарифата (PM-FEE-012)." };
  if (!passed.includes(decisionId)) return { refused: "Решението не е сред приетите решения на входа — изберете от списъка (PM-FEE-012)." };
  const validFrom = field(input, "validFrom");
  if (!validFrom) return { refused: "Посочете от кой месец е в сила тарифата (ГГГГ-ММ)." };
  const validTo = field(input, "validTo");

  const lines: Schemas["AdoptedLine"][] = [];
  for (let n = 0; n < LINE_ROWS; n++) {
    const [stream, key, amount, item] = ["stream", "key", "amount", "item"].map((f) => field(input, `line-${f}-${n}`));
    const kind = field(input, `line-kind-${n}`);
    if (!stream && !key && !amount && !item) continue;
    if (!(stream in STREAMS) || !(key in KEYS)) return { refused: `Ред ${n + 1}: изберете поток и ключ.` };
    const minor = minorOf(amount);
    if (minor == null) return { refused: `Ред ${n + 1}: „${amount}“ не е сума в евро — например 6 или 6,50.` };
    if (kind !== "rate" && kind !== "total") return { refused: `Ред ${n + 1}: изберете ставка или обща сума.` };
    lines.push({ stream, key, ...(kind === "rate" ? { rateMinor: minor } : { totalMinor: minor }), ...(item && { item }) });
  }

  const consumption: Schemas["MeteredPrice"][] = [];
  for (let n = 0; n < PRICE_ROWS; n++) {
    const [item, price] = ["item", "price"].map((f) => field(input, `price-${f}-${n}`));
    if (!item && !price) continue;
    const minor = minorOf(price);
    if (!item || minor == null) return { refused: `Цена на потребление ${n + 1}: посочете вид и цена в евро.` };
    consumption.push({ item, priceMinor: minor });
  }
  if (lines.length === 0 && consumption.length === 0) return { refused: "Добавете поне един ред или цена на потребление." };
  const keyDecisionId = field(input, "keyDecision");
  if (keyDecisionId && !lines.some(otherKey)) return { refused: "Всички редове за управление и поддръжка са „на живущ“ — махнете решението за разпределянето (PM-FEE-002)." };
  if (keyDecisionId && !splits.includes(keyDecisionId)) return { refused: "Решението за разпределянето не е сред предложените — изберете от списъка (PM-FEE-003)." };
  const businessMultiples: Schemas["UnitMultiple"][] = [];
  for (const name of Object.keys(input).filter((n) => n.startsWith("multiple-"))) {
    const typed = field(input, name);
    if (!typed) continue;
    if (!/^\d{1,9}$/.test(typed)) return { refused: `Кратността „${typed}“ не е цяло число (PM-FEE-010).` };
    businessMultiples.push({ unitId: name.slice("multiple-".length), multiple: Number(typed) });
  }
  return { decisionId, validFrom, ...(validTo && { validTo }), ...(keyDecisionId && { keyDecisionId }), lines, consumption, ...(businessMultiples.length > 0 && { businessMultiples }) };
}

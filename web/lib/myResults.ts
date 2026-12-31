/**
 * How the assembly voted, as a resident reads it (WEB-171): each item's decision, whether the year's assembly was held,
 * and the decisions taken on paper. Pure: no import but the pure helpers, so it is tested on Node's own runner. Every
 * figure, majority, status and day is the API's: the web adds up, compares and counts nothing, and reads no clock.
 * Nothing about another person is carried over (PM-SEC-002): not who closed or merged a vote, not how anyone voted,
 * not who keeps a paper original.
 */
import { sofiaLocal, sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";
import { unansweredBy } from "./refusal.ts";
import { itemLine } from "./paperDecision.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];
type Answer = Parameters<typeof unansweredBy>[0];
type Read<T> = ({ data?: T } & NonNullable<Answer>) | null;

const BODY: Record<string, string> = { GENERAL_ASSEMBLY: "Общо събрание", ASSOCIATION: "Сдружение на собствениците" };
const OUTCOME: Record<string, string> = { PASSED: "прието", NOT_PASSED: "неприето" };
const STANDING: Record<string, string> = { PROVISIONAL: "предварително", FINAL: "окончателно" };
const COMPARISON: Record<string, string> = { MORE_THAN: "повече от", AT_LEAST: "поне" };
const DENOMINATOR: Record<string, string> = { REPRESENTED: "от представените идеални части", TOTAL: "от всички идеални части" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;   // a code not here is shown as it came

/**
 * One item's decision: the deciding body, the outcome and whether it is final, the tally, the majority with its
 * denominator, and the days of its windows. An item with no decision (404) is said so; a refusal stands in its words.
 */
// Rule: PM-SEC-002, PM-VOTE-013, PM-GA-017, PM-GA-023, PM-GOV-014
export function itemResult(read: Read<S["DecisionView"]>): { facts: [string, string][] } | { said: string } {
  const d = read?.data;
  if (!d) return { said: read?.response.status === 404 ? "По точката още няма решение." : unansweredBy(read, "решението по точката") };
  return {
    facts: [
      ["Решаващ орган", word(BODY, d.decidingBody)],
      ["Резултат", `${word(OUTCOME, d.outcome)} · ${word(STANDING, d.status)}`],
      ["За · против · въздържали се", `${d.tallyFor}% · ${d.tallyAgainst}% · ${d.tallyAbstain}% идеални части`],
      ["Мнозинство", `${word(COMPARISON, d.comparison)} ${d.thresholdPct}% ${word(DENOMINATOR, d.denominator)} (${d.majorityRuleId})`],
      ["Представени", `${d.represented}% идеални части`],
      ...(!d.absenteeHeld ? []
        : [["Неприсъствени гласове", d.mergedAt ? `отчетени на ${sofiaTime(d.mergedAt)}` : `приемат се до ${day(d.absenteeCloses)} и още не са отчетени`] as [string, string]]),
      ["Срок за оспорване", d.annulmentCloses ? `до ${day(d.annulmentCloses)}` : "не тече: протоколът още не е обявен"],
      ...(d.finalOn ? [["Окончателно от", day(d.finalOn)] as [string, string]] : []),
    ],
  };
}

/** The year, on Sofia's calendar, of the assembly shown — the year the API is asked about, never the clock's. */
// Rule: PM-SEC-002
export const yearOf = (scheduledAt: string): number => Number(sofiaLocal(scheduledAt).slice(0, 4));

/** Whether the yearly assembly was held, as the API counted it: how many of how many, its source and its verdict. */
// Rule: PM-SEC-002
export function yearHeld(read: Read<S["HeldInYearView"]>): string {
  const y = read?.data;
  if (!y) return unansweredBy(read, "дали годишното събрание е проведено");
  return `През ${y.year} г. са проведени ${y.held} от ${y.required} (${y.requiredSource}): ${y.met ? "годишното събрание е проведено" : "годишното събрание не е проведено"}.`;
}

/**
 * Rule: PM-ORG-012 — every decision taken on paper the API lists, newest first: its body, day, number and words, and
 * the type it states. A paper record carries no outcome, so none is said. Rule: PM-BOOK-011 — no custodian.
 */
// Rule: PM-ORG-012, PM-SEC-002, PM-GOV-014, PM-BOOK-011
export const paperLines = (list: S["PaperDecisionView"][]) =>
  [...list]
    .sort((a, b) => (a.protocolDate < b.protocolDate ? 1 : a.protocolDate > b.protocolDate ? -1 : 0))
    .map((d) => ({
      id: d.id,
      title: `${word(BODY, d.decidingBody)} · протокол ${d.protocolRef} от ${day(d.protocolDate)}`,
      text: d.decisionText,
      type: d.item ? itemLine(d.item) : null,
    }));

/** A paper decision's protocol posting and its window, the API's days; none entered (404) starts no countdown. */
// Rule: PM-GA-023
export function paperWindow(read: Read<S["ProtocolPostingView"]>): string {
  const p = read?.data;
  if (p) return `Обявено на ${day(p.postedOn)} · срок за оспорване до ${day(p.annulmentCloses)}`;
  return read?.response.status === 404 ? "Протоколът още не е обявен: срокът за оспорване не тече." : unansweredBy(read, "обявяването на протокола");
}

/**
 * What the console says of an entrance's monthly income and expense reports and of its income and expenses book
 * (WEB-94). Pure: types and `eur` only, so it is tested on Node's own runner. Every figure, every report's hash and
 * whether the book still matches a report are the API's; the web computes none, and shows a report as it was frozen.
 */
import type { components } from "./api/schema.d.ts";
import { accountName } from "./accounts.ts";
import { eur } from "./money.ts";

export type BookMonth = components["schemas"]["BookMonth"];
export type Figures = components["schemas"]["MonthlyFigures"];
export type PostingBody = components["schemas"]["PostReport"];

/** Where a month stands: no report issued, issued but not posted, or posted at a public place. */
export type Standing = "MISSING" | "ISSUED" | "POSTED";

export const STANDING: Record<Standing, string> = {
  MISSING: "Няма издаден отчет",
  ISSUED: "Издаден, не е обявен",
  POSTED: "Издаден и обявен",
};

/** Rule: PM-REG-009 — a month of the book stands as its report does: none issued, issued, or issued and posted. */
// Rule: PM-REG-009
export const standing = (m: BookMonth): Standing => (!m.reportId ? "MISSING" : m.posted ? "POSTED" : "ISSUED");

/**
 * Rule: PM-REG-009 — the months whose report is not posted at a visible, public place: the manager's obligation is to
 * post it, so a month issued but not posted is flagged as much as one never issued. In the book's order.
 */
// Rule: PM-REG-009
export const unposted = (book: BookMonth[]): string[] => book.filter((m) => standing(m) !== "POSTED").map((m) => m.figures.month);

/**
 * Rule: PM-REG-010 — one month of the income and expenses book: the journal's totals, and whether they match the
 * month's report exactly — the API's answer, never recomputed here; a month with no report has nothing to match.
 */
// Rule: PM-REG-010
export function bookRow(m: BookMonth) {
  return {
    income: eur(m.figures.incomeMinor),
    expense: eur(m.figures.expenseMinor),
    matches: m.matchesReport === undefined || m.matchesReport === null ? "—" : m.matchesReport ? "съвпада с отчета" : "не съвпада с отчета",
    standing: STANDING[standing(m)],
  };
}

/** Rule: PM-REG-009 — a report's income and expense lines by account, in words, each amount as frozen. */
// Rule: PM-REG-009
export const lines = (f: Figures, side: "income" | "expense"): [string, string][] =>
  f[side].map((l) => [accountName(l.account), eur(l.amountMinor)]);

/** Rule: PM-REG-009 — each bank account and the cash box at the month's start and end, as frozen. */
// Rule: PM-REG-009
export const held = (f: Figures): [string, string, string][] =>
  f.held.map((h) => [accountName(h.account), eur(h.openingMinor), eur(h.closingMinor)]);

/**
 * Rule: PM-REG-009 — the posting of an issued report as typed: a place named and a calendar day. Whether the day falls
 * from the report's issue to today is the API's to answer, in its words.
 */
// Rule: PM-REG-009
export function postingOf(input: { place?: string; postedOn?: string }): PostingBody | { refused: string } {
  const place = (input.place ?? "").trim();
  const postedOn = (input.postedOn ?? "").trim();
  if (!place) return { refused: "Посочете мястото, където е обявен отчетът (видимо и общодостъпно място във входа)." };
  if (!/^\d{4}-\d{2}-\d{2}$/.test(postedOn)) return { refused: "Посочете деня, в който отчетът е обявен." };
  return { place, postedOn };
}

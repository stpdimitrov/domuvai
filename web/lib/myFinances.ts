/**
 * Финансови отчети (WEB-170): the entrance's finance reports as its owner reads them — which reads are asked, of which
 * month and years, and what is said of one that does not exist. Pure: no import but the pure helpers, so it is tested on
 * Node's own runner. Every figure is the API's; the web sums nothing.
 */
import { unansweredBy, unanswered } from "./refusal.ts";

type Answer = Parameters<typeof unansweredBy>[0];

/**
 * Rule: PM-SEC-002 — the finance reads are the owner's (READ_FUND): a person whose units in this entrance are not held
 * as owner is told so, and none of the reads is asked. Null when one is; the API still decides each read.
 */
// Rule: PM-SEC-002
export const ownerOnly = (rows: { entranceId?: string; titleRole: string }[], entranceId: string): string | null =>
  rows.some((r) => r.entranceId === entranceId && r.titleRole === "OWN") ? null
    : unanswered({ status: 403, message: "PM-SEC-002: те са достъпни за собствениците във входа." }, "финансовите отчети на входа");

const MONTH = /^[1-9]\d{3}-(0[1-9]|1[0-2])$/;

const shift = (month: string, by: number) => {
  const at = Number(month.slice(0, 4)) * 12 + Number(month.slice(5)) - 1 + by;
  return `${Math.floor(at / 12)}-${String((at % 12) + 1).padStart(2, "0")}`;
};

/**
 * What is read, from the server's Sofia day [today] (PM-SYS-004): the month asked for if it has ended, else the last
 * ended; the twelve months of the book up to it; the year asked for, else the budget's is this year and the accounts'
 * the year before, the last one that has ended.
 */
// Rule: PM-REG-009, PM-REG-010, PM-FEE-013
export function periodsOf(today: string, asked: { month?: unknown; year?: unknown }) {
  const lastEnded = shift(today.slice(0, 7), -1);
  const month = typeof asked.month === "string" && MONTH.test(asked.month) && asked.month <= lastEnded ? asked.month : lastEnded;
  const year = typeof asked.year === "string" && /^[1-9]\d{3}$/.test(asked.year) ? Number(asked.year) : null;
  return {
    month, from: shift(month, -11), earlier: shift(month, -1), later: month < lastEnded ? shift(month, 1) : null,
    budgetYear: year ?? Number(today.slice(0, 4)), accountsYear: year ?? Number(today.slice(0, 4)) - 1,
  };
}

/** A 404 is that nothing is there yet, said as [none]; any other missing answer is said in the API's words. */
// Rule: PM-SEC-002
export const absent = (read: Answer | null, what: string, none: string): string =>
  read?.response.status === 404 ? none : unansweredBy(read, what);

/**
 * Which month the compliance screen's headcount check is read for, and how its "no run" is told (Rule: PM-BOOK-012).
 * The monthly report is read where a month was billed: the periods are the API's, those it has a run issued for.
 * Pure: no import, so it is tested on Node's own runner.
 */

export type MonthShown = { period: string; before?: string; after?: string; unlisted: number };

/**
 * [asked] is the month asked for, already read as one (`YYYY-MM`), or none; [lists] one list per listed entrance of
 * the periods it has a run issued for, `null` where the list was not read; [now] this month. A month asked for is shown
 * as asked; with none asked, the newest issued one of any entrance, or else this one. [before] and [after] are the
 * nearest issued months on each side of the month shown, and absent where there is none. [unlisted] counts the lists
 * not read: a newer or a nearer month may be in one of them.
 */
// Rule: PM-BOOK-012
export function monthShown(asked: string | undefined, lists: (string[] | null)[], now: string): MonthShown {
  const sorted = lists.flatMap((l) => l ?? []).sort();   // YYYY-MM sorts as the months do
  const period = asked ?? sorted.at(-1) ?? now;
  const before = sorted.filter((p) => p < period).at(-1);
  const after = sorted.find((p) => p > period);
  return { period, ...(before && { before }), ...(after && { after }), unlisted: lists.filter((l) => l === null).length };
}

/** The API's 404 for an entrance with no run for the period, told by its code — never by its words. */
// Rule: PM-BOOK-012
export const isNoRun = (status: number, body: unknown): boolean =>
  status === 404 && typeof body === "object" && body !== null && (body as { code?: unknown }).code === "NO_RUN";

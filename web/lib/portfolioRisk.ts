/**
 * The portfolio's risk order (PM-PMC-011) from the API's reads: compliance's overdue obligations, identity's mandates
 * and their standing, compliance's legal health (the fund's adequacy) and money's arrears. No score and no weights: a
 * fixed order of four facts. A fact that could not be read is null/undefined — said on screen, and it ranks as nothing
 * found. Pure: no import, so it is tested on Node's own runner.
 */

/** The fields read of the schema's `Obligation`, `StandingMandate` and `CheckResult`. */
export type Obligation = { entranceId: string; dueOn: string };
export type Mandate = { validTo: string; electionDueBy?: string; standing: { kind: string; electBy?: string; actingSince?: string } };
export type Check = { check: string; state: string };

/** The entrance's overdue obligations: how many, and the oldest's due day. */
export type Overdue = { count: number; since?: string };
/** The mandates the API says are not in term: how many, the earliest day among them, and whether one is past term. */
export type Due = { count: number; day: string; acting: boolean };
export type Plan = "MET" | "NOT_MET" | "UNKNOWN";

export type Risk = {
  overdue: Overdue | null;        // null: not known for this entrance
  due: Due | null | undefined;    // null: all in term; undefined: not read
  plan: Plan | null;              // null: not read
  owedMinor: number;
};

/**
 * Rule: PM-PMC-011 — the portfolio read lists only the entrances whose calendar the caller may read, so an entrance with
 * nothing in it is "none overdue" only where the same caller could read its legal health (`readable`); else unknown.
 */
// Rule: PM-PMC-011
export function overdueOf(all: Obligation[] | null, entranceId: string, readable: boolean): Overdue | null {
  if (!all) return null;
  const own = all.filter((o) => o.entranceId === entranceId).map((o) => o.dueOn).sort();
  return own.length ? { count: own.length, since: own[0] } : readable ? { count: 0 } : null;
}

/** Rule: PM-PMC-011 — the window is the API's: any standing but IN_TERM. The web computes no date and no threshold. */
// Rule: PM-PMC-011
export function dueOf(mandates: Mandate[]): Due | null {
  const due = mandates.filter((m) => m.standing.kind !== "IN_TERM");
  if (!due.length) return null;
  const day = due.map((m) => m.standing.electBy ?? m.standing.actingSince ?? m.electionDueBy ?? m.validTo).sort()[0];
  return { count: due.length, day, acting: due.some((m) => m.standing.kind === "EXPIRED_ACTING") };
}

/** The fund's adequacy check of the legal health; a state the web does not know is UNKNOWN. */
export function planOf(checks: Check[]): Plan {
  const state = checks.find((c) => c.check === "FUND_ADEQUACY")?.state;
  return state === "MET" || state === "NOT_MET" ? state : "UNKNOWN";
}

const PLAN_RANK = { NOT_MET: 2, UNKNOWN: 1, MET: 0 };

/**
 * Rule: PM-PMC-011 — most overdue first; then an election due or a mandate past term (the earlier day first); then the
 * fund's plan (not met, then unknown, then met); then the most owed.
 */
// Rule: PM-PMC-011
export function byRisk(a: Risk, b: Risk): number {
  const overdue = (b.overdue?.count ?? 0) - (a.overdue?.count ?? 0);
  if (overdue) return overdue;
  const due = Number(!!b.due) - Number(!!a.due) || (a.due && b.due ? a.due.day.localeCompare(b.due.day) : 0);
  if (due) return due;
  return (b.plan ? PLAN_RANK[b.plan] : 0) - (a.plan ? PLAN_RANK[a.plan] : 0) || b.owedMinor - a.owedMinor;
}

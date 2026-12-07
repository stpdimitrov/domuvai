/**
 * The election countdown on the entrance dashboard (WEB-78). Pure: no import but `mandate`, so it is tested on Node's own
 * runner. When the board's election falls due and how many days are left are the API's (GOV-05: `electionDueBy` and
 * `daysLeft` on the manager's and each board member's mandate, from the legal today in Sofia, negative once past). The web
 * counts no day and compares no date: it lists the mandates the API gave a due day, and picks the words by daysLeft's sign.
 */
import { OFFICE } from "./mandate.ts";

/** A standing mandate as the mandates read gives it — the fields this widget reads of the schema's `StandingMandate`. */
export type Standing = { mandateId: string; role: string; partyId?: string; partyName?: string; electionDueBy?: string; daysLeft?: number };

/** One line of the countdown: who, the API's due day, and the words for its days. */
export type Countdown = { mandateId: string; office: string; partyId?: string; partyName?: string; dueBy: string; words: string; overdue: boolean };

const days = (n: number) => `${n} ${n === 1 ? "ден" : "дни"}`;

/**
 * Rule: PM-GOV-005 — the words for the API's daysLeft: days still left, due today, or overdue by so many days. The
 * number is the API's; only its sign chooses the sentence.
 */
// Rule: PM-GOV-005
export function countdownWords(daysLeft: number): string {
  if (daysLeft > 0) return `${daysLeft === 1 ? "остава" : "остават"} ${days(daysLeft)}`;
  if (daysLeft === 0) return "изборът се дължи днес";
  return `изборът е просрочен с ${days(-daysLeft)}`;
}

/**
 * Rule: PM-GOV-005 — each mandate the API gave an election due day (the manager's and each board member's), in the API's
 * order, with its due day and the words for its days. A mandate without both fields — a controller's, a cashier's — is
 * not the board's and is left out; which ones carry them is the API's.
 */
// Rule: PM-GOV-005
export function countdowns(mandates: Standing[]): Countdown[] {
  return mandates.flatMap((m) =>
    m.electionDueBy === undefined || m.daysLeft === undefined
      ? []
      : [{ mandateId: m.mandateId, office: OFFICE[m.role] ?? m.role, partyId: m.partyId, partyName: m.partyName,
           dueBy: m.electionDueBy, words: countdownWords(m.daysLeft), overdue: m.daysLeft < 0 }]);
}

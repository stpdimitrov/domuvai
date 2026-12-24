/**
 * What the console says of an item's absentee ballots, a sitting's minutes and a court's act on a decision (WEB-108).
 * Pure: types only, so it is tested on Node's own runner. Every window, weight, percentage and state is the API's: the
 * web counts no day, weighs no ballot and says nothing is paused that the API does not say is.
 */
import type { components } from "./api/schema.d.ts";

type Ballot = components["schemas"]["AbsenteeBallotView"];
type Minutes = components["schemas"]["MinutesView"];
type CourtAct = components["schemas"]["EnterCourtAct"];

const day = (iso: string) => iso.slice(0, 10).split("-").reverse().join(".");
const CHOICE: Record<string, string> = { FOR: "за", AGAINST: "против", ABSTAIN: "въздържал се" };

/** Rule: PM-GA-017 — one ballot received after the sitting, as the API keeps it: the day it came, the choice, its weight and the signed document. */
// Rule: PM-GA-017
export const ballotLine = (b: Ballot): string =>
  `получена ${day(b.receivedOn)} · ${CHOICE[b.choice] ?? b.choice} · тежест ${b.weight} · документ ${b.documentRef} · SHA-256 ${b.documentSha256.slice(0, 12)}`;

/** The parts the minutes must record, in the API's codes (PM-GA-021). A code not here is shown as it came. */
const PART: Record<string, string> = {
  DATE: "датата", PLACE: "мястото", AGENDA: "дневния ред", ATTENDANCE: "присъствието с идеалните части", VOTES: "гласовете по точките", DECISIONS: "взетите решения",
};

/**
 * Rule: PM-GA-021 — whether the minutes hold all the law asks, as the API says (`complete`), and what is missing in
 * words. The web never calls minutes complete that the API does not.
 */
// Rule: PM-GA-021
export function minutesState(m: Pick<Minutes, "complete" | "missing">): { complete: boolean; line: string } {
  if (m.complete && m.missing.length === 0) return { complete: true, line: "Протоколът съдържа всичко, което законът изисква." };
  const parts = m.missing.map((p) => PART[p] ?? p);
  return { complete: false, line: `Протоколът е непълен — липсва ${parts.length ? parts.join(", ") : "част, която системата не назова"}.` };
}

/** Rule: PM-GA-021 — an attendance line's ideal parts as the API weighed them; none weighed is said, never a zero. */
// Rule: PM-GA-021
export const partsOf = (idealParts: string | undefined): string => (idealParts === undefined ? "идеалните части не са претеглени" : `${idealParts}%`);

export const KINDS = ["CHALLENGE", "STAY", "LIFTING"] as const;
export type Kind = (typeof KINDS)[number];

/**
 * Rule: PM-GA-024 — a court's act as typed: a challenge, a stay or a stay's lifting, on a day, by a court, in a case.
 * Only a lifting names the stay it lifts. Whether it pauses the execution clock is the API's (a challenge alone does
 * not, a stay does): the web sends the act and shows the task as the API then reads it.
 */
// Rule: PM-GA-024
export function courtActOf(typed: { kind: string; actedOn: string; court: string; caseNumber: string; lifts: string }): { body: CourtAct } | { refused: string } {
  const kind = (KINDS as readonly string[]).includes(typed.kind) ? (typed.kind as Kind) : null;
  if (!kind) return { refused: "Изберете вида на акта: оспорване, спиране или отмяна на спирането." };
  if (!/^\d{4}-\d{2}-\d{2}$/.test(typed.actedOn)) return { refused: "Посочете датата на акта." };
  if (kind === "LIFTING" && !typed.lifts) return { refused: "Посочете спирането, което се отменя." };
  return {
    body: {
      kind, actedOn: typed.actedOn,
      ...(typed.court && { court: typed.court }), ...(typed.caseNumber && { caseNumber: typed.caseNumber }),
      ...(kind === "LIFTING" && { lifts: typed.lifts }),
    },
  };
}

/** Rule: PM-GA-024 — the stays a lifting may name, offered as the task lists its acts; the task's state is never read off them. */
// Rule: PM-GA-024
export const staysOf = <A extends { id: string; kind: string }>(acts: A[]): A[] => acts.filter((a) => a.kind === "STAY");

/**
 * Rule: PM-GA-017 — the API's 409 naming the rule (absentee voting asked, or a ballot or merge entered, where the sitting
 * may not or did not hold it), said in plain Bulgarian. Any other answer is not this one: undefined.
 */
// Rule: PM-GA-017
export const notHeld = (answer: { error?: unknown; response: { status: number } }): string | undefined =>
  answer.response.status === 409 && (answer.error as { rule?: unknown } | undefined)?.rule === "PM-GA-017"
    ? "Системата не прие това: неприсъствено гласуване има само по точка, отбелязана за него (вид по чл. 17, ал. 2, т. 3–6 ЗУЕС), по която общото събрание е решило да го проведе и това е записано в протокола. Нищо не е вписано (PM-GA-017)."
    : undefined;

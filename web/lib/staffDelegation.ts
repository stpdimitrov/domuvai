/**
 * The firm's staff assignments and delegated-powers checklist (WEB-140). Pure: no import but `refusal`, so it is tested on
 * Node's own runner. Who may record (the deployment's administrator), who may read, and which powers the law lets a firm be
 * given are the API's: the web sends the form as typed and shows the API's answer in its words. The one date step is the
 * API's exclusive end (`validTo`, `endedOn`) said as the last day — read off the API's own day, never off a clock.
 */
import { undoneBy } from "./refusal.ts";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

const step = (iso: string, by: number): string => {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d + by)).toISOString().slice(0, 10);
};
export const dayBefore = (iso: string): string => step(iso, -1);
export const dayAfter = (iso: string): string => step(iso, 1);
const shown = (iso: string) => iso.split("-").reverse().join(".");

type Dated = { validFrom: string; validTo?: string | null; endedOn?: string | null };

/** Rule: PM-PMC-007 — an assignment's dates in words: the last day is the day before the API's exclusive end. */
// Rule: PM-PMC-007
export const assignmentDates = (a: Dated): string =>
  `от ${shown(a.validFrom)}${a.validTo ? ` до ${shown(dayBefore(a.validTo))} включително` : " без краен срок"}${a.endedOn ? ` · приключено: не важи от ${shown(a.endedOn)}` : ""}`;

/** The request's `RecordStaffAssignment`, as typed. */
export type NewAssignment = { mandateId: string; personId: string; validFrom: string; validTo?: string; assignmentRef: string };

/** Rule: PM-PMC-007 — an assignment as typed: the typed last day goes to the API as its exclusive end. */
// Rule: PM-PMC-007
export function assignmentOf(t: { mandate: string; person: string; from: string; lastDay: string; ref: string }): NewAssignment | { refused: string } {
  const [mandateId, personId, validFrom, lastDay, assignmentRef] = [t.mandate.trim(), t.person.trim(), t.from.trim(), t.lastDay.trim(), t.ref.trim()];
  if (!UUID.test(mandateId)) return { refused: "Посочете номера на мандата на фирмата, във вида, в който го дава системата." };
  if (!UUID.test(personId)) return { refused: "Посочете номера на служителя (лицето), във вида, в който го дава системата." };
  if (!DAY.test(validFrom)) return { refused: "Посочете първия ден на назначаването като дата." };
  if (lastDay && !DAY.test(lastDay)) return { refused: `„${lastDay}“ не е дата.` };
  if (!assignmentRef) return { refused: "Посочете писменото назначаване от фирмата." };
  return { mandateId, personId, validFrom, ...(lastDay && { validTo: dayAfter(lastDay) }), assignmentRef };
}

/** Rule: PM-PMC-007 — an assignment's end, once: the first day it no longer holds, and the firm's written act. */
// Rule: PM-PMC-007
export function endOf(t: { assignment: string; on: string; ref: string }): { assignmentId: string; on: string; reference: string } | { refused: string } {
  const [assignmentId, on, reference] = [t.assignment.trim(), t.on.trim(), t.ref.trim()];
  if (!UUID.test(assignmentId)) return { refused: "Посочете номера на назначаването, във вида, в който го дава системата." };
  if (!DAY.test(on)) return { refused: "Посочете първия ден, от който назначаването вече не важи." };
  if (!reference) return { refused: "Посочете писмения акт на фирмата, с който назначаването приключва." };
  return { assignmentId, on, reference };
}

/** The request's `RecordDelegatedPowers`, as typed. */
export type NewChecklist = { inForceFrom: string; powers: string[]; decisionRef: string };

/**
 * Rule: PM-PMC-005 — the checklist as typed: the powers (action codes, one per line or apart by spaces or commas), the day
 * from which it is in force and the general assembly's decision. A list is added, never edited, so an empty one is sent only
 * when the person says "nothing is delegated". Which codes may be delegated is the API's to say (Rule: PM-PMC-017).
 */
// Rule: PM-PMC-005, PM-PMC-017
export function checklistOf(t: { mandate: string; from: string; powers: string; none: boolean; decision: string }): (NewChecklist & { mandateId: string }) | { refused: string } {
  const [mandateId, inForceFrom, decisionRef] = [t.mandate.trim(), t.from.trim(), t.decision.trim()];
  const powers = t.powers.split(/[\s,;]+/).filter(Boolean);
  if (!UUID.test(mandateId)) return { refused: "Посочете номера на мандата на фирмата, във вида, в който го дава системата." };
  if (!DAY.test(inForceFrom)) return { refused: "Посочете деня, от който списъкът е в сила, като дата." };
  if (!decisionRef) return { refused: "Посочете решението на общото събрание, с което правомощията са възложени." };
  if (!powers.length && !t.none) return { refused: "Въведете правомощията или отбележете, че не се възлага нищо." };
  if (powers.length && t.none) return { refused: "Отбелязано е, че не се възлага нищо, а са въведени правомощия. Изберете едно от двете." };
  return { mandateId, inForceFrom, powers, decisionRef };
}

type Answer = { error?: unknown; response: { status: number } };

export const assignRefused = (answer: Answer): string => undoneBy(answer, "впишете назначаване на служител");
export const endAssignmentRefused = (answer: Answer): string => undoneBy(answer, "приключите назначаване");
export const checklistRefused = (answer: Answer): string => undoneBy(answer, "впишете списък с правомощия");

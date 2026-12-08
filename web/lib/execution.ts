/**
 * What the console says of an entrance's execution tasks (WEB-74). Pure: types only, so it is tested on Node's own
 * runner. Every day, count and status is the API's: the web adds no day, compares none with today, and says of no
 * task that it is done or overdue.
 */
import type { components } from "./api/schema.d.ts";

type Task = components["schemas"]["ExecutionTaskView"];
type CourtAct = components["schemas"]["CourtActView"];

export const day = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The day a task is to be executed by, and the basis of that day: the one the API recomputed after a lifted court stay
 * where it serves it, with the stayed days and the posting's day beside it; else the posting's.
 */
// Rule: PM-GA-025, PM-GA-024
export function dueOf(task: Task) {
  const { dueOn, basis, basisHash, lawVersion } = task.recomputedDue ?? task;
  const resumed = task.recomputedDue ? { stayedDays: task.recomputedDue.stayedDays, postedDueOn: day(task.dueOn) } : null;
  const label = task.status === "STAYED" ? "Спрян срок" : "Изпълнение до";   // a stayed term's day is no live deadline (PM-GA-024)
  return { label, dueOn: day(dueOn), basis, basisHash, lawVersion, resumed };
}

const STATUS: Record<string, { text: string; kind: "calm" | "warn" }> = {
  RUNNING: { text: "не е спряно от съд", kind: "calm" },
  STAYED: { text: "спряно от съд — срокът не тече", kind: "warn" },
};
/** Where the execution stands, as the API says; a code it does not know is shown as it came. */
// Rule: PM-GA-024
export const statusOf = (code: string) => STATUS[code] ?? { text: code, kind: "warn" as const };

const ACT: Record<string, string> = {
  CHALLENGE: "оспорване — само по себе си не спира изпълнението",
  STAY: "съдът спира изпълнението",
  LIFTING: "спирането е отменено",
};
/** One act of a court entered against the decision, in words. */
// Rule: PM-GA-024
export const actWords = (a: CourtAct) => `${day(a.actedOn)} · ${ACT[a.kind] ?? a.kind} · ${a.court}, дело ${a.caseNumber}`;

/**
 * Where a task's decision was taken, and the console's page for it: a sitting's decision links to its assembly; a
 * paper decision's task has no assembly (the API serves none), so it links to the entrance's paper decisions, at its
 * own. A link is built only from an id the API served — never from a missing one.
 */
// Rule: PM-GA-025
export function sourceOf(task: Pick<Task, "assemblyId" | "decisionId">, entrance: string) {
  const at = `entrance=${encodeURIComponent(entrance)}`;
  return task.assemblyId
    ? { origin: null, href: `/entrance/assembly?${at}&assembly=${encodeURIComponent(task.assemblyId)}`, text: "Към събранието" }
    : { origin: "решение от хартиен протокол", href: `/entrance/paper-decisions?${at}#${paperAnchor(task.decisionId)}`, text: "Към решението" };
}

/** The anchor of a paper decision on the entrance's paper decisions page. */
export const paperAnchor = (decisionId: string) => `paper-${decisionId}`;

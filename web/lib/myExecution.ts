/**
 * How adopted decisions are being executed, as a resident reads it (WEB-166). Pure: types only, so it is tested on
 * Node's own runner. The tasks, their days and their status are the API's (worded by `execution.ts`); this only finds
 * which of them execute an expulsion, from the agenda the API served.
 */
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];

/**
 * The decisions whose execution is an expulsion's: a task's decision taken on an EXPULSION item of a served assembly.
 * With no assemblies served there is none — no link is guessed. A paper decision is never an expulsion.
 */
// Rule: PM-DEBT-005
export function expulsionsOf(
  tasks: Pick<S["ExecutionTaskView"], "decisionId" | "agendaItemId">[],
  assemblies: { agenda: Pick<S["AgendaItemView"], "id" | "itemType">[] }[],
): Set<string> {
  const items = new Set(assemblies.flatMap((a) => a.agenda.filter((i) => i.itemType === "EXPULSION").map((i) => i.id)));
  return new Set(tasks.filter((t) => t.agendaItemId && items.has(t.agendaItemId)).map((t) => t.decisionId));
}

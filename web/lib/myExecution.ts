/**
 * How adopted decisions are being executed, as a resident reads it (WEB-166). Pure: types and pure helpers only, so it is
 * tested on Node's own runner. The tasks, their days and their status are the API's (worded by `execution.ts`); this lays out
 * each row and finds which of them execute an expulsion, from the agenda the API served.
 */
import type { components } from "./api/schema.d.ts";
import { actWords, day, dueOf, statusOf } from "./execution.ts";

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

/**
 * One row per task, in the API's order: the due day and status, the stayed days after a lifted stay, the stated term,
 * the basis, the court's acts, and the link to the expulsion's execution — on an expulsion's task only.
 */
// Rule: PM-GA-025, PM-GA-024, PM-DEBT-005
export function rowsOf(tasks: S["ExecutionTaskView"][], expulsions: Set<string>, here: string) {
  return tasks.map((t) => {
    const due = dueOf(t);
    return {
      key: t.id,
      subject: t.subject,
      lines: [
        `${due.label} ${due.dueOn} · ${statusOf(t.status).text}`,
        ...(due.resumed ? [`добавени дни след спиране: ${due.resumed.stayedDays} · срок при обявяването: ${due.resumed.postedDueOn}`] : []),
        ...(t.statedTerm ? [`срок по решението: ${day(t.statedTerm)}`] : []),
      ],
      basis: `${due.basis} · каталог ${due.lawVersion}`,
      acts: t.courtActs.map((a) => ({ key: a.id, text: actWords(a) })),
      expulsionHref: expulsions.has(t.decisionId) ? `${here}?expulsion=${encodeURIComponent(t.decisionId)}` : null,
    };
  });
}

/**
 * The decision whose expulsion may be read for `?expulsion=`: only one listed here, an adopted decision with an
 * execution task. Anything else is null: the API is not asked and nothing is said to be adopted.
 */
// Rule: PM-DEBT-005
export const askedExpulsion = (asked: string | undefined, expulsions: Set<string>): string | null =>
  asked && expulsions.has(asked) ? asked : null;

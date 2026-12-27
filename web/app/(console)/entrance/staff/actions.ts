"use server";

import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { unknownOutcome } from "@/lib/refusal";
import { assignmentOf, assignRefused, checklistOf, checklistRefused, endAssignmentRefused, endOf } from "@/lib/staffDelegation";

/** What a form here holds after a submission: the API's refusal in its words, the form as typed, and what the API did. */
export type StaffState<T = never> = { refused?: string; values?: Record<string, string>; done?: T };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const fields = (form: FormData, names: string[]) =>
  Object.fromEntries(names.map((n) => [n, typeof form.get(n) === "string" ? (form.get(n) as string).trim() : ""]));

/** Rule: PM-PMC-007 — a staff member put on this entrance; who may, and whether the mandate and person stand, are the API's. */
// Rule: PM-PMC-007
export async function assign(_: StaffState<{ assignmentId: string }>, form: FormData): Promise<StaffState<{ assignmentId: string }>> {
  const values = fields(form, ["entrance", "mandate", "person", "from", "lastDay", "ref"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const body = assignmentOf({ mandate: values.mandate, person: values.person, from: values.from, lastDay: values.lastDay, ref: values.ref });
  if ("refused" in body) return { values, refused: body.refused };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/staff-assignments", { params: { path: { entranceId: values.entrance } }, body }));
  if (!answer) return { values, refused: unknownOutcome("вписването на назначаването") };
  if (!answer.data) return { values, refused: assignRefused(answer) };
  return { done: { assignmentId: answer.data.assignmentId } };
}

/** Rule: PM-PMC-007 — an assignment's end, recorded once. */
// Rule: PM-PMC-007
export async function endAssignment(_: StaffState<{ assignmentId: string }>, form: FormData): Promise<StaffState<{ assignmentId: string }>> {
  const values = fields(form, ["entrance", "assignment", "on", "ref"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = endOf({ assignment: values.assignment, on: values.on, ref: values.ref });
  if ("refused" in typed) return { values, refused: typed.refused };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/staff-assignments/{assignmentId}/end", {
    params: { path: { entranceId: values.entrance, assignmentId: typed.assignmentId } }, body: { on: typed.on, reference: typed.reference },
  }));
  if (!answer) return { values, refused: unknownOutcome("приключването на назначаването") };
  if (!answer.data) return { values, refused: endAssignmentRefused(answer) };
  return { done: { assignmentId: answer.data.assignmentId } };
}

/** Rule: PM-PMC-005 — a new checklist of delegated powers under the firm's mandate; a change is a new list from a later day. */
// Rule: PM-PMC-005, PM-PMC-017
export async function recordPowers(_: StaffState<{ inForceFrom: string }>, form: FormData): Promise<StaffState<{ inForceFrom: string }>> {
  const values = fields(form, ["entrance", "mandate", "from", "powers", "none", "decision"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = checklistOf({ mandate: values.mandate, from: values.from, powers: values.powers, none: values.none === "on", decision: values.decision });
  if ("refused" in typed) return { values, refused: typed.refused };
  const { mandateId, ...body } = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/delegated-powers", {
    params: { path: { entranceId: values.entrance, mandateId } }, body,
  }));
  if (!answer) return { values, refused: unknownOutcome("вписването на списъка") };
  if (!answer.data) return { values, refused: checklistRefused(answer) };
  return { done: { inForceFrom: answer.data.inForceFrom } };
}

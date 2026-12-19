"use server";

import { randomUUID } from "node:crypto";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { courtActOf } from "@/lib/assemblyRecords";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

/** What the court-act form holds after a refusal: the API's words, and the key to send again under. */
export type CourtActState = { refused?: string; key?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * A court's act entered against a decision's execution task (WEB-108). Rule: PM-GA-024 — a challenge alone does not
 * pause the execution clock, a stay does and its lifting resumes it: the API decides, and the person is taken back to
 * the task as the API reads it. Rule: PM-SEC-001 — who may enter one is the API's, its refusal shown in its words.
 * Rule: PM-SYS-014 — one key per form: a refusal mints another, a lost answer or a 5xx keeps it, so a resend is the same act.
 */
// Rule: PM-GA-024, PM-SEC-001, PM-SYS-014
export async function enterCourtAct(_: CourtActState, form: FormData): Promise<CourtActState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, taskId, key] = [text("entrance"), text("task"), text("key")];
  if (!UUID.test(entranceId) || !UUID.test(taskId) || !UUID.test(key)) return { refused: "Задачата не е посочена.", key: randomUUID() };
  const act = courtActOf({ kind: text("kind"), actedOn: text("actedOn"), court: text("court"), caseNumber: text("caseNumber"), lifts: text("lifts") });
  if ("refused" in act) return { refused: act.refused, key };
  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/execution-tasks/{taskId}/court-acts", { params: { path: { entranceId, taskId }, header: { "Idempotency-Key": key } }, body: act.body }),
  );
  if (!answer) return { refused: unknownOutcome("вписването на съдебния акт"), key };
  if (!answer.data) return { refused: undoneBy(answer, "впишете съдебния акт"), key: answer.response.status < 500 ? randomUUID() : key };
  redirect(`/entrance/execution?entrance=${entranceId}`);
}

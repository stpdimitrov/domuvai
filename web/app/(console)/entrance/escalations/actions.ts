"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

// Rule: PM-AI-014
export async function markSeen(_: FormState, form: FormData): Promise<FormState> {
  const entranceId = String(form.get("entrance") ?? "");
  const noticeId = String(form.get("notice") ?? "");
  const answer = await reach(() => api.POST("/api/compliance/entrances/{entranceId}/notices/{noticeId}/seen", { params: { path: { entranceId, noticeId } } }));
  if (!answer?.data) return { refused: answer ? undoneBy(answer, "отбележите известието като видяно") : unknownOutcome("отбелязването") };
  redirect(`/entrance/escalations?entrance=${encodeURIComponent(entranceId)}&done=1`);
}

const back = (entranceId: string) => `/entrance/escalations?entrance=${encodeURIComponent(entranceId)}&done=1`;

// Rule: PM-AI-011
export async function markRead(_: FormState, form: FormData): Promise<FormState> {
  const entranceId = String(form.get("entrance") ?? "");
  const escalationId = String(form.get("escalation") ?? "");
  const answer = await reach(() => api.POST("/api/agent/entrances/{entranceId}/escalations/{escalationId}/read", { params: { path: { entranceId, escalationId } } }));
  if (!answer?.data) return { refused: answer ? undoneBy(answer, "отбележите въпроса като прочетен") : unknownOutcome("отбелязването") };
  redirect(back(entranceId));
}

/** The reason goes as typed: an empty or too long one is the API's refusal. */
// Rule: PM-AI-011
export async function closeEscalation(_: FormState, form: FormData): Promise<FormState> {
  const entranceId = String(form.get("entrance") ?? "");
  const escalationId = String(form.get("escalation") ?? "");
  const reason = String(form.get("reason") ?? "");
  const answer = await reach(() => api.POST("/api/agent/entrances/{entranceId}/escalations/{escalationId}/close", { params: { path: { entranceId, escalationId } }, body: { reason } }));
  if (!answer?.data) return { input: { reason }, refused: answer ? undoneBy(answer, "затворите въпроса") : unknownOutcome("затварянето") };
  redirect(back(entranceId));
}

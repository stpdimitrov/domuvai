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

"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { answerOf, breachOf, reportOf, requestOf } from "@/lib/personalData";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const PAGE = "/entrance/personal-data";

const inputOf = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

/** Back to the page on success; otherwise the form as typed and the API's words. */
function outcome(input: Record<string, string>, answer: { data?: unknown; error?: unknown; response: { status: number } } | null, act: string, what: string): FormState {
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  redirect(`${PAGE}?entrance=${encodeURIComponent(input.entrance ?? "")}&done=1`);
}

// Rule: PM-SEC-007
export async function recordRequest(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const body = requestOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/policy/entrances/{entranceId}/subject-requests", { params: { path: { entranceId: input.entrance ?? "" } }, body }));
  return outcome(input, answer, "запишете искането", "записването на искането");
}

// Rule: PM-SEC-007
export async function answerRequest(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const body = answerOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const path = { entranceId: input.entrance ?? "", requestId: input.requestId ?? "" };
  const answer = await reach(() => api.POST("/api/policy/entrances/{entranceId}/subject-requests/{requestId}/answer", { params: { path }, body }));
  return outcome(input, answer, "запишете отговора", "записването на отговора");
}

// Rule: PM-SEC-008
export async function recordBreach(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const body = breachOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/policy/entrances/{entranceId}/breaches", { params: { path: { entranceId: input.entrance ?? "" } }, body }));
  return outcome(input, answer, "запишете нарушението", "записването на нарушението");
}

// Rule: PM-SEC-008
export async function reportBreach(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const body = reportOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const path = { entranceId: input.entrance ?? "", incidentId: input.incidentId ?? "" };
  const answer = await reach(() => api.POST("/api/policy/entrances/{entranceId}/breaches/{incidentId}/report", { params: { path }, body }));
  return outcome(input, answer, "запишете докладването", "записването на докладването");
}

"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { acknowledgementOf, applicationOf } from "@/lib/registers";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

/** What a form holds after a refusal: the form as typed, and the API's words. */
export type FormState = { refused?: string; input?: Record<string, string> };

const typedIn = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
const page = (entranceId: string, done: string) => `/entrance/containers?entrance=${encodeURIComponent(entranceId)}&done=${done}`;

/**
 * An application for waste containers recorded (WEB-114). Rule: PM-REG-007 — under a cited GA decision; whether it is in
 * force and who may record (PM-SEC-001) are the API's, shown in its words. Kept for good.
 */
// Rule: PM-REG-007, PM-SEC-001
export async function fileApplication(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  const entranceId = input.entrance ?? "";
  const body = applicationOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/container-applications", { params: { path: { entranceId } }, body }));
  if (answer?.data) redirect(page(entranceId, "filed"));
  return { input, refused: answer ? undoneBy(answer, "запишете заявлението") : unknownOutcome("записването на заявлението") };
}

/** The municipality's acknowledgement entered, once. */
// Rule: PM-REG-007, PM-SEC-001
export async function acknowledge(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  const entranceId = input.entrance ?? "";
  const applicationId = input.application ?? "";
  const body = acknowledgementOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/container-applications/{applicationId}/acknowledgement",
    { params: { path: { entranceId, applicationId } }, body }));
  if (answer?.data) redirect(page(entranceId, "acknowledged"));
  return { input, refused: answer ? undoneBy(answer, "впишете потвърждението") : unknownOutcome("вписването на потвърждението") };
}

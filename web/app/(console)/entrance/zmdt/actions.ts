"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { adoptionOf } from "@/lib/registers";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

/** What a form holds after a refusal: the form as typed, and the API's words. */
export type FormState = { refused?: string; input?: Record<string, string> };

/**
 * The statement recorded as adopted (WEB-114). Rule: PM-REG-006 — the GA's decision is cited; whether it is in force of
 * this entrance, and who may record (PM-SEC-001), are the API's, shown in its words. It is kept for good.
 */
// Rule: PM-REG-006, PM-SEC-001
export async function adoptStatement(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const entranceId = input.entrance ?? "";
  const body = adoptionOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/zmdt-statements", { params: { path: { entranceId } }, body }));
  if (answer?.data) redirect(`/entrance/zmdt?entrance=${encodeURIComponent(entranceId)}&year=${answer.data.year}&done=adopted`);
  return { input, refused: answer ? undoneBy(answer, "запишете приетата справка") : unknownOutcome("записването на справката") };
}

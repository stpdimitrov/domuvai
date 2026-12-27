"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { partOf } from "@/lib/commonParts";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const inputOf = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

/** Back to the page on success; otherwise the form as typed and the API's words. */
function outcome(input: Record<string, string>, answer: { data?: unknown; error?: unknown; response: { status: number } } | null, act: string, what: string): FormState {
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  redirect(`/entrance/common-parts?entrance=${encodeURIComponent(input.entrance ?? "")}&done=1`);
}

// Rule: PM-ORG-008
export async function addPart(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/common-parts", { params: { path: { entranceId: input.entrance ?? "" } }, body: partOf(input) }));
  return outcome(input, answer, "впишете обща част", "вписването на общата част");
}

// Rule: PM-ORG-008
export async function seedParts(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/common-parts/seed", { params: { path: { entranceId: input.entrance ?? "" } }, body: { structureType: input.structureType ?? "" } }));
  return outcome(input, answer, "попълните регистъра", "попълването на регистъра");
}

/** A new entry after the part's entry in force: its particulars restated. The one before is kept (PM-SEC-004). */
// Rule: PM-ORG-008, PM-SEC-004
export async function correctPart(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const path = { entranceId: input.entrance ?? "", partId: input.part ?? "" };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/common-parts/{partId}/entries", { params: { path }, body: partOf(input) }));
  return outcome(input, answer, "поправите общата част", "поправката");
}

// Rule: PM-ORG-008, PM-SEC-004
export async function withdrawPart(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const path = { entranceId: input.entrance ?? "", partId: input.part ?? "" };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/common-parts/{partId}/entries", { params: { path }, body: { withdrawn: true } }));
  return outcome(input, answer, "извадите общата част от регистъра", "изваждането от регистъра");
}

"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { agreementOf, facilityOf } from "@/lib/sharedFacilities";
import type { FormState } from "@/app/(console)/ActForm";

type Answer = { data?: unknown; error?: unknown; response: Response };

const read = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

/** One write: redirected to the screen when taken; otherwise the API's words, the form kept. */
async function asked(input: Record<string, string>, call: () => Promise<Answer>, act: string, what: string): Promise<FormState> {
  const answer = await reach(call);
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  redirect(`/entrance/shared-facilities?entrance=${encodeURIComponent(input.entrance ?? "")}&done=1`);
}

// Rule: PM-MNT-010, PM-ORG-010, PM-SEC-001
export async function recordFacility(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const body = facilityOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/shared-facilities", { params: { path: { entranceId: input.entrance } }, body }),
    "впишете общото съоръжение", "вписването на съоръжението");
}

// Rule: PM-ORG-010, PM-SEC-001
export async function recordAgreement(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const body = agreementOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/shared-facilities/{facilityId}/agreements", { params: { path: { entranceId: input.entrance, facilityId: input.facility } }, body }),
    "впишете споразумението", "вписването на споразумението");
}

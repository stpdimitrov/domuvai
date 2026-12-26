"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { assetOf, contractOf, inspectionOf, profileOf } from "@/lib/assets";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";
import { certificateOf } from "../certificates";

type Answer = { data?: unknown; error?: unknown; response: Response };

const read = (form: FormData) => {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  return { input, entranceId: input.entrance ?? "", assetId: input.asset ?? "" };
};

/** One write: redirected to the screen when taken; otherwise the API's words, the form kept. */
async function asked(input: Record<string, string>, call: () => Promise<Answer>, act: string, what: string): Promise<FormState> {
  const answer = await reach(call);
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  redirect(`/entrance/assets?entrance=${encodeURIComponent(input.entrance ?? "")}&done=1`);
}

// Rule: PM-MNT-009, PM-SEC-001
export async function register(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = assetOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/assets", { params: { path: { entranceId } }, body }),
    "впишете съоръжение", "вписването на съоръжението");
}

// Rule: PM-MNT-010, PM-SEC-001
export async function recordProfile(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = profileOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/assets/profile", { params: { path: { entranceId } }, body }),
    "впишете профила на сградата", "вписването на профила");
}

// Rule: PM-MNT-007, PM-SEC-001
export async function recordContract(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, assetId } = read(form);
  const body = contractOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/assets/{assetId}/contracts", { params: { path: { entranceId, assetId } }, body }),
    "впишете договор", "вписването на договора");
}

// Rule: PM-MNT-006, PM-MNT-007, PM-MNT-009, PM-SEC-001
export async function recordInspection(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, assetId } = read(form);
  const checked = inspectionOf(input, "");               // nothing is uploaded for a form that would not be sent
  if ("refused" in checked) return { input, refused: checked.refused };
  const document = await certificateOf(entranceId, input, form, "/entrance/assets");
  if ("refused" in document) return { input, refused: document.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/assets/{assetId}/inspections", { params: { path: { entranceId, assetId } }, body: { ...checked, documentId: document.id } }),
    "впишете проверка", "вписването на проверката");
}

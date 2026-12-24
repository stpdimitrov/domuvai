"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { conversionOf, slaOf, triageOf } from "@/lib/maintenance";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

type Answer = { data?: unknown; error?: unknown; response: Response };

/** The form's fields, and the ids its hidden ones carry. */
const read = (form: FormData) => {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  return { input, entranceId: input.entrance ?? "", reportId: input.report ?? "" };
};

/** One write: redirected to the screen when taken; otherwise the API's words, the form kept. */
async function asked(input: Record<string, string>, call: () => Promise<Answer>, act: string, what: string): Promise<FormState> {
  const answer = await reach(call);
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, act) : unknownOutcome(what) };
  redirect(`/entrance/defects?entrance=${encodeURIComponent(input.entrance ?? "")}&done=1`);
}

// Rule: PM-MNT-014, PM-SEC-001
export async function triage(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, reportId } = read(form);
  const body = triageOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/triage", { params: { path: { entranceId, reportId } }, body }),
    "класифицирате сигнала", "класифицирането");
}

// Rule: PM-MNT-001, PM-MNT-014, PM-SEC-001
export async function convert(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, reportId } = read(form);
  const body = conversionOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/work-order", { params: { path: { entranceId, reportId } }, body }),
    "заявите ремонт по сигнала", "заявяването на ремонта");
}

// Rule: PM-MNT-014, PM-SEC-001
export async function resolve(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId, reportId } = read(form);
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/defect-reports/{reportId}/resolution", { params: { path: { entranceId, reportId } } }),
    "отбележите сигнала като отстранен", "отбелязването");
}

// Rule: PM-MNT-014, PM-SEC-001
export async function recordSla(_: FormState, form: FormData): Promise<FormState> {
  const { input, entranceId } = read(form);
  const body = slaOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  return asked(input, () => api.POST("/api/maintenance/entrances/{entranceId}/defect-sla-settings", { params: { path: { entranceId } }, body }),
    "запишете срока", "записването на срока");
}

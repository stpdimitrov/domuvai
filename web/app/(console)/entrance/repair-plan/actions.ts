"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { planOf } from "@/lib/repairAccess";
import type { FormState } from "@/app/(console)/ActForm";

// Rule: PM-MNT-015, PM-SEC-001
export async function adopt(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const entranceId = input.entrance ?? "";
  const body = planOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/repair-plans", { params: { path: { entranceId } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете плана") : unknownOutcome("вписването на плана") };
  redirect(`/entrance/repair-plan?entrance=${encodeURIComponent(entranceId)}&done=1`);
}

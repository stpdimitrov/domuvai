"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { filingOf } from "@/lib/cashboxReport";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

/**
 * The controller's report of a cashbox audit filed (WEB-145). Rule: PM-GOV-007 — completeness is the API's. Rule:
 * PM-GOV-008 — filing is the controller's one write, and who else may file is the API's to say, in its words.
 */
// Rule: PM-GOV-007, PM-GOV-008
export async function fileReport(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const entranceId = input.entrance ?? "";
  const answer = await reach(() =>
    api.POST("/api/compliance/entrances/{entranceId}/cashbox-reports", { params: { path: { entranceId } }, body: filingOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "подадете отчета") : unknownOutcome("подаването на отчета") };
  redirect(`/entrance/cashbox-reports?entrance=${encodeURIComponent(entranceId)}&done=1`);
}

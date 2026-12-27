"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { agreementOf } from "@/lib/providerAgreements";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

// Rule: PM-AI-013
export async function recordAgreement(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const body = agreementOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/agent/provider-agreements", { body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "запишете споразумението") : unknownOutcome("записването на споразумението") };
  redirect("/provider-agreements?done=1");
}

"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { modeOf } from "@/lib/agent";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const PAGE = "/entrance/assistant-mode";

// Rule: PM-AI-013
export async function recordMode(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const entranceId = input.entrance ?? "";
  const body = modeOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/agent/entrances/{entranceId}/processing-mode", { params: { path: { entranceId } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "запишете режима") : unknownOutcome("записването на режима") };
  redirect(`${PAGE}?entrance=${encodeURIComponent(entranceId)}&done=1`);
}

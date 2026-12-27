"use server";

import { randomUUID } from "node:crypto";
import { revalidatePath } from "next/cache";
import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { incomeOf, recordedWords, useOf } from "@/lib/commonIncome";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const typedIn = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

/**
 * The answer to a keyed write: recorded, or refused — nothing stored, so the form comes back under a new key; an answer
 * lost, or a 5xx that may have recorded it, keeps the key, so the same form sent again is the same write.
 */
// Rule: PM-FEE-020
function settled(
  answer: { data?: Schemas["CommonIncomeView"]; error?: unknown; response: { status: number } } | null, input: Record<string, string>, act: string, what: string,
): FormState {
  if (answer?.data) {
    revalidatePath("/entrance/common-income");                             // the list above the forms is read again
    return { said: recordedWords(what, answer.data), input: { entrance: input.entrance, key: randomUUID() } };
  }
  if (!answer || answer.response.status >= 500) return { input, refused: unknownOutcome("записването") };
  return { input: { ...input, key: randomUUID() }, refused: undoneBy(answer, act) };
}

// Rule: PM-FEE-020, PM-SEC-001
export async function recordIncome(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  if (!UUID.test(input.entrance ?? "")) return { input, refused: "Входът не е посочен." };
  const body = incomeOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/common-income", { params: { path: { entranceId: input.entrance }, header: { "Idempotency-Key": input.key ?? "" } }, body }));
  return settled(answer, input, "запишете прихода", "Приходът от");
}

// Rule: PM-FEE-020, PM-SEC-001
export async function recordUse(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  if (!UUID.test(input.entrance ?? "")) return { input, refused: "Входът не е посочен." };
  const body = useOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/common-income/uses", { params: { path: { entranceId: input.entrance }, header: { "Idempotency-Key": input.key ?? "" } }, body }));
  return settled(answer, input, "запишете разхода", "Разходът от");
}

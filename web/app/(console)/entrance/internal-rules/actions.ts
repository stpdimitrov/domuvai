"use server";

import { revalidatePath } from "next/cache";
import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { NOT_KNOWN, recordOf, recordRefused, typedOf, type HouseRulesInput } from "@/lib/houseRules";

/** What the form holds after a submission: the API's refusal in its words, the form as typed, and the version the API answered with. */
export type HouseRulesState = { refused?: string; values?: HouseRulesInput; done?: Schemas["HouseRulesVersion"] };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * A version of the internal rules recorded from the protocol that adopted it (WEB-68). What a version must hold, and
 * that each comes into force on a later day than the last, are the API's (Rule: PM-GOV-017) — so the same form sent
 * twice records one version, the second refused. Only the deployment's administrator may record (Rule: PM-SEC-001):
 * anybody else is shown the API's refusal, the form kept.
 */
// Rule: PM-GOV-017, PM-SEC-001
export async function record(_: HouseRulesState, form: FormData): Promise<HouseRulesState> {
  const entranceId = String(form.get("entrance") ?? "");
  const values = typedOf((name) => form.get(name));
  if (!UUID.test(entranceId)) return { values, refused: "Входът не е посочен." };
  const answer = await reach(() =>
    api.POST("/api/identity/entrances/{entranceId}/internal-rules", { params: { path: { entranceId } }, body: recordOf(values) }),
  );
  if (!answer) return { values, refused: NOT_KNOWN };
  if (!answer.data) return { values, refused: recordRefused(answer) };
  revalidatePath("/entrance/internal-rules");                              // the versions above the form are read again
  return { done: answer.data };
}

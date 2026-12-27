"use server";

import { revalidatePath } from "next/cache";
import type { FormState } from "@/app/(console)/ActForm";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { endingOf, grantOf } from "@/lib/municipalAccess";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const typedIn = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
const day = (iso: string) => iso.split("-").reverse().join(".");

/** The municipality's access granted (WEB-149). Rule: PM-SEC-001 — the manager or the board may; the API's refusal is shown in its words. */
// Rule: PM-SEC-001
export async function grantAccess(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  if (!UUID.test(input.entrance ?? "")) return { input, refused: "Входът не е посочен." };
  const body = grantOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/municipal-access", { params: { path: { entranceId: input.entrance } }, body }));
  // no answer: the access may be recorded — sent again it would be recorded twice
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете достъпа") : unknownOutcome("вписването на достъпа") };
  revalidatePath("/entrance/mandates");                                   // the list of accesses is read again
  return { said: `Достъпът е вписан. Номер на достъпа: ${answer.data.accessId}` };
}

// Rule: PM-SEC-001
export async function endAccess(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  if (!UUID.test(input.entrance ?? "")) return { input, refused: "Входът не е посочен." };
  const ending = endingOf(input);
  if ("refused" in ending) return { input, refused: ending.refused };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/municipal-access/{accessId}/end", {
    params: { path: { entranceId: input.entrance, accessId: ending.accessId } }, body: ending.body,
  }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "приключите достъпа") : unknownOutcome("приключването на достъпа") };
  revalidatePath("/entrance/mandates");
  return { said: `Достъп ${answer.data.accessId} приключва: последният му ден е ${day(answer.data.lastDay)}.` };
}

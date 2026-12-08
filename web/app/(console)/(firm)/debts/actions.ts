"use server";

import { randomUUID } from "node:crypto";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { dunningStepOf, type DunningInput } from "@/lib/dunning";
import { remissionOf, type RemissionInput } from "@/lib/remission";
import { undoneBy } from "@/lib/refusal";

/** What the remission form holds after a refusal: the remission as typed, and the key it was sent with. */
export type RemissionState = { refused?: string; input?: RemissionInput; key?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * A remission the general assembly decided, recorded (WEB-83). Rule: PM-DEBT-010 — against the decision cited; whether
 * its remission mark names the unit (400), its ceiling (409) and the unit's open debt are the API's, and a refusal is
 * shown in its words, the form kept. Rule: PM-SEC-001 — who may record one is the API's (the manager or the board).
 * The Idempotency-Key is minted once per form: a refusal recorded nothing, so the form comes back under a new key; an
 * answer lost keeps the key, so the same form sent again is the same remission, never a second one. The person is
 * taken to the unit's statement, where the remission is shown as one.
 */
// Rule: PM-DEBT-010, PM-SEC-001
export async function recordRemission(_: RemissionState, form: FormData): Promise<RemissionState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, key] = [text("entrance"), text("key")];
  const input: RemissionInput = { unit: text("unit"), amount: text("amount"), decision: text("decision"), valueDate: text("valueDate") };
  if (!UUID.test(entranceId) || !UUID.test(key)) return { input, key: randomUUID(), refused: "Входът не е посочен." };
  const body = remissionOf(input);
  if ("refused" in body) return { input, key: randomUUID(), refused: body.refused };

  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/remissions", { params: { path: { entranceId }, header: { "Idempotency-Key": key } }, body }),
  );
  if (!answer?.data) {
    const lost = "Системата не отговори — не е ясно дали опрощаването е записано. Изпратете формата отново без промяна: със същия ключ то не се записва втори път.";
    return answer && answer.response.status < 500 ? { input, key: randomUUID(), refused: undoneBy(answer, "запишете опрощаването") } : { input, key, refused: lost };
  }
  redirect(`/entrance/statement?entrance=${entranceId}&unit=${answer.data.unitId}&asOf=${answer.data.valueDate}`);
}

/** What the dunning form holds after a refusal: the step as chosen, and the key it was sent with. */
export type DunningState = { refused?: string; input?: DunningInput; key?: string };

/**
 * A dunning step recorded from the debts screen (WEB-89). Rule: PM-DEBT-009 — staged and evidenced: whether the step
 * before it is on record, whether the unit owes on its day, the decision and the document are the API's, and a refusal
 * is shown in its words, the form kept. Rule: PM-SEC-001 — who may record one is the API's (the manager or the board).
 * The Idempotency-Key is minted once per form, as for a remission: a refusal under a new key, an answer lost under the
 * same. The person is taken back to the unit's row, where the step is listed.
 */
// Rule: PM-DEBT-009, PM-SEC-001
export async function recordDunningStep(_: DunningState, form: FormData): Promise<DunningState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, key, asOf] = [text("entrance"), text("key"), text("asOf")];
  const input: DunningInput = { unit: text("unit"), step: text("step"), stepDate: text("stepDate"), decision: text("decision"), document: text("document") };
  if (!UUID.test(entranceId) || !UUID.test(key)) return { input, key: randomUUID(), refused: "Входът не е посочен." };
  const body = dunningStepOf(input);
  if ("refused" in body) return { input, key: randomUUID(), refused: body.refused };

  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/dunning-steps", { params: { path: { entranceId }, header: { "Idempotency-Key": key } }, body }),
  );
  if (!answer?.data) {
    const lost = "Системата не отговори — не е ясно дали стъпката е записана. Изпратете формата отново без промяна: със същия ключ тя не се записва втори път.";
    return answer && answer.response.status < 500 ? { input, key: randomUUID(), refused: undoneBy(answer, "запишете стъпката") } : { input, key, refused: lost };
  }
  const day = /^\d{4}-\d{2}-\d{2}$/.test(asOf) ? `asOf=${asOf}&` : "";
  redirect(`/debts?${day}entrance=${entranceId}&dun=${answer.data.unitId}#dun`);
}

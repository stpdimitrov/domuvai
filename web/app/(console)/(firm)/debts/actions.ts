"use server";

import { randomUUID } from "node:crypto";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { packetRequest } from "@/lib/enforcement";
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

/** What the certificate form holds after a refusal: the API's words, and the key the next issue goes under. */
export type CertificateState = { refused?: string; key?: string };

/**
 * A certificate of the unit's outstanding obligations issued from the debts screen (WEB-90). Rule: PM-DEBT-007 — its
 * day, its signatory and its figure are the API's, frozen at issue; a refusal is shown in its words. Rule: PM-SEC-001 —
 * who may issue one is the API's (the manager or the board). The Idempotency-Key is minted once per form, as for a
 * remission: a refusal under a new key, an answer lost under the same, so the form sent again is the same certificate.
 * The person is taken to the certificate as issued, ready to print.
 */
// Rule: PM-DEBT-007, PM-SEC-001
export async function issueCertificate(_: CertificateState, form: FormData): Promise<CertificateState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, unitId, key] = [text("entrance"), text("unit"), text("key")];
  if (!UUID.test(entranceId) || !UUID.test(unitId) || !UUID.test(key)) return { key: randomUUID(), refused: "Входът или обектът не е посочен." };

  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates", { params: { path: { entranceId, unitId }, header: { "Idempotency-Key": key } } }),
  );
  if (!answer?.data) {
    const lost = "Системата не отговори — не е ясно дали удостоверението е издадено. Изпратете формата отново: със същия ключ то не се издава второ.";
    return answer && answer.response.status < 500 ? { key: randomUUID(), refused: undoneBy(answer, "издадете удостоверението") } : { key, refused: lost };
  }
  redirect(`/debts/certificate?entrance=${entranceId}&unit=${unitId}&id=${answer.data.certificateId}`);
}

/** What the чл. 410 form holds after a refusal: the API's words, the decision chosen, and the key the next issue goes under. */
export type PacketState = { refused?: string; decision?: string; key?: string };

/**
 * A чл. 410 ал. 1 т. 1 ГПК application packet issued from the debts screen (WEB-91). Rule: PM-DEBT-003 — under the
 * passed decision chosen; its contents are the API's, frozen at issue. Rule: PM-DEBT-004 — whether the decision has an
 * announcement act, the unit a debtor and a claim is the API's to refuse (409), shown in its words. Rule: PM-SEC-001 —
 * who may issue one is the API's (the manager or the board). The Idempotency-Key is minted once per form, as for a
 * certificate: a refusal under a new key, an answer lost under the same. The person is taken to the packet, printable.
 * Rule: PM-DEBT-012 — a `debtor` in the form asks for the claim against that person alone.
 */
// Rule: PM-DEBT-003, PM-DEBT-004, PM-DEBT-012, PM-SEC-001
export async function issuePacket(_: PacketState, form: FormData): Promise<PacketState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, unitId, key, decisionId] = [text("entrance"), text("unit"), text("key"), text("decision")];
  if (!UUID.test(entranceId) || !UUID.test(unitId) || !UUID.test(key)) return { key: randomUUID(), decision: decisionId, refused: "Входът или обектът не е посочен." };
  if (!decisionId) return { key, refused: "Изберете решението на общото събрание, което длъжникът не изпълнява." };
  const body = packetRequest(decisionId, form.get("debtor"));
  if ("refused" in body) return { key, decision: decisionId, refused: body.refused };

  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets", {
      params: { path: { entranceId, unitId }, header: { "Idempotency-Key": key } }, body,
    }),
  );
  if (!answer?.data) {
    const lost = "Системата не отговори — не е ясно дали пакетът е издаден. Изпратете формата отново: със същия ключ той не се издава втори.";
    return answer && answer.response.status < 500 ? { key: randomUUID(), decision: decisionId, refused: undoneBy(answer, "издадете пакета по чл. 410 ГПК") } : { key, decision: decisionId, refused: lost };
  }
  redirect(`/debts/packet?entrance=${entranceId}&unit=${unitId}&id=${answer.data.packetId}`);
}

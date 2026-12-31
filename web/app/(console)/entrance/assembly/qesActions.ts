"use server";

import { randomUUID } from "node:crypto";
import { api, type Schemas } from "@/lib/api/client";
import { notHeld } from "@/lib/assemblyRecords";
import { reach } from "@/lib/console";
import { partyOptions } from "@/lib/partyOption";
import { recordBody, tooBig, unavailable } from "@/lib/qesBallot";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const FIELDS = ["entrance", "assembly", "item", "ownerPartyId", "choice", "documentRef", "receivedOn"];

/** What a validation hands the record form: the API's view, and exactly what was sent — the signature and the document's hash. */
export type Checked = { view: Schemas["BallotValidationView"]; signature: string; sha256: string; checkId: string; key: string; owner?: string };
export type CheckState = { refused?: string; values?: Record<string, string>; checked?: Checked };
export type QesRecordState = { refused?: string; entered?: boolean; checkId?: string; key?: string };

const read = (form: FormData) => Object.fromEntries(FIELDS.map((n) => { const v = form.get(n); return [n, typeof v === "string" ? v.trim() : ""]; }));
const placed = (v: Record<string, string>) => [v.entrance, v.assembly, v.item, v.ownerPartyId].every((id) => UUID.test(id));

/**
 * The first step of a ballot signed with a qualified electronic signature (Rule: PM-GA-018, PM-SEC-001): the API
 * generates the ballot document for this owner and choice, and validates the signed file against its hash. Nothing is
 * recorded. The signer's name and each verdict are the API's, the owner's name the book's (Rule: PM-BOOK-006, PM-BOOK-007); with no validator configured its 503 is shown verbatim.
 */
// Rule: PM-GA-018
// Rule: PM-SEC-001
// Rule: PM-BOOK-006, PM-BOOK-007
export async function checkBallot(_: CheckState, form: FormData): Promise<CheckState> {
  const values = read(form);
  if (!placed(values)) return { refused: "Посочете идентификатора на собственика, чиято бюлетина вписвате.", values };
  const file = form.get("signed");
  if (!(file instanceof File) || file.size === 0) return { refused: "Прикачете подписания файл.", values };
  const over = tooBig(file.size);
  if (over) return { refused: over, values };
  const path = { entranceId: values.entrance, assemblyId: values.assembly, itemId: values.item };
  const failed = (answer: Parameters<typeof undoneBy>[0] | null | undefined): CheckState => ({
    refused: answer ? unavailable(answer) ?? notHeld(answer) ?? undoneBy(answer, "проверите подписа") : "Системата не отговори на проверката. Нищо не е вписано.",
    values,
  });

  const document = await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots/document",
    { params: { path, query: { ownerPartyId: values.ownerPartyId, choice: values.choice } } }));
  if (!document?.data) return failed(document);
  const [sha256, signature] = [document.data.sha256, Buffer.from(await file.arrayBuffer()).toString("base64")];
  const answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots/validation", {
    params: { path },
    body: { ownerPartyId: values.ownerPartyId, choice: values.choice, documentSha256: sha256, receivedOn: values.receivedOn, qesSignature: signature },
  }));
  if (!answer?.data) return failed(answer);
  // the owner's name beside the certificate's, as the picker labels it on the day the ballot came; unread, the id stands alone
  const owners = await reach(() => api.GET("/api/registry/entrances/{entranceId}/owners", { params: { path: { entranceId: values.entrance }, query: { on: values.receivedOn } } }));
  const owner = partyOptions(owners?.data, "OWN").find((o) => o.partyId === values.ownerPartyId)?.label;
  return { values, checked: { view: answer.data, signature, sha256, checkId: randomUUID(), key: randomUUID(), owner } };
}

/**
 * The second step (Rule: PM-GA-018, PM-SYS-014): the ballot recorded with the signature that was checked, once whoever
 * enters it has ticked that the certificate names the owner. The API validates it again. A refusal entered nothing, so
 * the next try takes a new key; an answer lost keeps it.
 */
// Rule: PM-GA-018
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function recordQesBallot(_: QesRecordState, form: FormData): Promise<QesRecordState> {
  const values = read(form);
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string) : "");
  const [key, checkId, sha256, signature] = ["key", "checkId", "documentSha256", "signature"].map(text);
  if (!placed(values) || !UUID.test(key)) return { refused: "Точката от дневния ред не е посочена.", checkId, key: randomUUID() };
  const ticked = form.get("nameMatch");
  const built = recordBody({ ownerPartyId: values.ownerPartyId, choice: values.choice, documentRef: values.documentRef, receivedOn: values.receivedOn, documentSha256: sha256, signature },
    checkId, typeof ticked === "string" ? ticked : undefined);
  if ("refused" in built) return { refused: built.refused, checkId, key };

  const answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots", {
    params: { path: { entranceId: values.entrance, assemblyId: values.assembly, itemId: values.item }, header: { "Idempotency-Key": key } },
    body: built.body,
  }));
  if (!answer?.data) {
    if (answer && answer.response.status < 500) return { refused: notHeld(answer) ?? undoneBy(answer, "впишете бюлетината"), checkId, key: randomUUID() };
    return { refused: answer ? unavailable(answer) ?? undoneBy(answer, "впишете бюлетината") : unknownOutcome("вписването на бюлетината"), checkId, key };
  }
  return { entered: true, checkId, key: randomUUID() };
}

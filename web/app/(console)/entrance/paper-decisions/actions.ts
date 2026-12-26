"use server";

import { randomUUID } from "node:crypto";
import { revalidatePath } from "next/cache";
import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { FIELDS, itemOf, paperPostingRefused, recordOf, recordRefused, type PaperDecisionInput } from "@/lib/paperDecision";
import { postingOf } from "@/lib/protocol";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { correctionOf } from "@/lib/bookRecords";
import { remissionMarkOf, remitRowsOf } from "@/lib/remission";
import { spendingOf } from "@/lib/spending";

/** What the form holds after a submission: the API's refusal in its words, the form as typed, and the record the API answered with. */
export type PaperDecisionState = { refused?: string; values?: Partial<PaperDecisionInput> & Record<string, string>; done?: Schemas["PaperDecisionView"]; key?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * A decision recorded from its paper protocol (WEB-54). Rule: PM-GA-022, PM-DOC-007 — all five fields are the API's to
 * require, the paper's location and custodian among them. Rule: PM-SEC-001 — only the deployment's administrator may:
 * anybody else is shown the API's refusal, the form kept. The record is shown from the POST's answer: the list on the
 * page is refused to the administrator.
 * Rule: PM-SYS-014 — the record carries an Idempotency-Key minted once per form: a refusal recorded nothing, so the form
 * comes back under a new key; an answer lost, or a 5xx, keeps the key, so the same form sent again is the same record,
 * never a second. A record made renews it, so the next one typed is another. A page reloaded mints a new key.
 * Rule: PM-FUND-006 — the record may carry a fund spending mark, its ceiling typed in euros and sent as minor units; one
 * the web cannot send (a ceiling with no purpose, not an amount) is refused before the call, the key kept.
 * Rule: PM-FEE-003, PM-VOTE-004 — and the item type the protocol decides on, with the ideal parts in favour where stated.
 * Rule: PM-DEBT-010 — and a remission mark: the units picked from the book (or typed by id where it cannot be read), each
 * with a ceiling only where one was voted; one the web cannot send is refused before the call the same way.
 */
// Rule: PM-GA-022, PM-DOC-007, PM-SEC-001, PM-SYS-014, PM-FUND-006, PM-DEBT-010, PM-FEE-003, PM-VOTE-004
export async function record(_: PaperDecisionState, form: FormData): Promise<PaperDecisionState> {
  const entranceId = text(form, "entrance");
  const typed = Object.fromEntries(FIELDS.map((name) => [name, text(form, name)])) as PaperDecisionInput;
  const remit = [...form.keys()].filter((n) => n.startsWith("remit"));
  const marked = Object.fromEntries(["itemType", "forParts", "spendingPurpose", "spendingCeiling", ...remit].map((n) => [n, text(form, n)]));
  const values = { ...typed, ...marked };
  const key = text(form, "key");
  if (!UUID.test(entranceId)) return { values, refused: "Входът не е посочен.", key: UUID.test(key) ? key : randomUUID() };
  if (!UUID.test(key)) return { values, refused: "Формата е изтекла — опитайте отново.", key: randomUUID() };
  const stated = itemOf(marked.itemType, marked.forParts);
  if ("refused" in stated) return { values, refused: stated.refused, key };
  const spending = spendingOf(marked.spendingPurpose, marked.spendingCeiling);
  if ("refused" in spending) return { values, refused: spending.refused, key };
  const remission = remissionMarkOf(remitRowsOf((n) => text(form, n)));
  if ("refused" in remission) return { values, refused: remission.refused, key };
  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/paper-decisions", { params: { path: { entranceId }, header: { "Idempotency-Key": key } }, body: { ...recordOf(typed), ...stated, ...(spending.mark && { spending: spending.mark }), ...(remission.mark && { remission: remission.mark }) } }),
  );
  // no answer: the decision may be recorded — and a record is never changed; the same form, sent again, carries the same key
  if (!answer) return { values, refused: unknownOutcome("вписването на решението"), key };
  if (!answer.data) return { values, refused: recordRefused(answer), key: answer.response.status < 500 ? randomUUID() : key };
  return { done: answer.data, key: randomUUID() };
}

export type PaperPostingState = { refused?: string; values?: Record<string, string>; key?: string; posted?: Schemas["ProtocolPostingView"] };

/**
 * Entering the day a paper decision's protocol was posted, and where (WEB-92). Rule: PM-GA-020 — the notice that the
 * minutes were drawn up, at a visible, publicly accessible place: the time to seek annulment runs from it. Who may
 * (the manager, the board, the controller), whether the day is from the protocol's to today, whether one is already
 * entered and the last day to seek annulment are all the API's. Asked here: a day, a place, and that the person
 * confirms them — it is entered once. A refusal is shown in the API's words, the form kept.
 * Rule: PM-SYS-014 — one Idempotency-Key per form: kept when the answer is lost or a 5xx, renewed after a refusal.
 */
// Rule: PM-GA-020, PM-SEC-001, PM-SYS-014
export async function postPaper(_: PaperPostingState, form: FormData): Promise<PaperPostingState> {
  const values = Object.fromEntries(["entrance", "decision", "postedOn", "place"].map((n) => [n, text(form, n)]));
  const key = text(form, "key");
  if (!UUID.test(values.entrance) || !UUID.test(values.decision) || !UUID.test(key)) return { refused: "Решението не е посочено.", values, key: randomUUID() };
  const posting = postingOf({ postedOn: values.postedOn, place: values.place });
  if ("refused" in posting) return { refused: posting.refused, values, key };
  if (form.get("final") !== "on") return { refused: "Потвърдете деня и мястото — обявяването се вписва веднъж.", values, key };
  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/protocol-posting", {
      params: { path: { entranceId: values.entrance, paperDecisionId: values.decision }, header: { "Idempotency-Key": key } },
      body: posting,
    }),
  );
  // no answer, or a 5xx: the posting may be entered — the same form, sent again, carries the same key
  if (!answer) return { refused: unknownOutcome("вписването на обявяването"), values, key };
  if (!answer.data) return { refused: paperPostingRefused(answer), values, key: answer.response.status < 500 ? randomUUID() : key };
  revalidatePath("/entrance/paper-decisions");
  return { posted: answer.data };
}

export type CorrectionState = { refused?: string; values?: Record<string, string>; key?: string; done?: Schemas["PaperDecisionView"] };

/**
 * A mis-recorded paper decision corrected (WEB-108). Rule: PM-SEC-004 — never edited: the API records the decision as it
 * should have read, superseding the old one, which it keeps and marks; the reason is required. Rule: PM-FEE-012 — a
 * tariff or run citing the corrected decision then says so. Rule: PM-SEC-001 — who may correct is the API's, its refusal
 * shown in its words, the form kept. The marks of the record are not carried by this form: the correction is the five fields.
 * Rule: PM-SYS-014 — one key per form, as for a record.
 */
// Rule: PM-SEC-004, PM-FEE-012, PM-SEC-001, PM-SYS-014
export async function correct(_: CorrectionState, form: FormData): Promise<CorrectionState> {
  const typed = Object.fromEntries(FIELDS.map((name) => [name, text(form, name)])) as PaperDecisionInput;
  const values: Record<string, string> = { ...typed, entrance: text(form, "entrance"), decision: text(form, "decision"), reason: text(form, "reason") };
  const key = text(form, "key");
  if (!UUID.test(values.entrance) || !UUID.test(key)) return { refused: "Формата е изтекла — опитайте отново.", values, key: randomUUID() };
  if (!UUID.test(values.decision)) return { refused: "Посочете номера на решението, което се поправя.", values, key };
  const correction = correctionOf(values.reason, typed);
  if ("refused" in correction) return { refused: correction.refused, values, key };
  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/corrections", {
      params: { path: { entranceId: values.entrance, paperDecisionId: values.decision }, header: { "Idempotency-Key": key } },
      body: correction.body,
    }),
  );
  if (!answer) return { refused: unknownOutcome("поправката на решението"), values, key };
  if (!answer.data) return { refused: undoneBy(answer, "поправите решението"), values, key: answer.response.status < 500 ? randomUUID() : key };
  revalidatePath("/entrance/paper-decisions");
  return { done: answer.data, key: randomUUID() };
}

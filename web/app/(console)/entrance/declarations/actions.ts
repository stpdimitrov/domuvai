"use server";

import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { decisionOf, decisionRefused, declarationOf, filingRefused, retentionRefused } from "@/lib/declaration";
import { unknownOutcome } from "@/lib/refusal";

/** What the declaration form holds after a submission: the form as typed, and the API's answer — the declaration as filed, or why not. */
export type DeclarationState = {
  input?: { unit: string; kind: string; declarant: string };
  filed?: { id: string; filedOn: string; templateVersion: string };
  refused?: string;
};

/** What a pending declaration's answer holds after a submission: the reason as typed, and the API's answer — the decision as recorded, or why not. */
export type DecisionState = { reason?: string; decided?: { state: string; decidedOn?: string; reason?: string }; refused?: string };

/** What the retention form holds after a submission: the API's figures, or why not. */
export type RetentionState = {
  applied?: { on: string; householdUnlinked: number; animalPassportsCleared: number; temporaryOccupantsAnonymised: number; contactsCleared: number; contactsUndatable: number };
  refused?: string;
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * A declaration filed for entry in the book (WEB-47). Rule: PM-BOOK-003, PM-BOOK-004 — the date it is filed on and the
 * template it is on are the system's: the form has no date field, and what the API answers is shown. Rule: PM-BOOK-005,
 * PM-SEC-001 — with no declarant named the signed-in person files for themself; naming one is the manager or the board
 * recording it in their name, and whether the person may, and holds the unit, is the API's: a refusal is shown in its
 * words, the form kept.
 */
// Rule: PM-BOOK-003, PM-BOOK-004, PM-BOOK-005, PM-SEC-001
export async function file(_: DeclarationState, form: FormData): Promise<DeclarationState> {
  const entranceId = text(form, "entrance");
  const input = { unit: text(form, "unit"), kind: text(form, "kind"), declarant: text(form, "declarant") };
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  const body = declarationOf(input);
  if ("refused" in body) return { input, refused: body.refused };

  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/book/declarations", { params: { path: { entranceId } }, body }));
  // no answer: the declaration may be filed — sent again it would be filed twice
  if (!answer) return { input, refused: unknownOutcome("подаването на декларацията") };
  return answer.data
    ? { input, filed: { id: answer.data.id, filedOn: answer.data.filedOn, templateVersion: answer.data.templateVersion } }
    : { input, refused: filingRefused(answer) };
}

/**
 * The retention run (WEB-47). Rule: PM-BOOK-010 — personal data past its retention window is anonymised, irreversibly,
 * as of today in Sofia: the web sends no body, computes no window and no date, and shows the figures the API
 * answers. The run is behind an explicit confirmation, checked here too — the form works without a script. Rule:
 * PM-SEC-001 — only the manager and the board may; a refusal is shown in the API's words and nothing said to be done.
 */
// Rule: PM-BOOK-010, PM-SEC-001
export async function applyRetention(_: RetentionState, form: FormData): Promise<RetentionState> {
  const entranceId = text(form, "entrance");
  if (!UUID.test(entranceId)) return { refused: "Входът не е посочен." };
  if (text(form, "confirm") !== "yes") return { refused: "Потвърдете, че разбирате, че заличаването не може да се върне." };

  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/book/retention", { params: { path: { entranceId } } }));
  if (!answer) return { refused: unknownOutcome("заличаването") };
  return answer.data
    ? { applied: {
        on: answer.data.on, householdUnlinked: answer.data.householdUnlinked, animalPassportsCleared: answer.data.animalPassportsCleared,
        temporaryOccupantsAnonymised: answer.data.temporaryOccupantsAnonymised, contactsCleared: answer.data.contactsCleared,
        contactsUndatable: answer.data.contactsUndatable,
      } }
    : { refused: retentionRefused(answer) };
}

/**
 * The manager's or the board's answer to a declaration waiting for approval (WEB-113). Rule: PM-BOOK-009 — approve or
 * reject, with a reason either way; the declaration and the entrance are the page's hidden fields, checked as ids, and
 * whether this person may answer, and whether it is still waiting, is the API's: a 403 or a 409 is shown in its words.
 * Rule: PM-SEC-004 — the answer is recorded once and never changed: the form shows what the API recorded and is gone.
 */
// Rule: PM-BOOK-009, PM-SEC-004, PM-SEC-001
export async function decide(_: DecisionState, form: FormData): Promise<DecisionState> {
  const [entranceId, declarationId] = [text(form, "entrance"), text(form, "declaration")];
  const reason = text(form, "reason");
  if (!UUID.test(entranceId) || !UUID.test(declarationId)) return { reason, refused: "Декларацията не е посочена." };
  const body = decisionOf({ outcome: text(form, "outcome"), reason });
  if ("refused" in body) return { reason, refused: body.refused };

  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/book/declarations/{declarationId}/decision", {
    params: { path: { entranceId, declarationId } }, body,
  }));
  // no answer: the decision may be recorded — sent again it is the API's 409
  if (!answer) return { reason, refused: unknownOutcome("решението по декларацията") };
  return answer.data
    ? { decided: { state: answer.data.state, decidedOn: answer.data.decidedOn, reason: answer.data.reason } }
    : { reason, refused: decisionRefused(answer) };
}

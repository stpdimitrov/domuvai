/**
 * A declaration filed for the book, and the retention run (WEB-47). Pure: no import but `refusal`, so it is tested on
 * Node's own runner. The filing date and the template are the system's (PM-BOOK-003, PM-BOOK-004) and the retention
 * window is the API's (PM-BOOK-010): the web types no date, no number of days and no template, and shows what the API
 * answered.
 */
import { undoneBy } from "./refusal.ts";

/**
 * What a declaration is for — the closed list of the API's `DeclarationKind` (`BookDeclaration.kt`). The spec gives the
 * field as a bare string (the enum is not emitted, ADR-013), so the list is read from the code, not invented here; a
 * kind outside it is the API's 400.
 */
export const KIND: Record<string, string> = { ACQUISITION: "придобиване на собственост или ползване", CHANGE: "промяна на декларирани данни" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The request's `FileDeclarationRequest`: no date goes with it — the system dates it — and `partyId` only when someone is recorded for. */
export type NewDeclaration = { kind: string; unitId: string; partyId?: string };

/**
 * Rule: PM-BOOK-003, PM-BOOK-005 — the declaration as typed. A declarant is named only when the manager or the board
 * records one handed in; left empty, the signed-in person files for themself. Whether that party holds the unit is
 * the API's to say (its 404, in its words); the web checks only that what was typed is an id.
 */
// Rule: PM-BOOK-003, PM-BOOK-005
export function declarationOf(typed: { unit: string; kind: string; declarant: string }): NewDeclaration | { refused: string } {
  const [unit, kind, declarant] = [typed.unit.trim(), typed.kind.trim(), typed.declarant.trim()];
  if (!UUID.test(unit)) return { refused: "Изберете обект." };
  if (!(kind in KIND)) return { refused: kind ? `„${kind}“ не е вид декларация.` : "Изберете за какво е декларацията." };
  if (declarant && !UUID.test(declarant)) return { refused: "Номерът на декларанта не е във вида, в който го дава системата." };
  return { kind, unitId: unit, ...(declarant && { partyId: declarant }) };
}

type Answer = { error?: unknown; response: { status: number } };

/** Rule: PM-SEC-001, PM-BOOK-003 — who may file, or record, is the API's: its refusal and its conflicts, in its words, nothing said to be filed. */
// Rule: PM-SEC-001, PM-BOOK-003
export const filingRefused = (answer: Answer): string => undoneBy(answer, "подавате декларация за книгата");

/** Rule: PM-SEC-001, PM-BOOK-010 — the retention run is the manager's and the board's: a 403 is shown in the API's words, nothing said to be anonymised. */
// Rule: PM-SEC-001, PM-BOOK-010
export const retentionRefused = (answer: Answer): string => undoneBy(answer, "пускате заличаването на данни след срока на съхранение");

/**
 * Rule: PM-BOOK-010 — the parties whose phone or e-mail the run kept because it cannot date them (the API's
 * `contactsUndatable`). Not cleared, and not necessarily former residents: said so, so the figure is not read as done.
 */
// Rule: PM-BOOK-010
export const undatableText = (count: number): string =>
  `Контакти, запазени без дата за изтриване: ${count} лица. Не са заличени, защото не може да им се определи дата; сред тях може да има лица, които никога не са били живущи.`;

/**
 * Where a declaration stands, in the API's `DeclarationState` (`BookDeclaration.kt`; the spec gives a bare string, ADR-013):
 * entered as filed by the manager or the board, waiting for their answer, or answered. A state the web does not know is
 * shown as the API said it, never guessed into one of these.
 */
export const STATE: Record<string, string> = { ENTERED: "вписана", PENDING: "чака одобрение", APPROVED: "вписана", REJECTED: "отказана" };

/** The answers the manager or the board may give, in the API's `DeclarationOutcome`. */
export const OUTCOME: Record<string, string> = { APPROVED: "Одобри", REJECTED: "Откажи" };

/** A declaration as the API lists it (`DeclarationView`): the fields this web reads. */
export type DeclarationRow = { id: string; unitId: string; kind: string; filedOn: string; templateVersion: string; state: string; decidedOn?: string; reason?: string };

/**
 * Rule: PM-BOOK-009 — where a declaration stands, as the API reports it: "чака одобрение" while the manager has not
 * answered, "вписана" once entered, "отказана" with the reason given. The web decides nothing about it.
 */
// Rule: PM-BOOK-009
export const stateText = (d: Pick<DeclarationRow, "state" | "reason">): string => {
  const word = STATE[d.state] ?? d.state;
  return d.state === "REJECTED" && d.reason ? `${word}: ${d.reason}` : word;
};

/**
 * Rule: PM-BOOK-009, PM-SEC-004 — only a declaration waiting for the answer is offered one. One answered, or entered as
 * filed, is shown with what was decided and never offered again: the answer is a record of its own, written once.
 */
// Rule: PM-BOOK-009, PM-SEC-004
export const awaitsAnswer = (d: Pick<DeclarationRow, "state">): boolean => d.state === "PENDING";

/**
 * Rule: PM-BOOK-009 — the manager's answer as typed: approve or reject, and a reason either way. The longest reason
 * the API keeps is the API's to say (its 400, in its words); the web checks only that one is given.
 */
// Rule: PM-BOOK-009
export function decisionOf(typed: { outcome: string; reason: string }): { outcome: string; reason: string } | { refused: string } {
  const [outcome, reason] = [typed.outcome.trim(), typed.reason.trim()];
  if (!(outcome in OUTCOME)) return { refused: "Изберете дали одобрявате, или отказвате декларацията." };
  if (!reason) return { refused: "Напишете причината — тя се пази заедно с решението." };
  return { outcome, reason };
}

/** Rule: PM-SEC-001, PM-BOOK-009 — who may answer is the API's (the manager and the board): its refusal and its 409 (already answered), in its words. */
// Rule: PM-SEC-001, PM-BOOK-009
export const decisionRefused = (answer: Answer): string => undoneBy(answer, "одобрявате или отказвате декларация");

/**
 * Refusals to serve on the board, recorded and listed on the mandates page (WEB-85). Pure: no import but `refusal`, so it is
 * tested on Node's own runner. Who may record one (the deployment's administrator, PM-SEC-001) and whether the day and the
 * party stand are the API's: the web sends the form as typed and shows the API's answer in its words.
 */
import { undoneBy } from "./refusal.ts";

/**
 * Rule: PM-GOV-009 — the statutory grounds, and no other: the closed enum `RefusalGround` in `RefusalToServe.kt`, which the
 * spec also gives as `BoardServiceRefusal.reason`. Said in the statute's words (чл. 20 ЗУЕС).
 */
// Rule: PM-GOV-009
export const GROUND: Record<string, string> = {
  LASTING_ILLNESS: "трайна неспособност поради заболяване",
  PROLONGED_ABSENCE: "продължително отсъствие през годината",
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

/** The request's `RecordRefusal`, as typed — its reason one of the statute's grounds. */
export type NewRefusal = { partyId: string; on: string; protocolRef: string; reason: "LASTING_ILLNESS" | "PROLONGED_ABSENCE" };

/**
 * Rule: PM-GOV-009 — a refusal to serve, as typed: the person, the day, the protocol that took note of it and the ground.
 * Declining requires a reason code: no ground, or any but the statute's two, is refused here and nothing is sent. Whether
 * the day is yet to come and the person is registered are the API's (its 400 in its words).
 */
// Rule: PM-GOV-009
export function refusalOf(t: { party: string; on: string; protocolRef: string; reason: string }): NewRefusal | { refused: string } {
  const [partyId, on, protocolRef, reason] = [t.party.trim(), t.on.trim(), t.protocolRef.trim(), t.reason.trim()];
  if (!UUID.test(partyId)) return { refused: "Посочете номера на лицето, във вида, в който го дава системата." };
  if (!DAY.test(on)) return { refused: on ? `„${on}“ не е дата.` : "Посочете деня на отказа." };
  if (!protocolRef) return { refused: "Посочете протокола, в който е отбелязан отказът." };
  if (!Object.hasOwn(GROUND, reason)) return { refused: reason ? `„${reason}“ не е законово основание за отказ (PM-GOV-009).` : "Изберете основанието за отказа — отказ без законово основание не се вписва (PM-GOV-009)." };
  return { partyId, on, protocolRef, reason: reason as NewRefusal["reason"] };
}

/** Rule: PM-GOV-009 — a listed refusal's ground in words; a code the web does not know is shown as the API sent it. */
// Rule: PM-GOV-009
export const groundWords = (reason: string): string => GROUND[reason] ?? reason;

type Answer = { error?: unknown; response: { status: number } };

/** Rule: PM-SEC-001 — only the deployment's administrator records a refusal: anybody else is the API's 403, in its words, nothing said to be done. */
// Rule: PM-SEC-001, PM-GOV-009
export const refusalRefused = (answer: Answer): string => undoneBy(answer, "впишете отказ");

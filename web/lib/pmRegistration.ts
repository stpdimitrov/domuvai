/**
 * The professional manager's entry in the register kept in the ЕИСЕС (WEB-95, Rule: PM-PMC-001): what the entrance's
 * dashboard says while the API answers that the firm running it has no valid entry, and the entry as typed on the
 * mandates page. Pure: no import but the refusal's words, so it is tested on Node's own runner. Whether a firm runs the
 * entrance, which day it is and whether the entry is still valid are the API's: the web counts no day and checks no
 * number's form — it shows the status as answered and sends the entry as typed.
 */
import { unansweredBy, undoneBy } from "./refusal.ts";

/** The read named as a refusal names it, in the accusative, definite. */
const ENTRY = "вписването на управителя в регистъра";

type Read = { data?: unknown; error?: unknown; response: { status: number } };

/** What the dashboard says: the entry expired (with its number and last day), none recorded, or that it was not read. */
export type Banner = { expired: { registerNo: string; validUntil: string } } | { missing: true } | { failed: string };

/**
 * [read] is the API's standing today (`null`: no answer). No status — no firm's mandate in force, the entrance runs
 * itself — and VALID are no banner. EXPIRED and MISSING block, said as the API says them; any other answer is a failure.
 */
// Rule: PM-PMC-001, PM-SEC-001
export function registrationBanner(read: Read | null): Banner | null {
  const said = read?.data as { pmRegistration?: unknown; entry?: { registerNo?: unknown; validUntil?: unknown } } | undefined;
  if (said && (said.pmRegistration === undefined || said.pmRegistration === null || said.pmRegistration === "VALID")) return null;
  if (said?.pmRegistration === "MISSING") return { missing: true };
  if (said?.pmRegistration === "EXPIRED" && typeof said.entry?.registerNo === "string" && typeof said.entry.validUntil === "string")
    return { expired: { registerNo: said.entry.registerNo, validUntil: said.entry.validUntil } };
  return { failed: unansweredBy(read, ENTRY) };
}

/** The request's `RecordPmRegistration`, as typed, and the firm's mandate it goes on. */
export type NewEntry = { mandateId: string; body: { traderEik?: string; registerNo?: string; validUntil?: string } };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * An entry as typed: the firm's mandate by its id, and the trader's ЕИК, the registration number and its last valid day.
 * Only the mandate's id is checked here, to put it in the path; a field left empty is not sent, so the API refuses it
 * in its words — as it refuses another office's mandate (400 naming PM-PMC-001) and anybody but the administrator.
 */
// Rule: PM-PMC-001
export function entryOf(t: { mandate: string; traderEik: string; registerNo: string; validUntil: string }): NewEntry | { refused: string } {
  const mandateId = t.mandate.trim();
  if (!UUID.test(mandateId)) return { refused: "Посочете номера на мандата на управителя, във вида, в който го дава системата." };
  const typed = { traderEik: t.traderEik.trim(), registerNo: t.registerNo.trim(), validUntil: t.validUntil.trim() };
  return { mandateId, body: Object.fromEntries(Object.entries(typed).filter(([, v]) => v !== "")) };
}

// Rule: PM-PMC-001, PM-SEC-001
export const entryRefused = (answer: Parameters<typeof undoneBy>[0]): string => undoneBy(answer, "впишете управителя в регистъра");

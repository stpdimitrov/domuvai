/**
 * The building's identifiers and a party's contacts as a municipal filing reads them (WEB-109). Pure: no import but
 * `refusal`, so it is tested on Node's own runner. Each PUT is the whole entry: a field left blank is sent as not known,
 * and the API keeps every entry as a new row of its history (PM-SEC-004). How long a text may be is the API's.
 */
import { undoneBy } from "./refusal.ts";

export type IdentifiersInput = { cadastralId: string; eisCode: string };
export type ContactInput = { party: string; phone: string; email: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const given = <K extends string>(key: K, value: string): Partial<Record<K, string>> => (value.trim() ? ({ [key]: value.trim() } as Record<K, string>) : {});

/**
 * Rule: PM-REG-003 — the building identifier the filing must carry: the cadastral identifier and the code in the
 * unified construction register, each trimmed, a blank one left out (not known). Both blank is refused here: it would
 * clear what is recorded without a word typed.
 */
// Rule: PM-REG-003
export function identifiersOf(input: IdentifiersInput): { body: { cadastralId?: string; eisCode?: string } } | { refused: string } {
  const body = { ...given("cadastralId", input.cadastralId), ...given("eisCode", input.eisCode) };
  return Object.keys(body).length ? { body } : { refused: "Въведете кадастралния идентификатор, кода в единния строителен регистър или двете." };
}

/**
 * Rule: PM-REG-003 — a management-body member's contacts for the filing: the party chosen from the book just read,
 * its phone and e-mail trimmed, a blank one left out. Rule: PM-BOOK-011 — only the two contacts are sent, and nothing
 * else of the party.
 */
// Rule: PM-REG-003, PM-BOOK-011
export function contactOf(input: ContactInput): { party: string; body: { phone?: string; email?: string } } | { refused: string } {
  if (!UUID.test(input.party.trim())) return { refused: "Изберете лице от книгата." };
  const body = { ...given("phone", input.phone), ...given("email", input.email) };
  return Object.keys(body).length ? { party: input.party.trim(), body } : { refused: "Въведете телефон, имейл или двете." };
}

/**
 * Rule: PM-BOOK-011 — what the form says once the API kept the contacts, from its answer: which of the two now stand,
 * naming neither the phone nor the e-mail, so the page repeats no contact back. One left blank is not recorded any more.
 */
// Rule: PM-BOOK-011
export const contactEntered = (kept: { phone?: string | null; email?: string | null }): string =>
  `Записано. Телефон: ${kept.phone ? "вписан" : "няма"} · имейл: ${kept.email ? "вписан" : "няма"}. Предишното вписване остава в историята.`;

/** Rule: PM-REG-003 — the building's identifiers as the API now keeps them (no personal data: said as kept). */
// Rule: PM-REG-003
export const identifiersEntered = (kept: { cadastralId?: string | null; eisCode?: string | null }): string =>
  `Записано. Кадастрален идентификатор: ${kept.cadastralId || "няма"} · код в единния строителен регистър: ${kept.eisCode || "няма"}.`;

/** Rule: PM-SEC-001 — who may enter them is the API's (the manager or the board): its 403, 400 and 404 in its words. */
// Rule: PM-SEC-001
export const particularsRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undoneBy(answer, "впишете тези данни");

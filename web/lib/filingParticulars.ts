/**
 * The building's identifiers and a party's contacts as a municipal filing reads them (WEB-109). Pure: no import but
 * `refusal`, so it is tested on Node's own runner. A field left blank is not sent: of the
 * identifiers the API keeps what stands, of the contacts the PUT is the whole entry. The API keeps every entry as a new
 * row of its history (PM-SEC-004). How long a text may be is the API's.
 */
import { undoneBy } from "./refusal.ts";

export type IdentifiersInput = { cadastralId: string; eisCode: string; municipalityCode: string };
export type ContactInput = { party: string; phone: string; email: string };

/** The form of an EKATTE municipality code, as the API takes it — no legal number. Rule: PM-REG-006 */
const MUNICIPALITY_CODE = /^[A-Z]{3}[0-9]{2}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const given = <K extends string>(key: K, value: string): Partial<Record<K, string>> => (value.trim() ? ({ [key]: value.trim() } as Record<K, string>) : {});

/**
 * Rule: PM-REG-003 — the building identifier the filing must carry: the cadastral identifier and the code in the
 * unified construction register. Rule: PM-REG-006 — the entrance's municipality code, which sets the ЗМДТ due day; any
 * other form than the API's is refused here. Each trimmed, a blank one left out (what stands is kept). All blank is
 * refused: there is nothing to record.
 */
// Rule: PM-REG-003, PM-REG-006
export function identifiersOf(input: IdentifiersInput): { body: { cadastralId?: string; eisCode?: string; municipalityCode?: string } } | { refused: string } {
  const body = { ...given("cadastralId", input.cadastralId), ...given("eisCode", input.eisCode), ...given("municipalityCode", input.municipalityCode) };
  if (body.municipalityCode && !MUNICIPALITY_CODE.test(body.municipalityCode))
    return { refused: "Кодът на общината по ЕКАТТЕ е три главни латински букви и две цифри, например SOF46." };
  return Object.keys(body).length ? { body } : { refused: "Въведете кадастралния идентификатор, кода в единния строителен регистър или кода на общината." };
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

/** Rule: PM-REG-003, PM-REG-006 — the identifiers as the API now keeps them (no personal data: said as kept). */
// Rule: PM-REG-003, PM-REG-006
export const identifiersEntered = (kept: { cadastralId?: string | null; eisCode?: string | null; municipalityCode?: string | null }): string =>
  `Записано. Кадастрален идентификатор: ${kept.cadastralId || "няма"} · код в единния строителен регистър: ${kept.eisCode || "няма"} · код на общината: ${kept.municipalityCode || "няма"}.`;

/** Rule: PM-SEC-001 — who may enter them is the API's (the manager or the board): its 403, 400 and 404 in its words. */
// Rule: PM-SEC-001
export const particularsRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undoneBy(answer, "впишете тези данни");

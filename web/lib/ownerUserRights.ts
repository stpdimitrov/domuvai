/**
 * Agreed owner–user rights in the book (WEB-79). Pure: no import but `book` and `refusal`, so it is tested on Node's
 * own runner. What is entered is the API's (PM-BOOK-002): the day agreed, the owner and the user (parties of the
 * entrance, by number), the terms as a short text and an optional document reference, a correction naming the entry it
 * replaces. The web compares no parties and counts no characters — it sends what was chosen and typed and shows what
 * the API answered, a refusal in its words.
 */
import { date } from "./book.ts";
import { undoneBy } from "./refusal.ts";

/** An entry as the book lists it — the schema's `BookOwnerUserRights`. */
export type Rights = {
  entryId: string; agreedOn: string; ownerPartyId: string; ownerName?: string;
  userPartyId: string; userName?: string; terms: string; documentRef?: string;
};

/** The form as typed: the unit, the two parties chosen, the day agreed, the terms, the document ("" = none), the entry it corrects ("" = a new entry). */
export type RightsInput = { unit: string; owner: string; user: string; agreedOn: string; terms: string; documentRef: string; corrects: string };

/** The request's `RecordOwnerUserRights`. */
export type RecordRights = { ownerPartyId: string; userPartyId: string; agreedOn: string; terms: string; documentRef?: string; corrects?: string };

const DAY = /^\d{4}-\d{2}-\d{2}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Rule: PM-BOOK-002 — one entry as chosen and typed, trimmed: the owner, the user, the day agreed and the terms, a
 * document reference and the entry it corrects only when given. A missing field, a text that is not a day or a party
 * not in the system's form is refused here, before any call; whether the two parties are two, are the entrance's, how
 * long the terms may be and whether the corrected entry is the unit's are the API's.
 */
// Rule: PM-BOOK-002
export function rightsOf(input: RightsInput): { body: RecordRights } | { refused: string } {
  const [owner, user, agreedOn, terms, documentRef, corrects] =
    [input.owner, input.user, input.agreedOn, input.terms, input.documentRef, input.corrects].map((v) => v.trim());
  if (!owner) return { refused: "Изберете собственика." };
  if (!user) return { refused: "Изберете ползвателя." };
  if (!UUID.test(owner) || !UUID.test(user)) return { refused: "Страната не е във вида, в който я дава системата." };
  if (!agreedOn) return { refused: "Посочете деня, в който е постигнато съгласието." };
  if (!DAY.test(agreedOn)) return { refused: `„${agreedOn}“ не е дата.` };
  if (!terms) return { refused: "Опишете договорените права." };
  if (corrects && !UUID.test(corrects)) return { refused: "Поправяното вписване не е във вида, в който го дава системата." };
  return { body: { ownerPartyId: owner, userPartyId: user, agreedOn, terms, ...(documentRef && { documentRef }), ...(corrects && { corrects }) } };
}

/**
 * Rule: PM-BOOK-002, PM-BOOK-011 — an entry as the book shows it: who agreed with whom and when, the terms and the
 * document, the fields taken by name, so a field the API might add later is never shown by this line. A party the API
 * names no name for is a dash, never its number.
 */
// Rule: PM-BOOK-002, PM-BOOK-011
export const rightsLine = ({ agreedOn, ownerName, userName, terms, documentRef }: Rights): string =>
  `${ownerName || "—"} → ${userName || "—"} · ${date(agreedOn)} · ${terms}${documentRef ? ` · документ: ${documentRef}` : ""}`;

/** Rule: PM-SEC-001, PM-BOOK-005 — who may enter the book is the API's: its refusal in its words, nothing said to be entered. */
// Rule: PM-SEC-001, PM-BOOK-005
export const rightsRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undoneBy(answer, "вписвате права между собственик и ползвател в книгата");

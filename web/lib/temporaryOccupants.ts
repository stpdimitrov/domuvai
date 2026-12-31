/**
 * A unit's temporary occupants in the book (WEB-77). Pure: no import but `book` and `refusal`, so it is tested on
 * Node's own runner. What is entered is the API's (PM-BOOK-002): a display name and the stay's first and last day, a
 * correction naming the entry it replaces. The web compares no dates and counts no days — it sends what was typed
 * and shows what the API answered, a refusal in its words.
 */
import { date } from "./book.ts";
import { undoneBy } from "./refusal.ts";

/** A temporary occupant as the book lists it — the schema's `BookTemporaryOccupant`. */
export type Occupant = { entryId: string; displayName?: string | null; from: string; to: string };

/** The form as typed: the unit, the name, the stay's days, and the entry it corrects ("" = a new entry). */
export type OccupantInput = { unit: string; displayName: string; from: string; to: string; corrects: string };

/** The request's `RecordTemporaryOccupant`. */
export type RecordOccupant = { displayName: string; from: string; to: string; corrects?: string };

const DAY = /^\d{4}-\d{2}-\d{2}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Rule: PM-BOOK-002 — one entry as typed, trimmed: a name and the stay's two days, and the entry it corrects only when
 * one is chosen. A missing field or a text that is not a day is refused here, before any call; whether the stay ends
 * on or after it began, how long a name may be, and whether the corrected entry is the unit's are the API's.
 */
// Rule: PM-BOOK-002
export function occupantOf(input: OccupantInput): { body: RecordOccupant } | { refused: string } {
  const [displayName, from, to, corrects] = [input.displayName.trim(), input.from.trim(), input.to.trim(), input.corrects.trim()];
  if (!displayName) return { refused: "Посочете името на временния обитател." };
  for (const [day, which] of [[from, "първия"], [to, "последния"]] as const) {
    if (!day) return { refused: `Посочете ${which} ден от престоя.` };
    if (!DAY.test(day)) return { refused: `„${day}“ не е дата.` };
  }
  if (corrects && !UUID.test(corrects)) return { refused: "Поправяното вписване не е във вида, в който го дава системата." };
  return { body: { displayName, from, to, ...(corrects && { corrects }) } };
}

/**
 * Rule: PM-BOOK-002, PM-BOOK-011 — an occupant as the book shows it: the name and the stay's days, the three fields taken
 * by name, so a field the API might add later is never shown by this line.
 */
// Rule: PM-BOOK-002, PM-BOOK-011
// an entry the retention anonymised (PM-BOOK-010) has no name: its days still show
export const occupantLine = ({ displayName, from, to }: Occupant): string => `${displayName ?? "(без вписано име)"} · ${date(from)} – ${date(to)}`;

/** Rule: PM-SEC-001, PM-BOOK-005 — who may enter the book is the API's: its refusal in its words, nothing said to be entered. */
// Rule: PM-SEC-001, PM-BOOK-005
export const occupantRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undoneBy(answer, "вписвате временен обитател в книгата");

/**
 * A credit or debit note as the person typed it, made the API's body, and a note as the statement says it (WEB-129).
 * Pure: imports only `minorOf` and `day`, so it is tested on Node's own runner. Whether the date fits the charge, whether
 * a credit exceeds what stands of the line and what is posted are all the API's.
 */
import { minorOf } from "./money.ts";
import { day } from "./statement.ts";

export type NoteInput = { chargeLineId: string; kind: string; amount: string; valueDate: string; reason: string };
export type NoteBody = { chargeLineId: string; kind: "CREDIT" | "DEBIT"; amountMinor: number; valueDate: string; reason: string };

export const NOTE_KIND: Record<"CREDIT" | "DEBIT", string> = { CREDIT: "Кредитно известие", DEBIT: "Дебитно известие" };

/** Rule: PM-FEE-015 — a correction is a note with its reason; Rule: PM-FEE-016 — euros as typed are integer minor units. */
// Rule: PM-FEE-015, PM-FEE-016
export function noteOf(input: NoteInput): NoteBody | { refused: string } {
  const { chargeLineId, kind, valueDate } = input;
  if (kind !== "CREDIT" && kind !== "DEBIT") return { refused: "Изберете вида на известието — кредитно или дебитно." };
  const amountMinor = minorOf(input.amount);
  if (amountMinor == null) return { refused: `„${input.amount}“ не е сума в евро — например 12 или 12,50.` };
  if (!valueDate) return { refused: "Посочете датата на известието." };
  const reason = input.reason.trim();
  if (!reason) return { refused: "Посочете основанието за известието." };
  return { chargeLineId, kind, amountMinor, valueDate, reason };
}

/** Rule: PM-FEE-015 — one note on a line: its kind, date, sign, amount and reason, the API's figures. */
// Rule: PM-FEE-015
export const noteText = (
  note: { kind: "CREDIT" | "DEBIT"; valueDate: string; amountMinor: number; reason: string },
  money: (minor: number) => string,
) => `${NOTE_KIND[note.kind]} от ${day(note.valueDate)}: ${money(note.kind === "CREDIT" ? -note.amountMinor : note.amountMinor)} — ${note.reason}`;

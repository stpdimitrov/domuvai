import assert from "node:assert/strict";
import { test } from "node:test";
import { noteOf, noteText, type NoteInput } from "./chargeNote.ts";
import { eur } from "./money.ts";

const typed = (p: Partial<NoteInput>): NoteInput =>
  ({ chargeLineId: "l-1", kind: "CREDIT", amount: "12,5", valueDate: "2026-10-28", reason: " грешна идеална част ", ...p });

test("PM-FEE-015 a correction is a note with its kind, line and reason; one without them is refused before any call", () => {
  assert.deepEqual(noteOf(typed({})),
    { chargeLineId: "l-1", kind: "CREDIT", amountMinor: 1250, valueDate: "2026-10-28", reason: "грешна идеална част" });
  assert.equal((noteOf(typed({ kind: "DEBIT" })) as { kind: string }).kind, "DEBIT");
  for (const bad of [{ kind: "" }, { reason: "  " }, { valueDate: "" }]) assert.ok("refused" in noteOf(typed(bad)), JSON.stringify(bad));
});

test("PM-FEE-016 a note's euros are integer minor units; what is not a sum is refused", () => {
  assert.equal((noteOf(typed({ amount: "0.07" })) as { amountMinor: number }).amountMinor, 7);
  for (const amount of ["", "1,234", "-5", "1e3"]) assert.ok("refused" in noteOf(typed({ amount })), amount);
});

test("PM-FEE-015 a note reads with its date, sign, amount and reason", () => {
  const note = { valueDate: "2026-10-28", amountMinor: 1250, reason: "грешка" };
  assert.equal(noteText({ ...note, kind: "CREDIT" }, eur), "Кредитно известие от 28.10.2026: −€12,50 — грешка");
  assert.equal(noteText({ ...note, kind: "DEBIT" }, eur), "Дебитно известие от 28.10.2026: €12,50 — грешка");
});

import assert from "node:assert/strict";
import { test } from "node:test";
import { JOURNAL_SOURCE } from "./accounts.ts";

test("PM-FEE-015 a note's journal is named as a credit or debit note, apart from a charge run and a payment", () => {
  assert.equal(JOURNAL_SOURCE.CHARGE_NOTE, "Кредитно/дебитно известие");
  assert.equal(new Set(Object.values(JOURNAL_SOURCE)).size, Object.keys(JOURNAL_SOURCE).length);
});

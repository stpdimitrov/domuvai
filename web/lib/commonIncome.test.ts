import assert from "node:assert/strict";
import { test } from "node:test";
import { incomeOf, recordedWords, useOf } from "./commonIncome.ts";

test("PM-FEE-020 an income and a use are sent in minor units, with their source or decision; the unspent figure is the API's", () => {
  const typed = { kind: "LETTING", amount: "120,50", valueDate: "2026-02-01", receivedInto: "OPERATING", contractRef: "Д-1", decision: "", other: "" };
  assert.deepEqual(incomeOf(typed), { kind: "LETTING", amountMinor: 12050, valueDate: "2026-02-01", receivedInto: "OPERATING", contractRef: "Д-1", decisionId: undefined });
  assert.ok("refused" in incomeOf({ ...typed, amount: "1.234,5,6" }));
  assert.deepEqual(useOf({ amount: "3", valueDate: "2026-03-01", paidFrom: "CASH", decision: "d1", other: "d2", purpose: "боя" }),
    { amountMinor: 300, valueDate: "2026-03-01", paidFrom: "CASH", decisionId: "d2", purpose: "боя" });
  assert.equal(recordedWords("Приходът от", { id: "i", entranceId: "e", amountMinor: 12050, valueDate: "2026-02-01", basisHash: "h", unspentMinor: 99 }),
    "Приходът от €120,50 е записан. Неизразходвани приходи от общите части: €0,99.");
});

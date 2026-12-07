import assert from "node:assert/strict";
import { test } from "node:test";
import { eur } from "./money.ts";
import { remissionOf, remissionText, type RemissionInput } from "./remission.ts";

const typed = (r: Partial<RemissionInput>): RemissionInput =>
  ({ unit: "u-1", amount: "80", decision: "d-1", valueDate: "2026-12-07", ...r });

test("PM-DEBT-010 a remission is recorded only against the decision it cites, in minor units, never without one", () => {
  assert.deepEqual(remissionOf(typed({})), { unitId: "u-1", amountMinor: 8000, decisionId: "d-1", valueDate: "2026-12-07" });
  assert.equal((remissionOf(typed({ amount: "12,05" })) as { amountMinor: number }).amountMinor, 1205);
  assert.match((remissionOf(typed({ decision: " " })) as { refused: string }).refused, /PM-DEBT-010/);
  for (const amount of ["", "1,234", "-5", "1e3"]) assert.ok("refused" in remissionOf(typed({ amount })), amount);
  assert.ok("refused" in remissionOf(typed({ unit: "" })));
  assert.ok("refused" in remissionOf(typed({ valueDate: "" })));
});

test("PM-DEBT-010 a recorded remission is said as remitted, with its decision — never as a payment", () => {
  const said = remissionText({ valueDate: "2026-12-07", decisionId: "d-1", amountMinor: 8000 }, eur);
  assert.equal(said, "07.12.2026 · опростено €80,00 · по решение d-1");
  assert.doesNotMatch(said, /плат/);
});

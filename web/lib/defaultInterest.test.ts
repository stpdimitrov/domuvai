import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { AWAITING, chargeLines, interestOf, type UnitInterest } from "./defaultInterest.ts";

const answer = (status: number, error: object) => ({ error, response: { status } });

test("PM-DEBT-006 interest recalculates on partial payments: each base the API cut is shown from the day after the due date", () => {
  const charge = { debtDate: "2026-09-01", dueOn: "2026-09-30", unpaidMinor: 400, interestMinor: 9,
    segments: [{ from: "2026-10-01", through: "2026-10-14", baseMinor: 1000, interestMinor: 5 }, { from: "2026-10-15", through: "2026-10-31", baseMinor: 400, interestMinor: 4 }] };
  assert.deepEqual(chargeLines(charge), [
    "Начисление 01.09.2026 · падеж 30.09.2026 · неплатено €4,00 · лихва €0,09",
    "01.10.2026 – 14.10.2026: върху €10,00 → €0,05",
    "15.10.2026 – 31.10.2026: върху €4,00 → €0,04",
  ]);
  const interest: UnitInterest = { on: "2026-10-31", totalMinor: 9, charges: [charge], basisHash: "h", lawVersion: "l", engineVersion: "e" };
  assert.deepEqual(interestOf({ data: interest, response: { status: 200 } }), { kind: "figures", interest });
});

test("PM-DEBT-006 while the law holds no rate, the API's 409 is said as awaiting counsel and no figure — never a zero", () => {
  const awaiting = interestOf(answer(409, { error: "PM-DEBT-006: the statutory default interest rate is awaiting its value — no interest can be computed to 2026-09-30", rule: "PM-DEBT-006" }));
  assert.deepEqual(awaiting, { kind: "awaiting" });
  assert.doesNotMatch(AWAITING, /€|\d+,\d\d/);
  assert.deepEqual(interestOf(answer(403, { error: "PM-SEC-002: not yours" })), { kind: "refused", message: "Нямате право да четете лихвата за забава: PM-SEC-002: not yours" });
  assert.deepEqual(interestOf(answer(409, { error: "something else" })), { kind: "refused", message: "API отказа лихвата за забава: something else" });
  assert.deepEqual(interestOf(null), { kind: "refused", message: "Бекендът не подаде лихвата за забава." });
  // the web holds no rate: no percentage anywhere in the helper or the screen
  const read = (f: string) => readFileSync(new URL(f, import.meta.url), "utf8");
  assert.doesNotMatch(read("./defaultInterest.ts") + read("../app/(console)/entrance/statement/page.tsx"), /\d\s*%|rate\s*[:=]\s*\d/i);
});

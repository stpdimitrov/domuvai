import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { BAD_AMOUNT, centsOf, decodePayment, encodePayment, formKey, initiatedText, outcomeUnknown, PAYMENT_SECONDS, SANDBOX } from "./myPayment.ts";

const U = "11111111-1111-1111-1111-111111111111";
const K = "22222222-2222-2222-2222-222222222222";
const src = (file: string) => readFileSync(new URL(`../app/(resident)/my/statement/[unitId]/${file}`, import.meta.url), "utf8");

test("PM-FEE-016 euros as typed become whole cents exactly, and more than two decimals, zero or negative are refused", () => {
  assert.equal(centsOf("12,50"), 1250);
  assert.equal(centsOf("0.29"), 29);                    // 0.29 * 100 is 28.999999999999996
  assert.equal(centsOf(" 1.1 "), 110);
  assert.equal(centsOf("7"), 700);
  for (const bad of ["1,005", "0", "0,00", "-5", "−5", "1e3", "1 000", "", "abc"]) assert.equal(centsOf(bad), null, bad);
  assert.match(BAD_AMOUNT, /два знака/);
  assert.doesNotMatch(src("actions.ts"), /parseFloat|Number\(|\*\s*100/);
});

test("PM-FEE-016 a double submit carries one Idempotency-Key, and a send with no clear answer keeps it", () => {
  let n = 0;
  const fresh = () => `k${++n}`;
  assert.equal(formKey(null, fresh), "k1");
  assert.equal(formKey({ unit: U, refused: "ne" }, fresh), "k2");                          // refused: nothing was stored
  const unknown = decodePayment(encodePayment({ unit: U, refused: "?", key: K, amount: "12,50" }), U);
  assert.equal(formKey(unknown, fresh), K);
  assert.equal(unknown?.amount, "12,50");                                                  // the same intent, sent again
  assert.deepEqual([null, 500, 503, 400, 403, 409].map(outcomeUnknown), [true, true, true, false, false, false]);
  assert.match(src("Pay.tsx"), /name="key" value=\{formKey\(answer, randomUUID\)\}/);       // one per render
  assert.match(src("actions.ts"), /"Idempotency-Key": key/);
  assert.doesNotMatch(src("actions.ts"), /randomUUID/);                                    // never made at submit
  assert.ok(PAYMENT_SECONDS <= 60);
});

test("PM-FUND-004 the destination is never chosen or typed: only the amount is sent, and the last four are shown", () => {
  assert.deepEqual([...src("Pay.tsx").matchAll(/name="(\w+)"/g)].map((m) => m[1]), ["unit", "key", "amount"]);
  assert.match(src("actions.ts"), /body: \{ amountMinor \}/);
  const said = initiatedText({ intentId: K, amountMinor: 123456, destinationIbanLast4: "4321" });
  assert.match(said, /€1\.234,56/);
  assert.match(said, /завършваща на 4321\. Номер: 22222222-/);
  assert.equal(decodePayment(encodePayment({ unit: U, initiated: { intentId: K, amountMinor: 1, destinationIbanLast4: "BG80BNBG96611020345678" } }), U), null);
});

test("PM-FUND-004 the page says plainly that the payment is a test and no real money moves (ADR-007)", () => {
  assert.match(SANDBOX, /sandbox/);
  assert.match(SANDBOX, /не се превеждат истински пари/);
  assert.match(src("Pay.tsx"), /\{SANDBOX\}/);
  assert.match(initiatedText({ intentId: K, amountMinor: 1, destinationIbanLast4: "4321" }), /^Тестовото плащане/);
});

test("PM-SEC-002 the entrance is the API's own list, and another unit's answer is not shown", () => {
  assert.match(src("actions.ts"), /\/api\/registry\/me\/units/);
  assert.doesNotMatch(src("actions.ts"), /text\(form, "entrance/);
  assert.equal(decodePayment(encodePayment({ unit: K, refused: "ne" }), U), null);
  for (const raw of [undefined, "%", "null", encodePayment({ unit: U })]) assert.equal(decodePayment(raw, U), null);
});

test("PM-SEC-001 who may pay is the API's to say: a refusal is shown in its words, and no role is read here", () => {
  assert.match(src("actions.ts"), /undone\(refused\(r\), /);
  assert.doesNotMatch(src("actions.ts") + src("Pay.tsx"), /titleRole|"OWN"|"USR"|"OCC"/);
  assert.equal(decodePayment(encodePayment({ unit: U, refused: "PM-SEC-002: not permitted" }), U)?.refused, "PM-SEC-002: not permitted");
});

import assert from "node:assert/strict";
import { test } from "node:test";
import { associationOf, associationRead, associationRefused } from "./association.ts";

const answer = (status: number, error?: unknown, data?: unknown) => ({ data, error, response: { status } });
const P1 = "11111111-2222-3333-4444-555555555555";
const P2 = "66666666-7777-8888-9999-000000000000";
const typed = { name: " СС Шипка 14 ", seat: "София", purpose: "саниране", decisionOrder: "мнозинство", agreedOn: "2026-12-01",
  bodies: "Управителен съвет | трима собственици | три години\n\nКонтрольор | един собственик | три години", founders: `${P1}, ${P2}` };

test("PM-GOV-013 the agreement records name, seat, purpose, decision-making order and its bodies' composition and mandate", () => {
  assert.deepEqual(associationOf(typed), {
    name: "СС Шипка 14", seat: "София", purpose: "саниране", decisionOrder: "мнозинство", agreedOn: "2026-12-01",
    bodies: [{ name: "Управителен съвет", composition: "трима собственици", mandate: "три години" }, { name: "Контрольор", composition: "един собственик", mandate: "три години" }],
    founders: [P1, P2],
  });
  assert.ok("refused" in associationOf({ ...typed, bodies: "Управителен съвет | трима" }));
  assert.ok("refused" in associationOf({ ...typed, bodies: "Управителен съвет |  | три години" }));
});

test("PM-GOV-013 an empty field is left for the API to refuse, never filled in", () => {
  assert.deepEqual(associationOf({ name: "", seat: "", purpose: "", decisionOrder: "", agreedOn: "", bodies: "", founders: "" }), {});
});

test("PM-GOV-011 the founders are sent by their ids; the threshold is the API's, its 422 said plainly with its figures", () => {
  assert.ok("refused" in associationOf({ ...typed, founders: `${P1} not-an-id` }));
  const short = associationRefused(answer(422, { error: "the founding owners hold 40.000% of the ideal parts on 2026-12-01, short of the threshold (PM-GOV-011)", rule: "PM-GOV-011" }));
  assert.ok(short.startsWith("Учредителите не притежават") && short.includes("40.000%") && short.includes("PM-GOV-011"));
});

test("PM-GOV-013 an agreement already recorded, or an entrance no association manages, is the API's 409 in plain words", () => {
  assert.ok(associationRefused(answer(409, { error: "the entrance's association agreement is already recorded", rule: "PM-GOV-013" })).startsWith("Споразумението на сдружението вече е вписано"));
  assert.ok(associationRefused(answer(409, { error: "the entrance's management form is GA", rule: "PM-GOV-001" })).startsWith("Входът не се управлява от сдружение"));
  assert.ok(associationRefused(answer(403, { error: "an association's agreement is recorded by the deployment's administrator", rule: "PM-SEC-001" })).startsWith("Нямате право"));
});

test("PM-GOV-013 the agreement is read back as stored; none recorded is the API's 204, a refusal is a failure", () => {
  const stored = { name: "СС", seat: "София", purpose: "п", decisionOrder: "р", agreedOn: "2026-12-01", bodies: [], founders: [{ partyId: P1, idealPartsPct: 12.5 }], foundersPct: 12.5, thresholdPct: 10 };
  assert.deepEqual(associationRead(answer(200, undefined, stored)), { agreement: stored });
  assert.deepEqual(associationRead(answer(204)), { none: true });
  assert.ok("failed" in associationRead(answer(403, { error: "x", rule: "PM-SEC-001" })));
  assert.ok("failed" in associationRead(null));
});

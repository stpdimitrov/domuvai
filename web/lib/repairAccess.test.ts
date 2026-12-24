import assert from "node:assert/strict";
import { test } from "node:test";
import { accessOf, answerOf, escalationOf, planOf } from "./repairAccess.ts";

test("PM-MNT-015 a plan is sent with its decision, years and works, money in minor units", () => {
  const input = { decision: "d1", adoptedOn: "2026-01-05", fromYear: "2026", toYear: "2028", items: "2027; ремонт; необходим; 1200,50; покрив; южен скат" };
  assert.deepEqual(planOf(input), { decisionId: "d1", adoptedOn: "2026-01-05", fromYear: 2026, toYear: 2028,
    items: [{ plannedYear: 2027, works: "REPAIR", worksClass: "NECESSARY", estimateMinor: 120050, commonPart: "покрив; южен скат" }] });
  assert.ok("refused" in planOf({ ...input, decision: "" }));
  assert.ok("refused" in planOf({ ...input, items: "2027; боядисване; необходим; 1; покрив" }));
  assert.ok("refused" in planOf({ ...input, items: "" }));
});

test("PM-MNT-004 a request names the unit, purpose and days; no due day is made up", () => {
  const input = { order: "o1", unit: "u1", purpose: "SURVEY", noticeGivenOn: "2026-01-02", accessOn: "2026-02-01" };
  assert.deepEqual(accessOf(input), { workOrderId: "o1", unitId: "u1", purpose: "SURVEY", noticeGivenOn: "2026-01-02", accessOn: "2026-02-01", answerDueOn: undefined, noticeDocumentId: undefined });
  assert.ok("refused" in accessOf({ ...input, unit: "" }));
});

test("PM-MNT-004 a refusal states its reason, and an escalation says how", () => {
  assert.ok("refused" in answerOf({ answer: "REFUSED", answeredOn: "2026-01-03" }));
  assert.ok("refused" in answerOf({ answer: "GRANTED", answeredOn: "2026-01-03", refusalReason: "не" }));
  assert.deepEqual(answerOf({ answer: "REFUSED", answeredOn: "2026-01-03", refusalReason: "отсъства" }), { answer: "REFUSED", answeredOn: "2026-01-03", refusalReason: "отсъства" });
  assert.ok("refused" in escalationOf({ note: " " }));
});

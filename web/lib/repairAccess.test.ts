import assert from "node:assert/strict";
import { test } from "node:test";
import { accessOf, answerOf, escalationOf, mayorOrderOf, mayorRequestOf, openWorkLine, planOf, summaryItemLine } from "./repairAccess.ts";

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

test("PM-MNT-004 the mayor is asked with the refusal record, its signers and the days; the order with its document", () => {
  const typed = { document: "d", refusalRecordedOn: "2026-12-02", signer1: "a", signer2: " b ", signer3: "", requestedOn: "2026-12-03", requestDocument: "" };
  assert.deepEqual(mayorRequestOf(typed), { refusalRecordDocumentId: "d", refusalRecordedOn: "2026-12-02", signingOwners: ["a", "b"], requestedOn: "2026-12-03", requestDocumentId: undefined });
  assert.ok("refused" in mayorRequestOf({ ...typed, signer1: "", signer2: "" }));
  assert.ok("refused" in mayorRequestOf({ ...typed, document: "" }));
  assert.deepEqual(mayorOrderOf({ orderedOn: "2026-12-20", document: "d" }), { orderedOn: "2026-12-20", documentId: "d" });
  assert.ok("refused" in mayorOrderOf({ orderedOn: "2026-12-20" }));
});

test("PM-ORG-012 the summary's plan items and open works are said as the API gives them", () => {
  assert.equal(openWorkLine({ description: "Покрив", workClass: "URGENT", status: "RAISED", raisedOn: "2026-02-03" }), "Покрив — неотложен, заявена, вдигната на 03.02.2026");
  assert.equal(summaryItemLine({ commonPart: "фасада", works: "REPAIR", worksClass: "NECESSARY", plannedYear: 2027, estimateMinor: 120050 }), "2027 г.: фасада — ремонт, необходим, €1.200,50");
});

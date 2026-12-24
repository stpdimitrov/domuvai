import assert from "node:assert/strict";
import { test } from "node:test";
import { approvalOf, conversionOf, decisionOf, orderOf, quoteOf, slaOf, stepsOf, triageOf } from "./maintenance.ts";

const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";
const order = (approval: string, status: string) =>
  ({ status, route: { approval }, history: [{ status }] }) as unknown as Parameters<typeof stepsOf>[0];

test("PM-MNT-001 no work order or conversion is sent without its class", () => {
  assert.ok("refused" in orderOf({ description: "покрив" }));
  assert.ok("refused" in conversionOf({ workClass: "toString" }));
  assert.deepEqual(orderOf({ workClass: "USEFUL", description: " покрив " }), { workClass: "USEFUL", description: "покрив" });
});

test("PM-MNT-002 a voted-down decision can be named, and an escalated order stays open", () => {
  assert.deepEqual(decisionOf({ decision: "", other: " GA-7 " }), { decisionId: "GA-7" });
  assert.equal(stepsOf(order("ASSEMBLY_CANNOT_REFUSE", "ESCALATED")).decision, true);
});

test("PM-MNT-003 the urgent take is offered only on an order raised under the standing authorisation", () => {
  assert.equal(stepsOf(order("STANDING_AUTHORISATION", "RAISED")).urgent, true);
  assert.equal(stepsOf(order("STANDING_AUTHORISATION", "TAKEN")).urgent, false);
  assert.equal(stepsOf(order("ASSEMBLY_MAJORITY", "RAISED")).urgent, false);
});

test("PM-MNT-013 a quote goes in minor units with its document, and a board approval carries its minutes", () => {
  assert.deepEqual(quoteOf({ contractor: "А", amount: "1200,5", document: ID }), { contractor: "А", amountMinor: 120050, documentId: ID });
  assert.ok("refused" in quoteOf({ contractor: "А", amount: "12" }));
  assert.ok("refused" in approvalOf({ body: "BOARD", quote: ID, reference: "7" }));
  assert.deepEqual(approvalOf({ body: "GENERAL_ASSEMBLY", quote: ID, decision: ID, reference: "7" }), { body: "GENERAL_ASSEMBLY", quoteId: ID, decisionRef: ID });
});

test("PM-MNT-014 the SLA is set per urgency class and a report is triaged to one", () => {
  assert.deepEqual(slaOf({ urgency: "EMERGENCY", days: "0", from: "2026-12-01" }), { urgency: "EMERGENCY", days: 0, effectiveFrom: "2026-12-01" });
  assert.ok("refused" in slaOf({ urgency: "URGENT", days: "", from: "2026-12-01" }));
  assert.ok("refused" in triageOf({}));
});

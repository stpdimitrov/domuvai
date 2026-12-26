import assert from "node:assert/strict";
import { test } from "node:test";
import { assetOf, contractOf, inspectionOf, measuresOf, passportOf, profileOf } from "./assets.ts";

test("PM-MNT-005 each passport measure goes with its deadline and fund estimate in minor units", () => {
  assert.deepEqual(measuresOf("31.12.2027; 1200,50; покрив; улуци\n\n"), [{ dueOn: "2027-12-31", fundEstimateMinor: 120050, description: "покрив; улуци" }]);
  assert.ok("refused" in measuresOf("2027-12-31; ; покрив"));
  assert.ok("refused" in passportOf({ issuedOn: "2026-01-01", issuer: "А" }, "doc"));
});

test("PM-MNT-006 an inspection cites its certificate and sends no next-due day it was not given", () => {
  const typed = { inspectedOn: "2026-12-01", inspector: "Б", outcome: "PASSED", nextDueOn: "" };
  assert.deepEqual(inspectionOf(typed, "doc"), { inspectedOn: "2026-12-01", inspector: "Б", outcome: "PASSED", documentId: "doc", nextDueOn: undefined, kind: undefined });
  assert.equal((inspectionOf({ ...typed, kind: "CHECK" }, "doc") as { kind?: string }).kind, "CHECK");
  assert.ok("refused" in inspectionOf({ ...typed, outcome: "" }, "doc"));
});

test("PM-MNT-007 a lift's contract carries its licence as typed", () => {
  assert.deepEqual(contractOf({ contractor: "В", licence: "Л-1", validFrom: "2026-01-01" }), { contractor: "В", licenceRef: "Л-1", validFrom: "2026-01-01", validUntil: undefined });
  assert.ok("refused" in contractOf({ contractor: "В" }));
});

test("PM-MNT-009 an asset is registered with its type and what it is", () => {
  assert.deepEqual(assetOf({ type: "BOILER", description: " котле " }), { type: "BOILER", description: "котле" });
  assert.ok("refused" in assetOf({ type: "toString", description: "x" }));
});

test("PM-MNT-010 the building profile states all three optional features, an unanswered one is refused", () => {
  assert.deepEqual(profileOf({ playground: "yes", greenArea: "no", parking: "yes" }), { playground: true, greenArea: false, parking: true });
  assert.ok("refused" in profileOf({ playground: "yes", greenArea: "no", parking: "" }));
  assert.ok("refused" in profileOf({ playground: "toString", greenArea: "no", parking: "no" }));
});

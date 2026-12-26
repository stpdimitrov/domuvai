import assert from "node:assert/strict";
import { test } from "node:test";
import { breachOf, docLabel, programmeOf, stageOf, violationOf, violationStepOf } from "./compliance.ts";

test("PM-MNT-011 a violation is sent with its photos, and moves with a day and its protocol", () => {
  const typed = { kind: "SEIZURE_OF_COMMON_PARTS", description: " колела в коридора ", observedOn: "2026-12-01", unit: "" };
  assert.deepEqual(violationOf(typed, ["a"]), { kind: "SEIZURE_OF_COMMON_PARTS", description: "колела в коридора", observedOn: "2026-12-01", unitId: undefined, photoDocumentIds: ["a"] });
  assert.ok("refused" in violationOf(typed, []));
  assert.ok("refused" in violationOf({ ...typed, kind: "NOISE" }, ["a"]));
  assert.deepEqual(violationStepOf({ status: "CONFIRMED", on: "2026-12-02", document: "p", note: "" }),
    { status: "CONFIRMED", on: "2026-12-02", protocolDocumentId: "p", note: undefined });
  assert.ok("refused" in violationStepOf({ status: "CONFIRMED", on: "" }));
});

test("PM-MNT-012 a programme and each of its stages carry their document; the order of stages is the API's", () => {
  const typed = { name: "НПЕЕ", ref: "1", source: "STATE", appliedOn: "2026-12-01", document: "d" };
  assert.deepEqual(programmeOf(typed), { programmeName: "НПЕЕ", programmeRef: "1", source: "STATE", appliedOn: "2026-12-01", documentIds: ["d"] });
  assert.ok("refused" in programmeOf({ ...typed, document: "" }));
  assert.deepEqual(stageOf({ stage: "WORKS", on: "2026-12-05", document: "d", order: "w", note: "" }),
    { stage: "WORKS", on: "2026-12-05", documentIds: ["d"], workOrderIds: ["w"], note: undefined });
  assert.ok("refused" in stageOf({ stage: "WORKS", on: "2026-12-05" }));
});

test("PM-DOC-002 a stored document is named by kind, Sofia day and id", () => {
  assert.equal(docLabel({ kind: "FILING", storedAt: "2026-12-01T23:30:00Z", id: "0123456789" }), "подаден или получен документ · 02.12.2026 · 01234567");
});

test("PM-DOC-004 a constative protocol is sent only with the person, the breach, the time and date and the place", () => {
  const typed = { party: "p", description: " колела ", occurredAt: "2026-12-01T18:30", location: "коридор" };
  assert.deepEqual(breachOf(typed), { partyId: "p", description: "колела", occurredAt: "2026-12-01T16:30:00Z", location: "коридор" });
  for (const missing of ["party", "description", "occurredAt", "location"]) assert.ok("refused" in breachOf({ ...typed, [missing]: "" }), missing);
});

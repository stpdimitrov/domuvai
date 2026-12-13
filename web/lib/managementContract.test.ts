import assert from "node:assert/strict";
import { test } from "node:test";
import { contractLine, contractOf, contractRefused } from "./managementContract.ts";

const answer = (status: number, error?: unknown) => ({ error, response: { status } });
const DOC = "11111111-2222-3333-4444-555555555555";
const OLD = "66666666-7777-8888-9999-000000000000";
const typed = { notaryDeed: " № 12, том III ", deedDate: "2026-11-02", entryReference: "вх. 4521", entryDate: "2026-11-10", document: DOC, supersedes: "" };

test("PM-ORG-006 marking an entrance a closed complex requires an uploaded registered contract: the deed, its day and the stored document", () => {
  assert.deepEqual(contractOf(typed), { notaryDeed: "№ 12, том III", deedDate: "2026-11-02", entryReference: "вх. 4521", entryDate: "2026-11-10", documentId: DOC });
  assert.deepEqual(contractOf({ ...typed, supersedes: OLD }), { ...contractOf(typed), supersedes: OLD });
  assert.ok("refused" in contractOf({ ...typed, document: "" }));
  assert.ok("refused" in contractOf({ ...typed, document: "scan.pdf" }));
  assert.ok("refused" in contractOf({ ...typed, supersedes: "the old one" }));
});

test("PM-ORG-006 an entrance that is not a closed complex, or a stale record, is the API's 409 in plain words", () => {
  assert.ok(contractRefused(answer(409, { error: "PM-ORG-006: a management contract is recorded for a closed complex; entrance x is GA" })).startsWith("Входът не е затворен комплекс"));
  assert.ok(contractRefused(answer(409, { error: "PM-ORG-006: a new record supersedes the latest, none yet" })).startsWith("Междувременно е вписан друг договор"));
  assert.ok(contractRefused(answer(403, { error: "refused", rule: "PM-SEC-001" })).startsWith("Нямате право"));
});

test("PM-ORG-007 the entry reference is stored with its day; one without the other is refused", () => {
  assert.ok("refused" in contractOf({ ...typed, entryDate: "" }));
  assert.ok("refused" in contractOf({ ...typed, entryReference: "" }));
  assert.deepEqual(contractOf({ ...typed, entryReference: "", entryDate: "" }), { notaryDeed: "№ 12, том III", deedDate: "2026-11-02", documentId: DOC });
});

test("PM-ORG-007 a missing entry reference is flagged as not opposable to later buyers", () => {
  const c = { id: OLD, notaryDeed: "№ 12", deedDate: "2026-11-02", documentId: DOC, documentHash: "ab12" };
  assert.ok(contractLine(c).includes("НЕ е вписан в Агенцията по вписванията"));
  assert.ok(contractLine({ ...c, entryReference: "вх. 4521", entryDate: "2026-11-10" }).includes("под № вх. 4521 на 10.11.2026"));
});

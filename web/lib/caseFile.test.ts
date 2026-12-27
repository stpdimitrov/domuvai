import assert from "node:assert/strict";
import { test } from "node:test";
import { exportQuery, mattersOf, packRefusal, readRefusal } from "./caseFile.ts";
import { refused, undone } from "./refusal.ts";

test("PM-DOC-006 the case file is asked for the matter as typed, and each stored matter is offered once", () => {
  assert.deepEqual(exportQuery("ARREARS", " unit:u1 "), { matter: "ARREARS", entityRef: "unit:u1" });
  assert.deepEqual(mattersOf([{ entityRef: "unit:u1" }, { entityRef: "violation:v" }, { entityRef: "unit:u1" }]), ["unit:u1", "violation:v"]);
});

test("PM-DOC-006 a refused export keeps the form and shows the API's words, for its own entrance only", () => {
  const said = "no document of unit:u1 in the entrance: nothing to bundle (PM-DOC-006)";
  const shown = undone(refused({ error: { error: said }, response: { status: 404 } }), "изтеглите преписката");
  const value = packRefusal({ entrance: "e1", matter: "ARREARS", entityRef: "unit:u1", refused: shown });
  assert.ok(readRefusal(value, "e1")?.refused.includes(said));
  assert.equal(readRefusal(value, "e1")?.entityRef, "unit:u1");
  assert.equal(readRefusal(value, "e2"), null);
  assert.equal(readRefusal("garbage", "e1"), null);
});

test("PM-SEC-004 an export refused to anyone who may not read the arrears is shown with its rule", () => {
  const said = "a case file is exported by those who read every document and the arrears of the entrance";
  const shown = undone(refused({ error: { error: said, rule: "PM-SEC-002" }, response: { status: 403 } }), "изтеглите преписката");
  assert.ok(shown.includes(said) && shown.includes("PM-SEC-002"));
});

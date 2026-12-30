import assert from "node:assert/strict";
import { test } from "node:test";
import { declarationOf, yearRow } from "./associationActivity.ts";

test("PM-REG-012 the answer is sent as chosen: the year, yes or no, and the evidence document", () => {
  assert.deepEqual(declarationOf({ year: " 2025 ", answer: "no", document: "d1" }), { year: 2025, beyondPrimaryActivity: false, documentId: "d1" });
  assert.deepEqual(declarationOf({ year: "2025", answer: "yes", document: "d1" }), { year: 2025, beyondPrimaryActivity: true, documentId: "d1" });
});

test("PM-REG-012 what is not typed is not sent, for the API to refuse", () => {
  assert.deepEqual(declarationOf({ year: "лани", answer: "", document: "" }), {});
});

test("PM-REG-012 an exempt year and a year a report may be owed for are shown with the API's status and task", () => {
  const task = { basis: "reporting may be owed" } as never;
  const answer = { beyondPrimary: false, documentId: "d1" } as never;
  assert.deepEqual(yearRow({ year: 2025, status: "EXEMPT", declaration: answer }),
    { year: 2025, title: "2025 · освободена от отчет (чл. 25, ал. 6)", answer: "отговор: няма дейност извън чл. 25, ал. 1", evidence: "d1", task: undefined });
  const open = yearRow({ year: 2024, status: "REPORT_MAY_BE_OWED", task });
  assert.equal(open.title, "2024 · може да се дължи отчет");
  assert.equal(open.answer, "без отговор");
  assert.equal(open.task, "reporting may be owed");
});

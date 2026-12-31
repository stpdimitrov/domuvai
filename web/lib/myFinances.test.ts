import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { accountsRow, vsActualRow } from "./annualAccounts.ts";
import { gapLine } from "./fundPlan.ts";
import { bookRow, snapshotRows, unposted, type BookMonth } from "./monthlyReport.ts";
import { absent, ownerOnly, periodsOf } from "./myFinances.ts";

const page = readFileSync(new URL("../app/(resident)/my/building/[entranceId]/finances/page.tsx", import.meta.url), "utf8");
const figures = (month: string) => ({ month, income: [], expense: [], held: [], incomeMinor: 123456, expenseMinor: 5 });
const read = (status: number) => ({ error: { error: "no" }, response: { status } });

test("PM-SEC-002 only an owner of a unit in this entrance has the finance reads asked", () => {
  assert.equal(ownerOnly([{ entranceId: "e", titleRole: "OWN" }], "e"), null);
  for (const rows of [[], [{ entranceId: "e", titleRole: "USR" }], [{ entranceId: "other", titleRole: "OWN" }]])
    assert.match(ownerOnly(rows, "e")!, /^Нямате право да четете/);
  const gate = page.indexOf("if (refusal) return");
  assert.ok(gate > 0 && page.indexOf("/api/money/") > gate);
  assert.doesNotMatch(page, /issuedBy|api\.(POST|PUT|DELETE|PATCH)|<form|"use client"|new Date|Date\.now/);
});

test("PM-REG-009 the last ended month is read, and a month without a posted report is flagged", () => {
  assert.deepEqual(periodsOf("2026-01-15", {}).month, "2025-12");
  assert.equal(periodsOf("2026-12-31", { month: "2026-12" }).month, "2026-11");
  assert.equal(periodsOf("2026-12-31", { month: "2026-13" }).month, "2026-11");
  assert.equal(absent(read(404), "отчета", "Няма."), "Няма.");
  assert.match(absent(read(403), "отчета", "Няма."), /^Нямате право/);
  const book = [{ figures: figures("2026-10"), posted: false }, { figures: figures("2026-11"), reportId: "r", posted: true }] as BookMonth[];
  assert.deepEqual(unposted(book), ["2026-10"]);
});

test("PM-REG-010 the book is twelve months, each with whether it matches its report", () => {
  const p = periodsOf("2026-12-31", { month: "2026-02" });
  assert.deepEqual([p.from, p.month, p.earlier, p.later], ["2025-03", "2026-02", "2026-01", "2026-03"]);
  assert.equal(bookRow({ figures: figures("2026-02"), reportId: "r", posted: true, matchesReport: false } as BookMonth).matches, "не съвпада с отчета");
});

test("PM-REG-011 the accounts shown are those approved, with the decision cited", () => {
  assert.equal(periodsOf("2026-12-31", {}).accountsYear, 2025);
  assert.equal(accountsRow({ kind: "X", incomeMinor: 100, expenseMinor: 0, expensesRecorded: true }).income, "€1,00");
  assert.match(page, /accounts\.data\.decisionId/);
});

test("PM-FEE-013 budget against actual is shown for the year asked, this one by default", () => {
  assert.equal(periodsOf("2026-12-31", {}).budgetYear, 2026);
  assert.equal(periodsOf("2026-12-31", { year: "2024" }).budgetYear, 2024);
  const row = vsActualRow({ kind: "X", budgetIncomeMinor: 100, actualIncomeMinor: 250, incomeVarianceMinor: 150, budgetExpenseMinor: 0, actualExpenseMinor: 0, expenseVarianceMinor: 0, expensesRecorded: false });
  assert.deepEqual(row.income, { budget: "€1,00", actual: "€2,50", variance: "+€1,50" });
});

test("PM-FUND-011 the funding gap is the API's indicator", () => {
  assert.match(gapLine({ years: [], firstUnderfundedYear: 2028, largestGapMinor: 100 }), /Недостиг от 2028.*€1,00/);
});

test("PM-SYS-012 the report as issued is shown, and each correction beside it", () => {
  const snap = (sequence: number) => ({ snapshotId: `${sequence}`, sequence, issuedOn: "2026-12-01", figures: figures("2026-11"), citedJournals: [] });
  assert.deepEqual(snapshotRows([snap(0), snap(1)] as never).slice(1).map((s) => s.title), ["Корекция № 1"]);
  assert.match(page, /snapshotRows\(snapshots\.data\)\.slice\(1\)/);
});

test("PM-FEE-016 money is formatted from integer minor units, never computed here", () => {
  assert.equal(bookRow({ figures: figures("2026-11"), posted: false } as BookMonth).income, "€1.234,56");
  assert.doesNotMatch(page, /Minor\s*[-+*/]|toFixed|parseFloat/);
});

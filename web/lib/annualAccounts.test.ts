import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { accountsRow, approvalOf, budgetOf, KINDS, NOT_POSTED, vsActualRow, yearOf } from "./annualAccounts.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the rules are quoted in the comments; what is scanned is the code
const [library, page, forms, actions, sidebar] = [
  "./annualAccounts.ts", "../app/(console)/entrance/budget/page.tsx", "../app/(console)/entrance/budget/Forms.tsx",
  "../app/(console)/entrance/budget/actions.ts", "../app/(console)/entrance/EntranceSidebar.tsx",
].map(read);

const fund = {
  kind: "REPAIR_FUND", budgetIncomeMinor: 120_000, actualIncomeMinor: 98_050, incomeVarianceMinor: -21_950,
  budgetExpenseMinor: 50_000, actualExpenseMinor: 61_000, expenseVarianceMinor: 11_000, expensesRecorded: true,
};
const typed = {
  year: "2027", decision: "GA-2026-12-01-3",
  "income-MANAGEMENT": "1200", "expense-MANAGEMENT": "1200,50",
  "income-MAINTENANCE": "600.5", "expense-MAINTENANCE": "0",
  "income-REPAIR_FUND": "2400", "expense-REPAIR_FUND": "0",
};

test("PM-FEE-013 budget vs actual shows each kind's budget, actual and variance in the API's figures, in euro", () => {
  assert.deepEqual(vsActualRow(fund), {
    kind: "фонд „Ремонт“",
    income: { budget: "€1.200,00", actual: "€980,50", variance: "−€219,50" },
    expense: { budget: "€500,00", actual: "€610,00", variance: "+€110,00" },
  });
});

test("PM-FEE-013 a kind whose expenses are not posted yet says so and never shows €0,00 as spent", () => {
  const r = vsActualRow({ ...fund, kind: "MANAGEMENT", actualExpenseMinor: 0, expenseVarianceMinor: -50_000, expensesRecorded: false });
  assert.deepEqual(r.expense, { budget: "€500,00", actual: NOT_POSTED, variance: NOT_POSTED });
  assert.equal(r.income.actual, "€980,50");
});

test("PM-FEE-013 the budget form sends one line per charge kind in minor units, every amount typed, the decision as cited", () => {
  assert.deepEqual(KINDS, ["MANAGEMENT", "MAINTENANCE", "REPAIR_FUND"]);   // the API's charge kinds, one line each
  assert.deepEqual(budgetOf(typed), {
    year: 2027, decisionId: "GA-2026-12-01-3",
    lines: [
      { kind: "MANAGEMENT", incomeMinor: 120_000, expenseMinor: 120_050 },
      { kind: "MAINTENANCE", incomeMinor: 60_050, expenseMinor: 0 },
      { kind: "REPAIR_FUND", incomeMinor: 240_000, expenseMinor: 0 },
    ],
  });
  assert.ok("refused" in budgetOf({ ...typed, "expense-MAINTENANCE": "" }), "a blank is never read as zero");
  assert.ok("refused" in budgetOf({ ...typed, "income-REPAIR_FUND": "12.345" }));
  assert.ok("refused" in budgetOf({ ...typed, decision: " " }), "no budget without a decision");
  assert.ok("refused" in budgetOf({ ...typed, year: "27" }));
});

test("PM-FEE-013 budget vs actual is a first-class screen: in the sidebar, the API's read for the year, a missing budget said so", () => {
  assert.match(sidebar, /href: "\/entrance\/budget"/);
  assert.match(page, /api\.GET\("\/api\/money\/entrances\/\{entranceId\}\/budgets\/\{year\}\/vs-actual"/);
  assert.match(page, /plan\?\.response\.status === 404 && <><div style=\{NOTE\}>Няма приет бюджет за \{year\}\.<\/div><BudgetForm /);
  assert.match(page, /!plan\?\.data && plan\?\.response\.status !== 404 && .*unansweredBy\(plan,/);
  assert.match(actions, /api\.POST\("\/api\/money\/entrances\/\{entranceId\}\/budgets"/);
  assert.equal(yearOf("2025", "2026"), 2025);
  for (const bad of [undefined, "", "25", "2025-01", "0999"]) assert.equal(yearOf(bad, "2026"), 2026);
});

test("PM-REG-011 approved accounts show the frozen figures beside the budget, and a kind not posted is said so", () => {
  assert.deepEqual(accountsRow({ kind: "MAINTENANCE", incomeMinor: 60_050, expenseMinor: 0, expensesRecorded: false, budgetIncomeMinor: 60_000, budgetExpenseMinor: 10_000 }), {
    kind: "поддръжка на общи части", income: "€600,50", expense: NOT_POSTED, budgetIncome: "€600,00", budgetExpense: "€100,00",
  });
  assert.deepEqual(accountsRow({ kind: "REPAIR_FUND", incomeMinor: 1, expenseMinor: 2, expensesRecorded: true }), {
    kind: "фонд „Ремонт“", income: "€0,01", expense: "€0,02", budgetIncome: "—", budgetExpense: "—",
  });
  const asJson = JSON.parse('{"kind":"REPAIR_FUND","incomeMinor":1,"expenseMinor":2,"expensesRecorded":true,"budgetIncomeMinor":null,"budgetExpenseMinor":null}');
  assert.deepEqual([accountsRow(asJson).budgetIncome, accountsRow(asJson).budgetExpense], ["—", "—"]);   // a JSON null is no budget too
});

test("PM-REG-011 approval is recorded as a decision, not a status toggle", () => {
  assert.deepEqual(approvalOf({ year: "2025", decision: "GA-2026-03-12-5" }), { year: 2025, decisionId: "GA-2026-03-12-5" });
  assert.ok("refused" in approvalOf({ year: "2025", decision: "" }));
  assert.match(actions, /api\.POST\("\/api\/money\/entrances\/\{entranceId\}\/annual-accounts"/);
  assert.match(forms, /name="decision"/);
  for (const s of [forms, page, actions].map(code)) assert.doesNotMatch(s, /type="checkbox"|role="switch"|[Tt]oggle|approved: (true|false)|api\.(PUT|PATCH|DELETE)/);
});

test("PM-REG-011 the screen shows the approving decision and warns when the books no longer match the approved accounts", () => {
  assert.match(page, /api\.GET\("\/api\/money\/entrances\/\{entranceId\}\/annual-accounts\/\{year\}"/);
  assert.match(page, /С решение: <code>\{view\.decisionId\}<\/code>/);
  assert.match(page, /\{!view\.matchesLedger && \(\s*<div className="as-refused" role="alert">/);
  assert.match(page, /accounts\?\.response\.status === 404 && .*<AccountsForm /);
  assert.match(page, /!accounts\?\.data && accounts\?\.response\.status !== 404 && .*unansweredBy\(accounts,/);
  for (const s of [library, page].map(code)) assert.doesNotMatch(s, /\.filter\(|\.sort\(|\.reduce\(|Minor\s*[-+]\s*\w+Minor|new Date\(|Date\.now/);
});

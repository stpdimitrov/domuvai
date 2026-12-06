/**
 * What the console says of an entrance's annual budget against its postings, and of the accounts the assembly approved
 * (WEB-76). Pure: types only, so it is tested on Node's own runner. Every figure, every variance, the ended-year check
 * and every refusal are the API's; the web turns typed euros into minor units and shows what it is given.
 */
import type { components } from "./api/schema.d.ts";
import { eur, minorOf } from "./money.ts";
import { STREAMS } from "./tariff.ts";

type VsActualLine = components["schemas"]["BudgetVsActualLine"];
type AccountsLine = components["schemas"]["AccountsLine"];
export type BudgetBody = components["schemas"]["RecordBudget"];
export type ApprovalBody = components["schemas"]["ApproveAccounts"];

/** The charge kinds a budget has one line each for — the tariff's streams, in its order (PM-FEE-013). */
export const KINDS = Object.keys(STREAMS);

/** Said in place of a kind's expense where money posts none of its expenses yet: never shown as €0,00 spent. */
export const NOT_POSTED = "разходите не се осчетоводяват още";

const kindName = (kind: string) => STREAMS[kind] ?? kind;
const signed = (minor: number) => (minor > 0 ? `+${eur(minor)}` : eur(minor));

/** The year asked for when it is a four-digit year, else this one (in Sofia, PM-SYS-004 — the caller's). */
export const yearOf = (asked: string | undefined, thisYear: string): number => Number(/^[1-9]\d{3}$/.test(asked ?? "") ? asked : thisYear);

/** One charge kind's budget against the year's postings, as the API answers it: budget, actual and variance. */
// Rule: PM-FEE-013
export function vsActualRow(l: VsActualLine) {
  return {
    kind: kindName(l.kind),
    income: { budget: eur(l.budgetIncomeMinor), actual: eur(l.actualIncomeMinor), variance: signed(l.incomeVarianceMinor) },
    expense: l.expensesRecorded
      ? { budget: eur(l.budgetExpenseMinor), actual: eur(l.actualExpenseMinor), variance: signed(l.expenseVarianceMinor) }
      : { budget: eur(l.budgetExpenseMinor), actual: NOT_POSTED, variance: NOT_POSTED },
  };
}

/** One charge kind of the accounts the assembly approved, frozen: what came in, what went out, beside the budget if any. */
// Rule: PM-REG-011
export function accountsRow(l: AccountsLine) {
  return {
    kind: kindName(l.kind),
    income: eur(l.incomeMinor),
    expense: l.expensesRecorded ? eur(l.expenseMinor) : NOT_POSTED,
    budgetIncome: l.budgetIncomeMinor == null ? "—" : eur(l.budgetIncomeMinor),
    budgetExpense: l.budgetExpenseMinor == null ? "—" : eur(l.budgetExpenseMinor),
  };
}

const typed = (input: Record<string, string>, name: string) => (input[name] ?? "").trim();

/** The year and the cited decision, as typed: a body only with both; whether the decision passed is the API's. */
// Rule: PM-FEE-013, PM-REG-011
function cited(input: Record<string, string>): { year: number; decisionId: string } | { refused: string } {
  const year = typed(input, "year");
  if (!/^[1-9]\d{3}$/.test(year)) return { refused: "Годината е четири цифри, например 2026." };
  const decisionId = typed(input, "decision");
  if (!decisionId) return { refused: "Посочете решението на общото събрание." };
  return { year: Number(year), decisionId };
}

/** The budget form as typed, to the API's RecordBudget: one line per kind, euros to minor units, every amount typed (a blank is
 * never read as zero); nothing summed here. */
// Rule: PM-FEE-013
export function budgetOf(input: Record<string, string>): BudgetBody | { refused: string } {
  const head = cited(input);
  if ("refused" in head) return head;
  const lines: BudgetBody["lines"] = [];
  for (const kind of KINDS) {
    const incomeMinor = minorOf(typed(input, `income-${kind}`));
    const expenseMinor = minorOf(typed(input, `expense-${kind}`));
    if (incomeMinor === null || expenseMinor === null) return { refused: `Сумите за „${kindName(kind)}“ се попълват в евро, например 1200,50 (нула е 0).` };
    lines.push({ kind, incomeMinor, expenseMinor });
  }
  return { ...head, lines };
}

/** The approval form as typed, to the API's ApproveAccounts: the year and the decision that approved its accounts. */
// Rule: PM-REG-011
export function approvalOf(input: Record<string, string>): ApprovalBody | { refused: string } {
  return cited(input);
}

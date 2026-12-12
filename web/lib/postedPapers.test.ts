/**
 * Rule: PM-DEBT-011 — "The system MUST NOT publish debtor names or amounts in any publicly accessible place." The
 * printables meant for the entrance board — the assembly's papers (notice, sheet, ballot, decision extract) and the
 * monthly income and expense report — are built by pure helpers from named fields. Fed a debtor with a name and an
 * amount, they print neither; the pages that print them import nothing that reads a debt or a name.
 */
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { papersOf, type Assembly, type Decision, type Unit } from "./assemblyPapers.ts";
import { held, lines, type Figures } from "./monthlyReport.ts";

const DEBTOR = { ownerName: "Иван Петров", partyName: "Иван Петров", debtorName: "Иван Петров", debtMinor: 98765, outstandingMinor: 98765, amount: "987,65 €" };
const leaks = (printed: unknown) => {
  const text = JSON.stringify(printed);
  assert.doesNotMatch(text, /Иван|Петров/, "no debtor's name");
  assert.doesNotMatch(text, /98765|987[.,]65/, "no debtor's amount");
};
const source = (f: string) => readFileSync(new URL(f, import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|(^|[^:])\/\/.*$/gm, "$1");
const imports = (src: string) => [...src.matchAll(/^import[^"]*"([^"]+)"/gm)].map((m) => m[1]).sort();

test("PM-DEBT-011 notices posted at the entrance carry no debtor's name or amount — the assembly's papers", () => {
  const item = { id: "i1", ordinal: 1, text: "Ремонт на покрива", itemType: "REPAIR", majorityRuleId: "PM-GA-013", absenteeEligible: false };
  const assembly = { id: "a1", scheduledAt: "2026-12-20T16:00:00Z", place: "входа", mode: "IN_PERSON", convenedAs: "BM", urgent: false, agenda: [item], ...DEBTOR } as Assembly;
  const units = [{ id: "u1", designation: "ап. 7", idealParts: "4.125", ...DEBTOR }] as Unit[];
  const decisions = [{ agendaItemId: "i1", outcome: "PASSED", result: "прието", tallyFor: "60", tallyAgainst: "20", tallyAbstain: "0",
    represented: "80", decidedAt: "2026-12-20T17:00:00Z", status: "FINAL", ...DEBTOR }] as Decision[];
  const papers = papersOf(assembly, units, decisions);
  leaks(papers);
  assert.deepEqual(papers.sheet, [{ designation: "ап. 7", idealParts: "4.125" }], "a unit is its designation and ideal parts, nothing of its owner");
});

test("PM-DEBT-011 notices posted at the entrance carry no debtor's name or amount — the monthly report", () => {
  const f = { month: "2026-11", incomeMinor: 5000, expenseMinor: 1200, ...DEBTOR,
    income: [{ account: "FEES", amountMinor: 5000, ...DEBTOR }], expense: [{ account: "CLEANING", amountMinor: 1200, ...DEBTOR }],
    held: [{ account: "BANK", openingMinor: 100, closingMinor: 3900, ...DEBTOR }] } as Figures;
  leaks([lines(f, "income"), lines(f, "expense"), held(f)]);
});

test("PM-DEBT-011 the board's printables read nothing of a debt or a person", () => {
  const pages = {
    "../app/(console)/entrance/assembly/papers/page.tsx": ["@/app/(console)/NoEntrance", "@/lib/api/client", "@/lib/assemblyPapers", "@/lib/console", "@/lib/refusal", "next", "next/link"],
    "../app/(console)/entrance/reports/report/page.tsx": ["@/lib/api/client", "@/lib/console", "@/lib/monthlyReport", "@/lib/refusal", "next", "next/link"],
    "./assemblyPapers.ts": ["./sofia.ts", "./statement.ts"],
    "./monthlyReport.ts": ["./accounts.ts", "./api/schema.d.ts", "./money.ts"],
  };
  for (const [page, allowed] of Object.entries(pages)) {
    const src = source(page);
    assert.deepEqual(imports(src), allowed, `${page} imports only what prints the paper — a new import is reviewed against PM-DEBT-011`);
    assert.doesNotMatch(src, /debt|debtor|arrears|ownerName|partyName|fullName|\/money\/.*\/(debts|statements|dunning)/i, `${page} reads no debt and no person's name`);
  }
});

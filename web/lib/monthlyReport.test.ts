import assert from "node:assert/strict";
import { test } from "node:test";
import { bookRow, held, lines, postingOf, standing, unposted, type BookMonth, type Figures } from "./monthlyReport.ts";

const figures = (month: string): Figures => ({
  month, incomeMinor: 70500, expenseMinor: 12500,
  income: [{ account: "INCOME:MANAGEMENT", amountMinor: 6000 }, { account: "INCOME:REPAIR_FUND", amountMinor: 64500 }],
  expense: [{ account: "EXPENSE:REPAIR_FUND", amountMinor: 12500 }],
  held: [{ account: "BANK:OPERATING", openingMinor: 0, closingMinor: 7000 }, { account: "CASH", openingMinor: 100, closingMinor: 100 }],
});
const none: BookMonth = { figures: figures("2026-08"), posted: false };
const issued: BookMonth = { figures: figures("2026-09"), posted: false, reportId: "r-9", basisHash: "h9", matchesReport: true };
const posted: BookMonth = { figures: figures("2026-10"), posted: true, reportId: "r-10", basisHash: "h10", matchesReport: false };

test("PM-REG-009 a month with no posted report is flagged — one never issued and one issued but not posted alike", () => {
  assert.equal(standing(none), "MISSING");
  assert.equal(standing(issued), "ISSUED");
  assert.equal(standing(posted), "POSTED");
  assert.deepEqual(unposted([none, issued, posted]), ["2026-08", "2026-09"]);
  assert.deepEqual(unposted([posted]), []);
});

test("PM-REG-009 a report is shown as frozen: its lines by account in words, the money held at start and end", () => {
  const f = figures("2026-09");
  assert.deepEqual(lines(f, "income"), [["Приход · управление", "€60,00"], ["Приход · фонд „Ремонт“", "€645,00"]]);
  assert.deepEqual(lines(f, "expense"), [["Разход · фонд „Ремонт“", "€125,00"]]);
  assert.deepEqual(held(f), [["Банка · оперативна сметка", "€0,00", "€70,00"], ["Каса", "€1,00", "€1,00"]]);
  // an account the web has no word for is shown as the ledger names it, never dropped
  assert.deepEqual(lines({ ...f, expense: [{ account: "EXPENSE:NEW", amountMinor: 1 }] }, "expense"), [["EXPENSE:NEW", "€0,01"]]);
});

test("PM-REG-009 a posting names its place and its day; the day's range is the API's", () => {
  assert.deepEqual(postingOf({ place: "  табло във входа ", postedOn: "2026-10-02" }), { place: "табло във входа", postedOn: "2026-10-02" });
  assert.ok("refused" in postingOf({ place: " ", postedOn: "2026-10-02" }));
  assert.ok("refused" in postingOf({ place: "табло", postedOn: "" }));
  assert.ok("refused" in postingOf({ place: "табло", postedOn: "2.10.2026" }));
});

test("PM-REG-010 the book shows each month's totals beside whether they match its report, the API's answer", () => {
  assert.deepEqual(bookRow(issued), { income: "€705,00", expense: "€125,00", matches: "съвпада с отчета", standing: "Издаден, не е обявен" });
  assert.equal(bookRow(posted).matches, "не съвпада с отчета");   // the API says so: never recomputed to agree
  assert.equal(bookRow(none).matches, "—");                     // no report, nothing to match
});

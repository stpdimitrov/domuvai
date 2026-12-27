import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { boardState } from "./riskBoard.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const page = read("../app/(console)/(firm)/risk-board/page.tsx");
const sidebar = read("../app/(console)/(firm)/FirmSidebar.tsx");
const layout = read("../app/(console)/(firm)/layout.tsx");

const row = (rank: number, label: string, over: object = {}) => ({
  rank, entranceId: `e-${rank}`, label, unknown: [],
  overdueFilings: { count: 0, lawVersions: [], engineVersions: [] },
  expiringMandates: { month: "2026-12", count: 0, mandates: [] },
  fundFloor: { state: "MET" as const },
  arrears: { dueMinor: 0 },
  ...over,
});
const answer = (rows: ReturnType<typeof row>[]) => ({ data: { on: "2026-12-27", matrixVersion: 1, rows }, response: { status: 200 } });
const shown = (rows: ReturnType<typeof row>[]) => {
  const state = boardState(answer(rows));
  assert.equal(state.kind, "ok");
  return state.kind === "ok" ? state.rows : [];
};

test("PM-PMC-011 the risk board shows entrances in the API's order", () => {
  // by name, by count and by sum this order is wrong on purpose: the web must not re-rank it
  const rows = shown([
    row(1, "Вх. В"),
    row(2, "Вх. А", { overdueFilings: { count: 9, oldestDueOn: "2026-03-01", lawVersions: [], engineVersions: [] }, arrears: { dueMinor: 999999 } }),
    row(3, "Вх. Б", { fundFloor: { state: "BELOW" } }),
  ]);
  assert.deepEqual(rows.map((r) => [r.rank, r.label]), [[1, "Вх. В"], [2, "Вх. А"], [3, "Вх. Б"]]);
  assert.equal(rows[1].overdue.detail, "най-старата от 01.03.2026");
  assert.equal(rows[1].due.text, "€9.999,99");
  assert.equal(rows[2].fund.text, "под минимума");
  assert.match(page, /view\.rows\.map\(/);
  assert.doesNotMatch(page, /\.sort\(|toSorted\(|\.reverse\(\)\.map|\.reduce\(/);
});

test("PM-PMC-011 an unknown fact is shown as unknown, never as zero", () => {
  const [r] = shown([row(1, "Вх. А", {
    overdueFilings: undefined, expiringMandates: undefined, fundFloor: undefined, arrears: undefined,
    unknown: [{ fact: "ARREARS", reason: "money did not answer" }],
  })]);
  for (const cell of [r.overdue, r.mandates, r.fund, r.due]) {
    assert.equal(cell.text, "неизвестно");
    assert.equal(cell.tone, "unknown");
  }
  assert.equal(r.due.detail, "money did not answer");
});

test("PM-PMC-011 the fund standing and ending mandates are said in words", () => {
  const rows = shown([
    row(1, "a", { fundFloor: { state: "NOT_CHECKED", note: "no tariff" } }),
    row(2, "b", { expiringMandates: { month: "2026-12", count: 2, mandates: [{ lastDay: "2026-12-31", standing: "IN_TERM" }, { lastDay: "2026-10-05", standing: "EXPIRED_ACTING" }] } }),
    row(3, "c"),
  ]);
  assert.deepEqual([rows[0].fund.text, rows[0].fund.detail], ["не е проверен", "no tariff"]);
  assert.equal(rows[1].mandates.detail, "до 31.12.2026 · изтекъл на 05.10.2026, още действа");
  assert.equal(rows[2].fund.text, "покрит минимум");
});

test("PM-PMC-007 a 403 shows the delegation explanation, never an empty board", () => {
  const state = boardState({ error: { error: "not delegated", rule: "PM-PMC-005" }, response: { status: 403 } });
  assert.deepEqual(state, { kind: "not-delegated", message: "PM-PMC-005: not delegated" });
  assert.match(page, /view\.kind === "not-delegated"/);
  assert.match(page, /договорът за управление трябва изрично да делегира таблото/i);
  assert.deepEqual(boardState(null), { kind: "down" });
  assert.deepEqual(boardState({ response: { status: 500 } }), { kind: "failed", message: "HTTP 500" });
});

test("PM-PMC-011 a self-managed deployment has no entry to the board", () => {
  assert.deepEqual(boardState({ error: {}, response: { status: 409 } }), { kind: "not-offered" });
  assert.match(page, /view\.kind === "not-offered"\) redirect\("\/portfolio"\)/);
  assert.match(layout, /isProfessional\(\)/);
  assert.match(sidebar, /\.filter\(\(item\) => professional \|\| !item\.firmOnly\)/);
  assert.match(sidebar, /href: "\/risk-board", firmOnly: true/);
});

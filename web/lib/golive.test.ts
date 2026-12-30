import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { gateWords, recordWords, refusedRecording, type Reproduction } from "./golive.ts";

const record = (reproduced: boolean, covered: boolean): Reproduction => ({
  id: "r", entranceId: "e", sheetSha256: "abc", period: "2026-09", legalDate: "2026-09-01", recordedAt: "2026-09-02T09:00:00Z",
  basisHash: "h", lawVersion: "l", engineVersion: "v", covered,
  coverage: { missingUnits: covered ? [] : ["3"], repeatedUnits: [], unknownUnits: covered ? [] : ["9"], zeroTotal: false },
  report: {
    reproduced, rowsParsed: 1, matched: reproduced ? 1 : 0, differing: reproduced ? 0 : 1, violations: [], warnings: [],
    differences: reproduced ? [] : [{ designation: "1", theirMinor: 123456, ourMinor: 123449, deltaMinor: -7 }],
  },
});

test("PM-FEE-014 the go-live page says the verdict the API answers", () => {
  assert.match(gateWords({ gated: true, open: false }), /затворено/);
  assert.equal(gateWords({ gated: true, open: true, reproductionId: "r" }), "Реалното начисляване е отворено");
  assert.match(gateWords({ gated: false, open: false }), /не спира/);
});

test("PM-FEE-014 a reproduction's cent differences are shown from minor units", () => {
  const words = recordWords(record(false, false));
  assert.deepEqual(words.differences, [{ unit: "1", theirs: "€1.234,56", ours: "€1.234,49", delta: "−€0,07" }]);
  assert.deepEqual(words.coverage, ["Липсващи обекти: 3", "Непознати обекти: 9"]);
  assert.equal(words.verdict, "Възпроизведена: не · обхваща всеки обект: не");
});

test("PM-FEE-010 a dry run's warnings are shown as the API serves them, on both screens", () => {
  const served = record(true, true);
  served.report.warnings = ["магазин: the API's words"];
  assert.deepEqual(recordWords(served).warnings, ["магазин: the API's words"]);
  const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/intake/${f}`, import.meta.url), "utf8");
  assert.match(source("golive/page.tsx"), /w\.warnings\.map/);
  assert.match(source("IntakeForm.tsx"), /state\.report\.warnings\.map/);
});

test("PM-FEE-014 a refused recording keeps the form and shows the API's words", () => {
  const kept = { run: { period: "2026-09" } };
  for (const status of [403, 409, 422]) {
    const state = refusedRecording(kept, { error: { error: "думите на API" }, response: { status } });
    assert.deepEqual(state.run, kept.run);
    assert.match(state.refused, /думите на API/);
  }
  assert.match(refusedRecording(kept, null).refused, /Не е ясно/);
});

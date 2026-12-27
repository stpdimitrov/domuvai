import { test } from "node:test";
import assert from "node:assert/strict";
import { gateOpen, gateWords, recordWords, refusedRecording, type Reproduction } from "./golive.ts";

const record = (reproduced: boolean, covered: boolean): Reproduction => ({
  id: "r", entranceId: "e", sheetSha256: "abc", period: "2026-09", legalDate: "2026-09-01", recordedAt: "2026-09-02T09:00:00Z",
  basisHash: "h", lawVersion: "l", engineVersion: "v", covered,
  coverage: { missingUnits: covered ? [] : ["3"], repeatedUnits: [], unknownUnits: covered ? [] : ["9"], zeroTotal: false },
  report: {
    reproduced, rowsParsed: 1, matched: reproduced ? 1 : 0, differing: reproduced ? 0 : 1, violations: [],
    differences: reproduced ? [] : [{ designation: "1", theirMinor: 123456, ourMinor: 123449, deltaMinor: -7 }],
  },
});

test("PM-FEE-014 the go-live page says billing is closed until a covered reproduction exists", () => {
  for (const records of [[], [record(true, false)], [record(false, true)]]) {
    assert.equal(gateOpen(records), false);
    assert.match(gateWords(records), /затворено/);
  }
  assert.equal(gateWords([record(false, true), record(true, true)]), "Реалното начисляване е отворено");
});

test("PM-FEE-014 a reproduction's cent differences are shown from minor units", () => {
  const words = recordWords(record(false, false));
  assert.deepEqual(words.differences, [{ unit: "1", theirs: "€1.234,56", ours: "€1.234,49", delta: "−€0,07" }]);
  assert.deepEqual(words.coverage, ["Липсващи обекти: 3", "Непознати обекти: 9"]);
  assert.equal(words.verdict, "Възпроизведена: не · обхваща всеки обект: не");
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

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { countdowns, countdownWords } from "./electionCountdown.ts";

const page = readFileSync(new URL("../app/(console)/entrance/page.tsx", import.meta.url), "utf8");
const BM = { mandateId: "m-bm", role: "BM", partyId: "p-1", partyName: "Мария Иванова", electionDueBy: "2027-03-12", daysLeft: 95 };

test("PM-GOV-005 the countdown's words follow the sign of the API's daysLeft: days left, due today, overdue by", () => {
  assert.equal(countdownWords(95), "остават 95 дни");
  assert.equal(countdownWords(1), "остава 1 ден");
  assert.equal(countdownWords(0), "изборът се дължи днес");
  assert.equal(countdownWords(-1), "изборът е просрочен с 1 ден");
  assert.equal(countdownWords(-12), "изборът е просрочен с 12 дни");
});

test("PM-GOV-005 each board mandate the API gave a due day is listed with that day, in the API's order; others are left out", () => {
  const listed = countdowns([
    BM,
    { mandateId: "m-ctl", role: "CTL", partyId: "p-2" },                                        // the API gives a controller no due day
    { mandateId: "m-mb", role: "MB", partyId: "p-3", electionDueBy: "2026-11-25", daysLeft: -12 },
    { mandateId: "m-csh", role: "CSH", electionDueBy: "2026-12-07" },                            // half a countdown is none
  ]);
  assert.deepEqual(listed, [
    { mandateId: "m-bm", office: "управител", partyId: "p-1", partyName: "Мария Иванова", dueBy: "2027-03-12", words: "остават 95 дни", overdue: false },
    { mandateId: "m-mb", office: "член на управителния съвет", partyId: "p-3", partyName: undefined, dueBy: "2026-11-25", words: "изборът е просрочен с 12 дни", overdue: true },
  ]);
  // the web counts no day: a due day past by the calendar but answered with days left stays as the API said
  assert.equal(countdowns([{ ...BM, electionDueBy: "2000-01-01", daysLeft: 3 }])[0].words, "остават 3 дни");
  assert.deepEqual(countdowns([{ ...BM, daysLeft: 0 }]).map((c) => [c.words, c.overdue]), [["изборът се дължи днес", false]]);
});

test("PM-GOV-005 the manager dashboard reads the mandates and shows the countdown, a failed read alone", () => {
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates", \{ params: \{ path \} \}\)/);
  assert.match(page, /elections: mandates\?\.data \? countdowns\(mandates\.data\) : \{ failed: unansweredBy\(mandates, "мандатите на входа"\) \}/);
  assert.match(page, /<Elections elections=\{elections\} q=\{q\} \/>/);
  assert.match(page, /\{date\(e\.dueBy\)\}[^]*\{e\.words\}/);
  assert.doesNotMatch(page.slice(page.indexOf("function Elections")), /new Date|Date\.now|daysLeft/);
});

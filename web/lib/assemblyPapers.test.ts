import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { papersOf, type Assembly, type Decision, type Unit } from "./assemblyPapers.ts";

const item = (id: string, ordinal: number, text: string) => ({ id, ordinal, text, itemType: "GENERAL", majorityRuleId: "PM-VOTE-004", absenteeEligible: false });
const assembly: Assembly = {
  id: "a1", scheduledAt: "2026-11-05T16:30:00Z", place: "Входът, партер", mode: "IN_PERSON", convenedAs: "MB",
  noticePostedAt: "2026-10-20T07:00:00Z", urgent: false,
  agenda: [item("i2", 2, "Бюджет за 2027"), item("i1", 1, "Отчет на управителя"), item("i3", 3, "Ремонт на покрива")],   // as the API may order them
};
const units: Unit[] = [{ id: "u10", designation: "Ап. 10", idealParts: "7.125" }, { id: "u2", designation: "Ап. 2", idealParts: "12.500" }];
const decision: Decision = {
  agendaItemId: "i2", outcome: "PASSED", result: "За 61.20% > 50% от представените", tallyFor: "61.20", tallyAgainst: "30.00", tallyAbstain: "8.80",
  represented: "72.40", decidedAt: "2026-11-05T17:10:00Z", status: "PROVISIONAL", protocolPostedOn: "2026-11-12",
};

test("PM-GA-026 the notice, the ballot and the decision extract print the one agenda, in the API's order of ordinals", () => {
  const p = papersOf(assembly, units, [decision]);
  const lines = [{ ordinal: 1, text: "Отчет на управителя" }, { ordinal: 2, text: "Бюджет за 2027" }, { ordinal: 3, text: "Ремонт на покрива" }];
  assert.deepEqual(p.notice.agenda, lines);
  assert.equal(p.ballot.agenda, p.notice.agenda);                                    // the same list, not a copy re-keyed
  assert.deepEqual(p.extract.map((e) => e.line), p.notice.agenda);
  p.extract.forEach((e, n) => assert.equal(e.line, p.notice.agenda[n]));
});

test("PM-GA-026 zero re-keying: every fact on the papers is the dataset's, as it came", () => {
  const p = papersOf(assembly, units, [decision]);
  assert.deepEqual({ ...p.notice, agenda: undefined }, {
    when: "05.11.2026 18:30", place: "Входът, партер", mode: "присъствено", convenedBy: "управителният съвет", postedAt: "20.10.2026 10:00", agenda: undefined,
  });
  assert.deepEqual(p.sheet, [{ designation: "Ап. 2", idealParts: "12.500" }, { designation: "Ап. 10", idealParts: "7.125" }]);   // the API's share, no sum, no rounding
  assert.deepEqual(p.extract[1].decided, {
    outcome: "прието", standing: "предварително", result: decision.result, tally: "61.20% · 30.00% · 8.80%", represented: "72.40%",
    decidedAt: "05.11.2026 19:10", protocolPostedOn: "12.11.2026",
  });
  assert.equal(p.extract[0].decided, undefined);                                     // an item not closed has no decision to extract
  assert.deepEqual(p.ballot.choices, ["за", "против", "въздържал се"]);
});

test("PM-GA-026 a change to the dataset reaches every paper at once — an item added is on the notice, the ballot and the extract", () => {
  const more = papersOf({ ...assembly, agenda: [...assembly.agenda, item("i4", 4, "Избор на контрольор")] }, units, []);
  for (const agenda of [more.notice.agenda, more.ballot.agenda, more.extract.map((e) => e.line)]) assert.equal(agenda.at(-1)?.text, "Избор на контрольор");
  assert.equal(papersOf({ ...assembly, urgent: true, urgencyReason: "авария" }, [], []).notice.urgent, "авария");
  assert.equal(papersOf({ ...assembly, mode: "NEW_MODE" }, [], []).notice.mode, "NEW_MODE");   // a code not known is shown as it came, never guessed
});

test("PM-GA-026 the papers page builds every paper through papersOf and types no fact of its own", () => {
  const page = readFileSync(new URL("../app/(console)/entrance/assembly/papers/page.tsx", import.meta.url), "utf8");
  assert.equal(page.match(/papersOf\(/g)?.length, 1);
  assert.doesNotMatch(page.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, ""), /data\.(agenda\.(map|sort)|scheduledAt|place|mode|convenedAs)|units\??\.data\??\.(map|reduce|find|filter)|tallyFor/);   // no second reading of the dataset
  assert.doesNotMatch(page, /<input|<textarea|<form/);                                // nothing typed on a paper
});

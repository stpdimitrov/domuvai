import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { stepsOf } from "./expulsion.ts";
import { askedExpulsion, expulsionsOf, rowsOf } from "./myExecution.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");
const page = read("../app/(resident)/my/building/[entranceId]/execution/page.tsx");
const building = read("../app/(resident)/my/building/[entranceId]/page.tsx");

const assemblies = [{ agenda: [{ id: "i1", itemType: "OTHER" }, { id: "i2", itemType: "EXPULSION" }] }];
const tasks = [{ decisionId: "d1", agendaItemId: "i1" }, { decisionId: "d2", agendaItemId: "i2" }, { decisionId: "paper" }];

test("PM-DEBT-005 only the decision on an expulsion item is linked, and none where no agenda was served", () => {
  assert.deepEqual([...expulsionsOf(tasks, assemblies)], ["d2"]);
  assert.deepEqual([...expulsionsOf(tasks, [])], []);
});

test("PM-GA-025 the resident's page reads the tasks, keeps the API's order, computes no day and writes nothing", () => {
  assert.match(page, /api\.GET\("\/api\/assembly\/entrances\/\{entranceId\}\/execution-tasks"/);
  assert.match(building, /\/execution`\}/);
  assert.match(page, /rowsOf\(tasks\.data, expulsions, here\)/);
  assert.doesNotMatch(code(page), /api\.(POST|PUT|DELETE|PATCH)|<form|\bDate\b|Date\.|sofiaToday|\.sort\(|t\.dueOn/);
});

const task = {
  id: "t1", decisionId: "d1", agendaItemId: "i1", subject: "Ремонт на покрива", status: "RUNNING", dueOn: "2026-11-16",
  basis: "announced 2026-11-02", basisHash: "aa", lawVersion: "1.3", engineVersion: "1", courtActs: [],
};
const stay = { id: "c1", kind: "STAY" as const, court: "СРС", caseNumber: "123/2026", actedOn: "2026-11-05" };
const lifting = { ...stay, id: "c2", kind: "LIFTING" as const, actedOn: "2026-11-15" };
const resumed = { dueOn: "2026-11-26", basis: "due 2026-11-16 as posted", basisHash: "bb", lawVersion: "1.4", engineVersion: "2", liftingId: "c2", stayedDays: 10 };

test("PM-GA-024 a stayed task's row says so, lists the court's act and labels no deadline", () => {
  const [row] = rowsOf([{ ...task, status: "STAYED", courtActs: [stay] }], new Set(), "/here");
  assert.deepEqual(row.lines, ["Спрян срок 16.11.2026 · спряно от съд — срокът не тече"]);
  assert.deepEqual(row.acts, [{ key: "c1", text: "05.11.2026 · съдът спира изпълнението · СРС, дело 123/2026" }]);
});

test("PM-GA-024 after a lifted stay the row has the recomputed day, the stayed days and both acts", () => {
  const [row] = rowsOf([{ ...task, statedTerm: "2026-11-16", courtActs: [stay, lifting], recomputedDue: resumed }], new Set(), "/here");
  assert.deepEqual(row.lines, [
    "Изпълнение до 26.11.2026 · не е спряно от съд",
    "добавени дни след спиране: 10 · срок при обявяването: 16.11.2026",
    "срок по решението: 16.11.2026",
  ]);
  assert.equal(row.basis, "due 2026-11-16 as posted · каталог 1.4");
  assert.deepEqual(row.acts.map((a) => a.text), [
    "05.11.2026 · съдът спира изпълнението · СРС, дело 123/2026",
    "15.11.2026 · спирането е отменено · СРС, дело 123/2026",
  ]);
});

test("PM-DEBT-005 only an expulsion's row carries the link, in the API's order", () => {
  const rows = rowsOf([task, { ...task, id: "t2", decisionId: "d2" }], new Set(["d2"]), "/here");
  assert.deepEqual(rows.map((r) => r.expulsionHref), [null, "/here?expulsion=d2"]);
});

test("PM-DEBT-005 only a listed expulsion is read: any other ?expulsion= asks the API nothing", () => {
  const listed = expulsionsOf(tasks, assemblies);
  assert.equal(askedExpulsion("d2", listed), "d2");
  for (const asked of ["d1", "paper", "nothing", "", undefined]) assert.equal(askedExpulsion(asked, listed), null);
  assert.equal(askedExpulsion("d2", new Set()), null);
  // the page takes the id from the gate alone, and calls nothing without one
  assert.match(page, /const decisionId = askedExpulsion\(asked, expulsions\);\s+const expulsion = decisionId\s+\? await api\.GET/);
});

test("PM-SEC-001 the expulsion's steps carry neither the respondent's nor the warned party's id", () => {
  const warning = { id: "w", givenOn: "2026-11-03", warnedPartyId: "warned-party", documentId: "doc", documentHash: "hh", basisHash: "aa" };
  const filing = { id: "f", filedOn: "2026-11-09", court: "СРС", caseReference: "1/2026", basisHash: "bb", warning };
  const shown = JSON.stringify(stepsOf({ decisionId: "d2", respondentPartyId: "respondent-party", warning, filing }).steps);
  assert.match(shown, /1\/2026/);
  assert.doesNotMatch(shown, /respondent-party|warned-party/);
});

test("PM-SEC-001 a refused read is said in the API's words, and no party id is shown", () => {
  assert.match(page, /notShown\(tasks,/);
  assert.match(page, /notShown\(expulsion,/);
  assert.doesNotMatch(code(page), /PartyId|convenedBy|closedBy/);
});

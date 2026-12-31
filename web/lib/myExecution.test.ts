import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { expulsionsOf } from "./myExecution.ts";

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
  assert.match(page, /dueOf\(t\)/);
  assert.doesNotMatch(code(page), /api\.(POST|PUT|DELETE|PATCH)|<form|\bDate\b|Date\.|sofiaToday|\.sort\(|t\.dueOn/);
});

test("PM-GA-024 the status and the court's acts are the API's, in the console's words", () => {
  assert.match(page, /statusOf\(t\.status\)/);
  assert.match(page, /actWords\(a\)/);
});

test("PM-SEC-001 a refused read is said in the API's words, and no party id is shown", () => {
  assert.match(page, /notShown\(tasks,/);
  assert.match(page, /notShown\(expulsion,/);
  assert.doesNotMatch(code(page), /PartyId|convenedBy|closedBy/);
});

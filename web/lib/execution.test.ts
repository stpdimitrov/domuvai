import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { actWords, dueOf, paperAnchor, sourceOf, statusOf } from "./execution.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the rules are quoted in the comments; what is scanned is the code
const [library, page, sidebar, paperPage] = ["./execution.ts", "../app/(console)/entrance/execution/page.tsx", "../app/(console)/entrance/EntranceSidebar.tsx", "../app/(console)/entrance/paper-decisions/page.tsx"].map(read);

const posted = {
  id: "t", assemblyId: "a", agendaItemId: "i", decisionId: "d", subject: "Ремонт на покрива", courtActs: [], status: "RUNNING",
  dueOn: "2026-11-16", basis: "announced 2026-11-02", basisHash: "aa", lawVersion: "1.3", engineVersion: "1",
};
const resumed = { dueOn: "2026-11-26", basis: "due 2026-11-16 as posted", basisHash: "bb", lawVersion: "1.4", engineVersion: "2", liftingId: "l", stayedDays: 10 };

test("PM-GA-025 a task's due day and basis are the API's, from the posting until it serves a recomputed one", () => {
  assert.deepEqual(dueOf(posted), { label: "Изпълнение до", dueOn: "16.11.2026", basis: "announced 2026-11-02", basisHash: "aa", lawVersion: "1.3", resumed: null });
});

test("PM-GA-025 after a lifted stay the recomputed day is shown with its own basis, the stayed days and the posting's day beside it", () => {
  assert.deepEqual(dueOf({ ...posted, recomputedDue: resumed }), {
    label: "Изпълнение до", dueOn: "26.11.2026", basis: "due 2026-11-16 as posted", basisHash: "bb", lawVersion: "1.4",
    resumed: { stayedDays: 10, postedDueOn: "16.11.2026" },
  });
});

test("PM-GA-025 the screen reads the entrance's tasks, keeps the API's order and computes no day of its own", () => {
  assert.match(page, /api\.GET\("\/api\/assembly\/entrances\/\{entranceId\}\/execution-tasks"/);
  assert.match(sidebar, /href: "\/entrance\/execution"/);
  for (const s of [library, page].map(code)) assert.doesNotMatch(s, /\bDate\b|Date\.|sofiaToday|\.sort\(|\.toSorted\(|\b14\b|stayedDays\s*[-+*<>]/);
});

test("PM-GA-024 a challenge is said to pause nothing; a court's stay is said to stop the term", () => {
  const act = { id: "c", court: "СРС", caseNumber: "123/2026", actedOn: "2026-11-05" };
  assert.equal(actWords({ ...act, kind: "CHALLENGE" }), "05.11.2026 · оспорване — само по себе си не спира изпълнението · СРС, дело 123/2026");
  assert.equal(actWords({ ...act, kind: "STAY" }), "05.11.2026 · съдът спира изпълнението · СРС, дело 123/2026");
  assert.equal(actWords({ ...act, kind: "LIFTING" }), "05.11.2026 · спирането е отменено · СРС, дело 123/2026");
  assert.deepEqual(statusOf("RUNNING"), { text: "не е спряно от съд", kind: "calm" });
  assert.deepEqual(statusOf("STAYED"), { text: "спряно от съд — срокът не тече", kind: "warn" });
  assert.deepEqual(statusOf("OTHER"), { text: "OTHER", kind: "warn" });   // a code not known is shown as it came
});

test("PM-GA-024 a stayed task's day is not labelled as a deadline to execute by", () => {
  assert.equal(dueOf(posted).label, "Изпълнение до");
  assert.equal(dueOf({ ...posted, status: "STAYED" }).label, "Спрян срок");
  assert.equal(dueOf({ ...posted, status: "STAYED", recomputedDue: resumed }).label, "Спрян срок");
});

test("PM-GA-025 the page shows what the library says: the label, the day in force and each court act", () => {
  for (const used of [/dueOf\(task\)/, /\{due\.label\}/, /\{due\.dueOn\}/, /actWords\(a\)/]) assert.match(page, used);
  assert.doesNotMatch(code(page), /task\.dueOn|Изпълнение до/);
});

test("PM-GA-024 the stayed state is the API's status, never read off the court acts", () => {
  assert.match(page, /statusOf\(task\.status\)/);
  assert.doesNotMatch(code(page), /courtActs\.(some|find|filter)/);
});

const paper = { ...posted, assemblyId: undefined, agendaItemId: undefined, decisionId: "p", subject: "Подмяна на входната врата" };

test("PM-GA-025 a sitting's decision's task links to its assembly", () => {
  assert.deepEqual(sourceOf(posted, "e"), { origin: null, href: "/entrance/assembly?entrance=e&assembly=a", text: "Към събранието" });
});

test("PM-GA-025 a paper decision's task links to the paper decision and builds no assembly link from a missing id", () => {
  const source = sourceOf(paper, "e");
  assert.deepEqual(source, { origin: "решение от хартиен протокол", href: "/entrance/paper-decisions?entrance=e#paper-p", text: "Към решението" });
  assert.doesNotMatch(source.href, /assembly|undefined|null/);
  assert.equal(dueOf(paper).dueOn, "16.11.2026");   // its due day is the API's, as for any task
  assert.match(paperPage, /id=\{paperAnchor\(d\.id\)\}/);   // the anchor the link names is on the paper decision
  assert.equal(paperAnchor("p"), "paper-p");
});

test("PM-GA-025 the page takes its link from the library, never from the task's assembly id", () => {
  assert.match(page, /sourceOf\(task, entrance\)/);
  assert.match(page, /\{source\.origin && /);
  assert.doesNotMatch(code(page), /task\.assemblyId/);
});

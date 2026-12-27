import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { answerOf, breachOf, breachRows, reportOf, requestOf, requestRows } from "./personalData.ts";
import { refused, undone } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const entrance = "../app/(console)/entrance";
const page = read(`${entrance}/personal-data/page.tsx`);
const actions = read(`${entrance}/personal-data/actions.ts`);
const sidebar = read(`${entrance}/EntranceSidebar.tsx`);

test("PM-SEC-007 the subject requests are listed with the API's due date and an answer is recorded", () => {
  const base = { kind: "ACCESS" as const, reference: "№ 4", receivedOn: "2026-11-02", rule: "PM-SEC-007" };
  const [open, late, done] = requestRows([
    { ...base, requestId: "r1", dueOn: "2026-12-02", late: false },
    { ...base, requestId: "r2", dueOn: "2026-12-03", late: true },
    { ...base, requestId: "r3", dueOn: "2026-12-02", answeredOn: "2026-11-30", late: false },
  ]);
  assert.deepEqual([open.kind, open.due, open.status], ["Достъп до данните", "02.12.2026", "Чака отговор"]);
  assert.deepEqual([late.due, late.status], ["03.12.2026", "Срокът е изтекъл, няма отговор"]);
  assert.deepEqual([done.answered, done.status], ["30.11.2026", "Отговорено в срок"]);
  assert.deepEqual(requestOf({ kind: "ERASURE", receivedOn: "2026-12-01", reference: " № 5 " }), { kind: "ERASURE", receivedOn: "2026-12-01", reference: "№ 5" });
  assert.ok("refused" in requestOf({ kind: "", receivedOn: "2026-12-01", reference: "x" }));
  assert.deepEqual(answerOf({ answeredOn: "2026-12-05" }), { answeredOn: "2026-12-05" });
  assert.ok("refused" in answerOf({}));
  assert.match(page, /api\.GET\("\/api\/policy\/entrances\/\{entranceId\}\/subject-requests"/);
  assert.match(actions, /api\.POST\("\/api\/policy\/entrances\/\{entranceId\}\/subject-requests\/\{requestId\}\/answer"/);
  assert.match(sidebar, /href: "\/entrance\/personal-data"/);
});

test("PM-SEC-008 a breach is recorded and its report to the authority is recorded", () => {
  const base = { description: "изгубен списък", detectedAt: "2026-12-01T08:00:00Z", reportableBy: "2026-12-04T08:00:00Z", rule: "PM-SEC-008" };
  const [open, reported] = breachRows([
    { ...base, incidentId: "b1", late: true },
    { ...base, incidentId: "b2", reportedAt: "2026-12-02T09:30:00Z", late: false },
  ]);
  assert.deepEqual([open.detected, open.reportableBy, open.status], ["01.12.2026 10:00", "04.12.2026 10:00", "Срокът е изтекъл, не е докладвано"]);
  assert.deepEqual([reported.reported, reported.status], ["02.12.2026 11:30", "Докладвано в срок"]);
  assert.deepEqual(breachOf({ detectedAt: "2026-12-01T10:00", description: " изгубен списък " }), { detectedAt: "2026-12-01T08:00:00Z", description: "изгубен списък" });
  assert.ok("refused" in breachOf({ detectedAt: "", description: "x" }));
  assert.deepEqual(reportOf({ reportedAt: "2026-07-01T12:00" }), { reportedAt: "2026-07-01T09:00:00Z" });
  assert.ok("refused" in reportOf({}));
  assert.match(actions, /api\.POST\("\/api\/policy\/entrances\/\{entranceId\}\/breaches"/);
  assert.match(actions, /api\.POST\("\/api\/policy\/entrances\/\{entranceId\}\/breaches\/\{incidentId\}\/report"/);
});

test("PM-SEC-008 a refusal is shown verbatim and the form is kept", () => {
  const words = "the breach was already reported";
  const said = undone(refused({ error: { error: words }, response: { status: 409 } }), "запишете докладването");
  assert.ok(said.includes(words));
  assert.match(actions, /return \{ input, refused: answer \? undoneBy\(answer, act\)/);
  assert.match(page, /unansweredBy\(breaches,/);
});

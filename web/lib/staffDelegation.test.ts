import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { assignmentDates, assignmentOf, assignRefused, checklistOf, checklistRefused, dayAfter, dayBefore, endOf } from "./staffDelegation.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/staff/${f}`, import.meta.url), "utf8");
const [actions, forms, page] = ["actions.ts", "StaffForms.tsx", "page.tsx"].map(source);
const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";

test("PM-PMC-005 the delegated-powers checklist is shown and a change is recorded", () => {
  const typed = { mandate: ID, from: "2026-12-01", powers: " RECORD_A\nRECORD_B ", none: false, decision: " протокол 4 " };
  assert.deepEqual(checklistOf(typed), { mandateId: ID, inForceFrom: "2026-12-01", powers: ["RECORD_A", "RECORD_B"], decisionRef: "протокол 4" });
  assert.deepEqual((checklistOf({ ...typed, powers: "", none: true }) as { powers: string[] }).powers, []);
  // an empty list is added for good, so it is never sent by accident
  for (const bad of [{ powers: "" }, { none: true }, { mandate: "1" }, { from: "" }, { decision: " " }]) assert.ok("refused" in checklistOf({ ...typed, ...bad }), JSON.stringify(bad));
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/delegated-powers"/);
  assert.match(page, /l\.inForceFrom[^]*l\.powers[^]*l\.decisionRef/);
  assert.match(actions, /api\.POST\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/\{mandateId\}\/delegated-powers"/);
  assert.match(forms, /useActionState<StaffState<\{ inForceFrom: string \}>, FormData>\(recordPowers/);
});

test("PM-PMC-007 a staff assignment is listed, made and ended per entrance", () => {
  const typed = { mandate: ID, person: ID, from: "2026-12-01", lastDay: "2026-12-31", ref: " заповед 2 " };
  // the API's validTo is exclusive: the day typed as last is sent as the next one, and shown back as typed
  assert.deepEqual(assignmentOf(typed), { mandateId: ID, personId: ID, validFrom: "2026-12-01", validTo: "2027-01-01", assignmentRef: "заповед 2" });
  assert.equal("validTo" in assignmentOf({ ...typed, lastDay: "" }), false);
  assert.equal(dayBefore("2028-03-01"), "2028-02-29");
  assert.equal(dayAfter("2026-02-28"), "2026-03-01");
  assert.equal(assignmentDates({ validFrom: "2026-12-01", validTo: "2027-01-01" }), "от 01.12.2026 до 31.12.2026 включително");
  assert.equal(assignmentDates({ validFrom: "2026-12-01", endedOn: "2026-12-20" }), "от 01.12.2026 без краен срок · приключено: не важи от 20.12.2026");
  for (const bad of [{ mandate: "" }, { person: "1" }, { from: "" }, { lastDay: "утре" }, { ref: "" }]) assert.ok("refused" in assignmentOf({ ...typed, ...bad }), JSON.stringify(bad));
  assert.deepEqual(endOf({ assignment: ID, on: "2026-12-20", ref: " акт " }), { assignmentId: ID, on: "2026-12-20", reference: "акт" });
  for (const bad of [{ assignment: "1" }, { on: "" }, { ref: "" }]) assert.ok("refused" in endOf({ assignment: ID, on: "2026-12-20", ref: "акт", ...bad }), JSON.stringify(bad));
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/staff-assignments"/);
  assert.match(actions, /staff-assignments", \{ params/);
  assert.match(actions, /staff-assignments\/\{assignmentId\}\/end"/);
});

test("PM-PMC-007 a refusal is shown in the API's words and the form is kept", () => {
  const answer = (status: number, error: string, rule?: string) => ({ error: { error, rule }, response: { status } });
  assert.ok(assignRefused(answer(403, "only the administrator", "PM-PMC-007")).includes("PM-PMC-007: only the administrator"));
  assert.ok(checklistRefused(answer(400, "not delegable to a firm: RECORD_A", "PM-PMC-017")).includes("PM-PMC-017: not delegable to a firm: RECORD_A"));
  assert.ok(checklistRefused(answer(409, "a change is a new checklist from a later day")).includes("a change is a new checklist from a later day"));
  assert.equal([...actions.matchAll(/return \{ values, refused: \w+Refused\(answer\) \}/g)].length, 3);
  assert.equal([...forms.matchAll(/key=\{JSON\.stringify\(v\)\}/g)].length, 3);
});

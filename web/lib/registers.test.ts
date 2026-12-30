import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { acknowledgementOf, adoptionOf, applicationOf, citedOf, noticeOf, offersOf, zmdtDueOf } from "./registers.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");
const [zmdt, containers, notice, sidebar] = [
  "../app/(console)/entrance/zmdt/page.tsx", "../app/(console)/entrance/containers/page.tsx",
  "../app/(console)/entrance/arrears-notice/page.tsx", "../app/(console)/entrance/EntranceSidebar.tsx",
].map(read);

const id = "0f8fad5b-d9cb-469f-a165-70867728950e";
const decision = { id, decidedOn: "2026-11-02", text: "Приема справката", source: "SITTING", adopted: true, inForce: true } as const;

test("PM-REG-006 the statement is adopted only against a chosen decision, for a year and a day", () => {
  assert.deepEqual(adoptionOf({ decision: id, year: "2026", asOf: "2026-10-31" }), { decisionId: id, year: 2026, asOf: "2026-10-31" });
  for (const bad of [{ year: "2026", asOf: "2026-10-31" }, { decision: id, year: "26", asOf: "2026-10-31" }, { decision: id, year: "2026" }]) {
    assert.ok("refused" in adoptionOf(bad as Record<string, string>));
  }
});

test("PM-REG-006 PM-REG-007 only a decision the API says is in force is offered, and a record names its decision", () => {
  const fallen = { ...decision, id: "x", inForce: false };
  assert.deepEqual(offersOf([decision, fallen]), [{ id, label: "02.11.2026 — Приема справката" }]);
  assert.equal(citedOf([decision], id), "02.11.2026 — Приема справката");
  assert.equal(citedOf([], id), id);
});

test("PM-REG-006 the screen reads the task, drafts only for a day asked, and shows the basis and the decision", () => {
  assert.match(zmdt, /zmdt-statements\/\{year\}"/);
  assert.match(zmdt, /asOf \? reach\(\(\) => api\.GET\("\/api\/registry\/entrances\/\{entranceId\}\/zmdt-statements\/draft"/);
  assert.match(zmdt, /s\.basisHash\.slice/);
  assert.match(zmdt, /citedOf\(decisions\?\.data \?\? \[\], s\.decisionId\)/);
  assert.match(zmdt, /task\.data\.dueOn \?.*срок още не е въведен/);   // no day is made up where the law holds none
});

test("PM-REG-007 an application needs a decision, a count and a day; the acknowledgement a reference and a day", () => {
  assert.deepEqual(applicationOf({ decision: id, containers: "3", submittedOn: "2026-11-03" }), { decisionId: id, containers: 3, submittedOn: "2026-11-03" });
  for (const bad of [{ containers: "3", submittedOn: "2026-11-03" }, { decision: id, containers: "0", submittedOn: "2026-11-03" }, { decision: id, containers: "3" }]) {
    assert.ok("refused" in applicationOf(bad as Record<string, string>));
  }
  assert.deepEqual(acknowledgementOf({ reference: " 12/1 ", acknowledgedOn: "2026-11-05" }), { reference: "12/1", acknowledgedOn: "2026-11-05" });
  assert.ok("refused" in acknowledgementOf({ reference: " ", acknowledgedOn: "2026-11-05" }));
  assert.match(containers, /a\.acknowledgement\s*\?/);
  assert.match(containers, /<AcknowledgeForm/);
});

const answer = { entranceId: "e", on: "2026-12-01", rule: "PM-DEBT-011" };

test("PM-DEBT-011 where the internal rules do not permit it, no unit is shown, and it is said so", () => {
  const no = noticeOf({ ...answer, unitsPermitted: false, units: [] });
  assert.equal(no.permitted, false);
  assert.match(no.text, /не позволява/);
  assert.equal(no.basis, "Няма действащ правилник за вътрешния ред");
});

test("PM-DEBT-011 where permitted, only unit designations are listed; the page holds no name and no amount", () => {
  const yes = noticeOf({ ...answer, unitsPermitted: true, houseRulesVersion: 2, units: ["ап. 5"] });
  assert.deepEqual(yes.permitted && yes.units, ["ап. 5"]);
  assert.equal(yes.basis, "Правилник за вътрешния ред, версия 2");
  assert.doesNotMatch(code(notice), /eur\(|Minor|partyName|owners|\/arrears"/);
  for (const href of ["zmdt", "containers", "arrears-notice"]) assert.ok(sidebar.includes(`href: "/entrance/${href}"`));
});

test("PM-REG-006 a due day from the municipality's ordinance is shown with its basis, and no hint", () => {
  assert.deepEqual(zmdtDueOf({ dueOn: "2026-03-01", dueBasis: "municipality SOF46: Наредба" }),
    { day: "01.03.2026", basis: "municipality SOF46: Наредба", note: null, hint: null });
});

test("PM-REG-006 a recorded municipality with no deadline is shown in the API's note, with no day and no hint", () => {
  const dueNote = "TODO(legal): PM-REG-006 — no municipal deadline recorded for SOF46; the task carries no due day";
  assert.deepEqual(zmdtDueOf({ dueNote }), { day: null, basis: null, note: dueNote, hint: null });
});

test("PM-REG-006 the municipality code is hinted at when the answer shows none", () => {
  const unsourced = zmdtDueOf({ dueNote: "TODO(legal): PM-REG-006 — the municipal deadline is not sourced; the task carries no due day" });
  assert.match(unsourced.hint ?? "", /не е вписан: впишете го в книгата/);
  assert.match(zmdtDueOf({ dueOn: "2026-03-01", dueBasis: "national X (unverified)" }).hint ?? "", /Ако кодът/);   // whether one is recorded is not said
});

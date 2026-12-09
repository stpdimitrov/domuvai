import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ACTING, BOARD, managerRow } from "./managerRow.ts";

const page = readFileSync(new URL("../app/(console)/entrance/page.tsx", import.meta.url), "utf8");
const IN_TERM = { kind: "IN_TERM" };
const BM = { mandateId: "m-bm", role: "BM", partyName: "Мария Иванова", validTo: "2027-03-12", standing: IN_TERM };
const CTL = { mandateId: "m-ctl", role: "CTL", partyName: "Петър Петров", validTo: "2027-05-01", standing: IN_TERM };
const MB = { mandateId: "m-mb", role: "MB", partyName: "Иван Колев", validTo: "2027-06-30", standing: IN_TERM };

test("PM-GOV-004 the manager row names the standing manager and the day the mandate runs to", () => {
  assert.deepEqual(managerRow([CTL, BM]), { who: "Мария Иванова", until: "2027-03-12" });
  assert.deepEqual(managerRow([{ ...BM, standing: { kind: "ELECTION_DUE" } }]), { who: "Мария Иванова", until: "2027-03-12" });
  assert.deepEqual(managerRow([{ ...BM, partyName: undefined }]), { who: "името не е дадено", until: "2027-03-12" });
});

test("PM-GOV-004 a mandate standing as EXPIRED_ACTING is said to be past its term and held until an election", () => {
  assert.deepEqual(managerRow([{ ...BM, validTo: "2026-11-30", standing: { kind: "EXPIRED_ACTING" } }]),
    { who: "Мария Иванова", until: "2026-11-30", acting: ACTING });
  assert.equal(ACTING, "изтекъл, действа до избор");
  // the web compares no date: a validTo already past but answered IN_TERM stays in term
  assert.deepEqual(managerRow([{ ...BM, validTo: "2000-01-01" }]), { who: "Мария Иванова", until: "2000-01-01" });
});

test("PM-GOV-004 with a board, the chair the API marks is named; a board with no chair is said as such, with no day", () => {
  assert.deepEqual(managerRow([MB, { ...MB, mandateId: "m-ch", partyName: "Елена Колева", validTo: "2027-07-01", chair: true }]),
    { who: "Елена Колева, председател на УС", until: "2027-07-01" });
  assert.deepEqual(managerRow([MB, { ...MB, mandateId: "m-2" }, CTL]), { who: BOARD });
  assert.equal(managerRow([CTL]), null);
  assert.equal(managerRow([]), null);
});

test("PM-GOV-004 the dashboard fills both rows from the one mandates read, and says — where nothing stands", () => {
  assert.equal(page.match(/\/api\/identity\/entrances\/\{entranceId\}\/mandates"/g)?.length, 1);
  assert.match(page, /manager: mandates\?\.data \? managerRow\(mandates\.data\) : \{ failed: unansweredBy\(mandates, "мандатите на входа"\) \}/);
  assert.match(page, /<span>Управител<\/span>/);
  assert.match(page, /<span>Мандат до<\/span>/);
  assert.match(page, /\{date\(manager\.until\)\}/);
  assert.match(page, /manager\.acting/);
  assert.doesNotMatch(page.slice(page.indexOf("function ManagerRows")), /new Date|Date\.now|validTo/);
});

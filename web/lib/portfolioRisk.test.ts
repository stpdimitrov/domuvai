import assert from "node:assert/strict";
import { test } from "node:test";
import { byRisk, dueOf, overdueOf, planOf, type Risk } from "./portfolioRisk.ts";

const risk = (r: Partial<Risk>): Risk => ({ overdue: { count: 0 }, due: null, plan: "MET", owedMinor: 0, ...r });
const day = (d: string) => ({ count: 1, day: d, acting: false });

test("PM-PMC-011 entrances rank by overdue, then expiring mandates, then the fund's plan, then arrears", () => {
  const rows: [string, Risk][] = [
    ["calm", risk({})],
    ["owes", risk({ owedMinor: 500 })],
    ["unknownPlan", risk({ plan: "UNKNOWN" })],
    ["underfunded", risk({ plan: "NOT_MET" })],
    ["laterElection", risk({ due: day("2027-02-01") })],
    ["soonElection", risk({ due: day("2027-01-05") })],
    ["oneOverdue", risk({ overdue: { count: 1 } })],
    ["twoOverdue", risk({ overdue: { count: 2 } })],
  ];
  assert.deepEqual([...rows].sort((a, b) => byRisk(a[1], b[1])).map((r) => r[0]),
    ["twoOverdue", "oneOverdue", "soonElection", "laterElection", "underfunded", "unknownPlan", "owes", "calm"]);
});

test("PM-PMC-011 an entrance whose calendar was not readable is not said to have nothing overdue", () => {
  const all = [{ entranceId: "a", dueOn: "2026-10-05" }, { entranceId: "a", dueOn: "2026-09-05" }];
  assert.deepEqual(overdueOf(all, "a", false), { count: 2, since: "2026-09-05" });
  assert.deepEqual(overdueOf(all, "b", true), { count: 0 });
  assert.equal(overdueOf(all, "b", false), null);
  assert.equal(overdueOf(null, "a", true), null);
});

test("PM-PMC-011 a mandate is expiring only where the API says it is not in term", () => {
  const inTerm = { validTo: "2027-03-12", standing: { kind: "IN_TERM" } };
  assert.equal(dueOf([inTerm]), null);
  assert.deepEqual(dueOf([inTerm, { validTo: "2027-01-20", standing: { kind: "ELECTION_DUE", electBy: "2027-01-20" } },
    { validTo: "2026-11-01", standing: { kind: "EXPIRED_ACTING", actingSince: "2026-11-02" } }]), { count: 2, day: "2026-11-02", acting: true });
  assert.equal(planOf([{ check: "FUND_ADEQUACY", state: "NOT_MET" }]), "NOT_MET");
  assert.equal(planOf([]), "UNKNOWN");
});

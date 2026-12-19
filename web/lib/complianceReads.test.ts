import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ELEMENT, RANGES_UNVERIFIED, deviationRows, packetRows, registerRows, riskRows } from "./complianceReads.ts";

const reports = readFileSync(new URL("../app/(console)/(firm)/compliance/entrance/page.tsx", import.meta.url), "utf8");
const filing = readFileSync(new URL("../app/(console)/(firm)/compliance/filing/page.tsx", import.meta.url), "utf8");

test("PM-SYS-006 every documented deviation is shown with its precondition, act, reason, who and when — evidence, not silence", () => {
  const d = (id: string, at: string) => ({ id, module: "assembly", precondition: "quorum not met", act: "CONVENE", actId: "a", reason: `reason ${id}`, recordedAt: at, recordedBy: "p-1" });
  const rows = deviationRows([d("1", "2026-11-05T16:30:00Z"), d("2", "2026-11-06T10:00:00Z")]);
  assert.deepEqual(rows.map((r) => r.key), ["1", "2"]);                      // the API's order, nothing dropped
  assert.deepEqual(rows[0], { key: "1", precondition: "quorum not met", act: "CONVENE · assembly", reason: "reason 1", when: "05.11.2026 18:30", by: "p-1" });
  assert.match(reports, /\/api\/compliance\/entrances\/\{entranceId\}\/deviations/);
  assert.match(reports, /unansweredBy\(deviations, "отклоненията на входа"\)/);   // a refusal is said, never an empty list
});

const risk = (over: object) => ({ ruleId: "PM-REG-001", overdue: true, overdueSubjects: ["filing"], provisions: ["чл. 55"], source: "RULES §6", exposure: "RANGE", rangeSources: ["ZUES-55 law, unconfirmed"], note: "verify", ...over });

test("PM-SYS-009 each obligation shows its exposure; an unsourced range awaits its value and the page says ranges must be verified", () => {
  const [range, awaiting, unmapped, fine] = riskRows([
    risk({ minMinor: 5000, maxMinor: 50000 }),
    risk({ ruleId: "PM-GA-001", exposure: "AWAITING_VALUE" }),
    risk({ ruleId: "PM-X", exposure: "UNMAPPED", provisions: [] }),
    risk({ ruleId: "PM-Y", exposure: "NOT_OVERDUE", overdue: false, overdueSubjects: [] }),
  ]);
  assert.equal(range.exposure, "от €50,00 до €500,00");
  assert.match(range.sources, /unconfirmed/);
  assert.equal(range.note, "verify");                                         // the API's note rides on every row
  assert.match(awaiting.exposure, /не е потвърден/);
  assert.doesNotMatch(awaiting.exposure, /€/);                                 // no number the web picks
  assert.equal(unmapped.provisions, "—");
  assert.equal(fine.overdue, "не е просрочено");
  assert.match(riskRows([risk({ exposure: "RANGE" })])[0].exposure, /неизвестна/);   // a range with no sums is not shown as one
  assert.match(RANGES_UNVERIFIED, /конфигурация.*проверени/);
  assert.match(reports, /\{RANGES_UNVERIFIED\}/);
});

test("PM-SEC-005 the register attaches each purpose to its data category, a basis pending counsel is said to await it", () => {
  const rows = registerRows({ rule: "PM-SEC-005", basisQuestion: "#787", entries: [
    { category: "PAYMENTS", holds: "payments", purposes: [{ text: "keep the fund", rules: ["PM-FEE-001"], legalBasis: "PENDING_COUNSEL" }, { text: "audit", rules: [], legalBasis: "LEGAL_OBLIGATION" }] },
    { category: "NEW_ONE", holds: "x", purposes: [] },
  ] });
  assert.deepEqual(rows.map((r) => [r.category, r.purpose]), [["Плащания", "keep the fund"], ["Плащания", "audit"], ["NEW_ONE", "няма записана цел"]]);
  assert.equal(rows[0].basis, "очаква становище на юрист (#787)");
  assert.equal(rows[0].pending, true);
  assert.equal(rows[1].basis, "LEGAL_OBLIGATION");
  assert.equal(rows[2].pending, true);                                         // no purpose is no basis
  assert.match(reports, /processing-register/);
});

test("PM-REG-003 the packet shows all five elements, each present or missing with the API's reason; complete only when all are", () => {
  const all = Object.keys(ELEMENT).map((element) => ({ element, present: true }));
  assert.equal(packetRows({ complete: true, legalDate: "2026-11-01", items: all }).complete, true);
  const p = packetRows({ complete: false, legalDate: "2026-11-01", items: [
    ...all.slice(0, 3),
    { element: "REPAIR_FUND_CONTRIBUTION", present: false, missing: "no tariff version in force" },
    { element: "CERTIFIED_PROTOCOL", present: false, missing: "no document is named", notCheckable: "certification not checkable" },
  ] });
  assert.equal(p.complete, false);
  assert.deepEqual(p.rows.map((r) => r.label), Object.values(ELEMENT));
  assert.equal(p.rows[3].state, "липсва: no tariff version in force");
  assert.equal(p.rows[4].notCheckable, "certification not checkable");
  // an element the API left out is missing, and a packet the API calls complete is not complete without it
  const short = packetRows({ complete: true, legalDate: "2026-11-01", items: all.slice(0, 4) });
  assert.equal(short.complete, false);
  assert.match(short.rows[4].state, /липсва/);
  assert.match(filing, /filings\/\{taskId\}\/packet/);
  assert.match(filing, /unansweredBy\(answer, "пакета на задачата"\)/);
});

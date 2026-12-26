import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { LABEL, MET, NOT_MET, UNKNOWN, catalogueNotice, rows, score } from "./legalHealth.ts";

const page = readFileSync(new URL("../app/(console)/entrance/page.tsx", import.meta.url), "utf8");
const check = (name: string, state: string, reason = `reason of ${name}`, rule = "PM-SYS-008") => ({ check: name, state, reason, rule });
const SIX = [
  check("OVERDUE_FILINGS", "MET"),
  check("INTERNAL_RULES", "NOT_MET", "no internal rules in force", "PM-GOV-016"),
  check("EXPIRED_MANDATES", "MET"),
  check("TECHNICAL_PASSPORT", "UNKNOWN", "no module holds the technical passport yet (maintenance waits on ADR-004)", "PM-MNT-005"),
  check("FUND_ADEQUACY", "UNKNOWN"),
  check("GA_CADENCE", "MET"),
];

test("PM-SYS-008 the score is the API's count of checks met out of its total, with the unknowns named", () => {
  assert.equal(score({ met: 3, of: 6, unknown: 2, checks: SIX }), "3 от 6 изпълнени · 2 неизвестни");
  assert.equal(score({ met: 6, of: 6, unknown: 0, checks: [] }), "6 от 6 изпълнени");
  assert.equal(score({ met: 0, of: 6, unknown: 1, checks: [] }), "0 от 6 изпълнени · 1 неизвестна");
  // the web counts nothing: a count the rows would contradict is still the API's
  assert.equal(score({ met: 5, of: 6, unknown: 0, checks: SIX }), "5 от 6 изпълнени");
});

test("PM-SYS-008 each check shows its state, the API's reason and rule, in the API's order", () => {
  const r = rows({ met: 3, of: 6, unknown: 2, checks: SIX });
  assert.deepEqual(r.map((x) => x.key), SIX.map((c) => c.check));
  assert.deepEqual(r.map((x) => x.state), [MET, NOT_MET, MET, UNKNOWN, UNKNOWN, MET]);
  assert.deepEqual(r[1], { key: "INTERNAL_RULES", label: "Правилник за вътрешния ред", state: "не е изпълнено", tone: "crit",
    reason: "no internal rules in force", rule: "PM-GOV-016" });
  assert.equal(r[3].reason, SIX[3].reason);
  assert.equal(r[3].rule, "PM-MNT-005");
  for (const c of SIX) assert.ok(LABEL[c.check], c.check);
});

test("PM-SYS-008 UNKNOWN reads as unknown, never as met; an unfamiliar state or check is not read as met either", () => {
  const [u, odd] = rows({ met: 0, of: 2, unknown: 1, checks: [check("FUND_ADEQUACY", "UNKNOWN"), check("NEW_CHECK", "PARTIAL")] });
  assert.equal(u.state, "неизвестно");
  assert.equal(u.tone, "warn");
  assert.notEqual(u.state, MET);
  assert.deepEqual([odd.label, odd.state, odd.tone], ["NEW_CHECK", UNKNOWN, "warn"]);
});

test("PM-SYS-008 the dashboard reads the compliance module's health once and shows its card; the read fails alone", () => {
  assert.equal(page.match(/\/api\/compliance\/entrances\/\{entranceId\}\/health/g)?.length, 1);
  assert.match(page, /health: health\?\.data \? \{ score: score\(health\.data\), rows: rows\(health\.data\), catalogue: catalogueNotice\(health\.data\.catalogue\) \} : \{ failed: unansweredBy\(health, "правното здраве на входа"\) \}/);
  assert.match(page, /<div className="kv-head">Правно здраве<\/div>/);
  assert.match(page, /\{r\.reason\} · \{r\.rule\}/);
  assert.match(page, /<Health health=\{health\} \/>/);
});

test("PM-LAW-006 an unapproved catalogue version is a warning naming the version and that it has no legal sign-off", () => {
  const unsigned = { version: "1.9", signOff: "RELEASED_WITHOUT_SIGN_OFF", approvedBy: null, approvedOn: null, sources: [] };
  assert.deepEqual(catalogueNotice(unsigned), { warn: true, text: "Каталог на правилата, версия 1.9 — без правна заверка" });
  assert.equal(catalogueNotice({ ...unsigned, signOff: "SOMETHING_NEW" }).warn, true);   // only APPROVED is approved
});

test("PM-LAW-006 an approved catalogue version names the approver and the ДВ references", () => {
  const n = catalogueNotice({ version: "2.0", signOff: "APPROVED", approvedBy: "A. Counsel", approvedOn: "2027-01-31",
    sources: [{ act: "ЗУЕС", issue: "ДВ бр. 82/2023", article: "чл. 17" }, { act: "ЗУЕС", issue: "ДВ бр. 6/2009", article: "§ 1" }] });
  assert.deepEqual(n, { warn: false,
    text: "Каталог на правилата, версия 2.0 — заверен от A. Counsel на 31.01.2027 · ЗУЕС, ДВ бр. 82/2023, чл. 17; ЗУЕС, ДВ бр. 6/2009, § 1" });
});

test("PM-LAW-006 the dashboard's health card shows the catalogue's notice, the warning as an alert", () => {
  assert.match(page, /health\.catalogue\.warn\s+\? <div role="alert"/);
  assert.match(page, /\{health\.catalogue\.text\} · PM-LAW-006/);
});

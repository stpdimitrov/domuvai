import assert from "node:assert/strict";
import { test } from "node:test";
import { bulstatLine, bulstatOf, bulstatRefused, contractShown, insuranceShown, policyOf, policyRefused, renewalNote } from "./firmRecords.ts";
import { filingRow } from "./filingTasks.ts";

const answer = (status: number, error?: unknown) => ({ error, response: { status } });
const M = "11111111-2222-3333-4444-555555555555";
const E = "66666666-7777-8888-9999-000000000000";

test("PM-REG-005 the BULSTAT is sent as typed and kept with the association; without one it cannot apply for a grant", () => {
  assert.deepEqual(bulstatOf({ code: " 175074752 ", registeredOn: "2026-12-01", authorityRef: "АВ 2026/1" }), { code: "175074752", registeredOn: "2026-12-01", authorityRef: "АВ 2026/1" });
  assert.deepEqual(bulstatOf({ code: "", registeredOn: "", authorityRef: "" }), {});   // left for the API to refuse in its words
  assert.equal(bulstatLine({ applicantEligible: false, applicantIneligibleReason: "no BULSTAT recorded (PM-REG-005)" }),
    "Няма вписан БУЛСТАТ · не може да кандидатства за финансиране: no BULSTAT recorded (PM-REG-005)");
  assert.equal(bulstatLine({ bulstat: { code: "175074752", registeredOn: "2026-12-01", authorityRef: "АВ" }, applicantEligible: true }),
    "БУЛСТАТ 175074752 · вписан на 01.12.2026 · АВ · може да кандидатства за финансиране");
  assert.ok(bulstatRefused(answer(409, { error: "the entrance has no association agreement recorded", rule: "PM-REG-005" })).startsWith("Първо се вписва споразумението"));
  assert.ok(bulstatRefused(answer(400, { error: "the BULSTAT code is required: 9 or 13 digits" })).includes("9 or 13 digits"));
  assert.ok(bulstatRefused(answer(403, { error: "x", rule: "PM-SEC-001" })).startsWith("Нямате право"));
});

test("PM-PMC-006 the contract's end date is shown, the cap and any warning are the API's, and nothing renews automatically", () => {
  assert.deepEqual(contractShown({ on: "2026-12-19", warnings: [] }), { none: "Към 19.12.2026 няма договор на фирма в сила." });
  const shown = contractShown({ on: "2026-12-19", mandateId: M, validFrom: "2026-01-01", validTo: "2029-01-01", maxTermMonths: 7,
    warnings: [{ rule: "PM-PMC-006", message: "runs past the cap" }], renewal: "automatic renewal is not applied (PM-PMC-006)" });
  assert.ok("term" in shown);
  assert.equal(shown.term, `Договор от 01.01.2026 до 01.01.2029 · мандат ${M}`);
  assert.equal(shown.cap, "Най-дълъг срок към началото му: 7 месеца — по-дълъг се брои само дотам (чл. 19 ал. 8 ЗУЕС, непотвърдено)");    // the API's figure, whatever it is
  assert.deepEqual(shown.warnings, ["PM-PMC-006: runs past the cap"]);
  assert.ok(shown.renewal.startsWith("Автоматично подновяване: клаузата е нищожна и не се прилага"));
  const uncapped = contractShown({ on: "2026-12-19", mandateId: M, validFrom: "2026-01-01", validTo: "2027-01-01", warnings: [] });
  assert.ok("term" in uncapped && uncapped.cap === undefined && uncapped.warnings.length === 0);
});

test("PM-PMC-003 the policy is sent with its dates; a gap is the company NON_COMPLIANT, as the API judges it", () => {
  const typed = { mandate: M, insurer: " ЗК ", policyNo: "P-1", coverFrom: "2026-01-01", coverTo: "2026-12-31", concludedOn: "2025-12-20", submittedOn: "", supersedes: "" };
  assert.deepEqual(policyOf(typed), { mandateId: M, body: { insurer: "ЗК", policyNo: "P-1", coverFrom: "2026-01-01", coverTo: "2026-12-31", concludedOn: "2025-12-20" } });
  assert.ok("refused" in policyOf({ ...typed, mandate: "x" }));
  assert.ok("refused" in policyOf({ ...typed, supersedes: "not-an-id" }));
  const gap = insuranceShown({ on: "2026-12-19", status: "NON_COMPLIANT", breaches: ["GAP", "LATE_SUBMISSION"], policies: [
    { policyId: E, insurer: "ЗК", policyNo: "P-1", coverFrom: "2026-01-01", coverTo: "2026-06-30", concludedOn: "2025-12-20" }] });
  assert.equal(gap.compliant, false);
  assert.equal(gap.status, "Фирмата е в нарушение (NON_COMPLIANT) към 19.12.2026: прекъсване на покритието, представена след срока");
  assert.equal(gap.policies[0], `ЗК · полица P-1 · покритие 01.01.2026 – 30.06.2026 · сключена 20.12.2025 · непредставена · запис ${E}`);
  assert.equal(insuranceShown({ on: "2026-12-19", status: "COMPLIANT", breaches: [], policies: [] }).compliant, true);
  assert.ok(policyRefused(answer(400, { error: "only the firm's own mandate (PMC) carries its liability insurance (PM-PMC-003)", rule: "PM-PMC-003" })).includes("PM-PMC-003"));
});

test("PM-REG-001 each filing task shows its hard due date as stored and links to its packet, the evidence slot", () => {
  const row = filingRow({ taskId: M, kind: "FIRST_FILING", electedOn: "2026-11-02", dueOn: "2026-12-02", lastDay: "2026-12-02", status: "OVERDUE", packetComplete: false, ruleId: "PM-REG-001" }, E);
  assert.equal(row.what, "първоначално вписване · след избора на 02.11.2026");
  assert.equal(row.due, "срок 02.12.2026 · просрочена");
  assert.equal(row.overdue, true);
  assert.equal(row.packet, "пакетът не е пълен");
  assert.equal(row.href, `/compliance/filing?entrance=${E}&task=${M}`);
  assert.equal(filingRow({ taskId: M, kind: "CHANGE_NOTICE", electedOn: "2026-11-02", dueOn: "2026-12-02", lastDay: "2026-12-02", status: "FILED", ruleId: "PM-REG-001" }, E).packet, "");
});

test("PM-SYS-006 a filing lodged with its acknowledgement to follow is said so, and past its due day it is still overdue", () => {
  const task = { taskId: M, kind: "FIRST_FILING" as const, electedOn: "2026-11-02", dueOn: "2026-12-02", lastDay: "2026-12-02", packetComplete: false, ruleId: "PM-REG-001", lodgedOn: "2026-11-30" };
  assert.equal(filingRow({ ...task, status: "FILED_ACK_PENDING" }, E).due, "срок 02.12.2026 · подадена, очаква се потвърждение");
  const late = filingRow({ ...task, status: "OVERDUE" }, E);
  assert.equal(late.due, "срок 02.12.2026 · просрочена · подадена на 30.11.2026, потвърждението предстои");
  assert.equal(late.overdue, true);
});

test("PM-PMC-006 the API's new-manager reminder is shown beside the over-cap warning, each in its words", () => {
  const shown = contractShown({ on: "2026-12-19", mandateId: M, validFrom: "2025-01-01", validTo: "2030-01-01", maxTermMonths: 7,
    warnings: [{ rule: "PM-PMC-006", message: "counts only to 2027-01-01" }, { rule: "PM-PMC-006", message: "a new manager is to be elected" }] });
  assert.ok("term" in shown);
  assert.deepEqual(shown.warnings, ["PM-PMC-006: counts only to 2027-01-01", "PM-PMC-006: a new manager is to be elected"]);
});

const coming = { length: 1, unit: "MONTHS" as const, source: "Наредба чл. 15", start: "NOT_SET" as const, startsWhen: "the day is open" };

test("PM-PMC-002 a valid entry says the API's last day to apply, reminder stage and coming term; its start is not set", () => {
  const entry = { entryId: M, mandateId: M, traderEik: "123456789", recordedAt: "2026-12-01T00:00:00Z", registerNo: "R-1", validUntil: "2028-03-05" };
  const said = renewalNote({ pmRegistration: "VALID", entry, renewal: { dueOn: "2028-03-05", lastDay: "2028-02-05", reminderDays: 90, coming } });
  assert.deepEqual(said, [
    "Вписване № R-1, валидно до 05.03.2028.",
    "Подновяването се заявява най-късно на 05.02.2028 — денят е броен по предстоящия срок (по-строгият прочит).",
    "Напомняне за подновяване: етап 90 дни преди последния ден за заявяване.",
    "Предстои: 1 месец — Наредба чл. 15 · непотвърден от юрист · началната дата не е определена (the day is open)",
  ]);
  // Nothing served beyond the entry is nothing said: no day, stage or term of the web's own.
  assert.deepEqual(renewalNote({ pmRegistration: "VALID", entry }), ["Вписване № R-1, валидно до 05.03.2028."]);
  assert.equal(renewalNote({ pmRegistration: "EXPIRED", entry }), null);
  assert.equal(renewalNote({ pmRegistration: "MISSING" }), null);
  assert.equal(renewalNote({}), null);
});

const task = { taskId: M, electedOn: "2026-11-02", dueOn: "2026-12-02", lastDay: "2026-12-02", status: "DUE" as const, ruleId: "PM-REG-001" };

test("PM-REG-001 a first filing says the API's last day, its unconfirmed term and the coming one with no start", () => {
  const row = filingRow({ ...task, kind: "FIRST_FILING", term: { length: 1, unit: "MONTHS", source: "чл. 46б ЗУЕС", confirmed: false }, coming }, E);
  assert.deepEqual(row.terms, [
    "последен ден за подаване 02.12.2026",
    "Срок към деня на избора: 1 месец — чл. 46б ЗУЕС · непотвърден от юрист",
    "Предстои: 1 месец — Наредба чл. 15 · непотвърден от юрист · началната дата не е определена (the day is open)",
  ]);
  assert.deepEqual(filingRow({ ...task, kind: "FIRST_FILING" }, E).terms, ["последен ден за подаване 02.12.2026"]);
});

test("PM-REG-002 a change notice says its term in days, and a confirmed term carries no mark", () => {
  const row = filingRow({ ...task, kind: "CHANGE_NOTICE", term: { length: 14, unit: "DAYS", source: "чл. 46б ЗУЕС", confirmed: true } }, E);
  assert.equal(row.terms[1], "Срок към деня на избора: 14 дни — чл. 46б ЗУЕС");
});

import assert from "node:assert/strict";
import { test } from "node:test";
import { correctionLine, correctionOf, disclosureLine, disclosureOf, readLine, runSuperseded, supersededBasis } from "./bookRecords.ts";

const typed = { decisionText: "Вноска 6,00 €", protocolDate: "2026-03-12", protocolRef: "т. 4", archiveLocation: "папка", custodian: "" };

test("PM-SEC-004 a decision is corrected by a new record with a reason, the old one kept and said to be superseded", () => {
  assert.ok("refused" in correctionOf("  ", typed));   // no reason, no correction
  assert.deepEqual(correctionOf(" грешна сума ", typed), {
    body: { reason: "грешна сума", decision: { decisionText: "Вноска 6,00 €", protocolDate: "2026-03-12", protocolRef: "т. 4", archiveLocation: "папка" } },
  });
  assert.equal(correctionLine({ supersededBy: "abcdef0123456789" }), "Заменено с поправка abcdef01 — не се посочва вече.");
  assert.equal(correctionLine({ supersedes: "0123456789", correctionReason: "грешна сума" }), "Поправка на 01234567 · причина: грешна сума");
  assert.equal(correctionLine({}), null);
  assert.equal(readLine({ id: "r", at: "2026-12-01T10:15:00Z", outcome: "SERVED", readOf: "d", actor: "fedcba9876543210", ruleId: "PM-SEC-002" }),
    "2026-12-01 10:15 · fedcba98 · SERVED · PM-SEC-002");
});

test("PM-FEE-012 a tariff whose decision was corrected names the record that superseded it; one never corrected says nothing", () => {
  assert.equal(supersededBasis({ basisSupersededBy: "1234567890ab" }), "Решението, на което се основава, е поправено — заменено с 12345678. Сумите остават, както са начислени.");
  assert.equal(supersededBasis({}), null);
});

test("PM-SEC-003 a disclosure to the Ministry carries the legal basis and the requesting officer, or is not sent", () => {
  const t = { requestingBody: "СДВР", officerName: "Иван Петров", officerPosition: "инспектор", legalBasis: "чл. 7 ал. 4 ЗУЕС", requestReference: "рег. 55", requestDate: "2026-12-10", unitIds: "", allUnits: true };
  assert.deepEqual(disclosureOf(t), { body: { requestingBody: "СДВР", officerName: "Иван Петров", officerPosition: "инспектор", legalBasis: "чл. 7 ал. 4 ЗУЕС", requestReference: "рег. 55", requestDate: "2026-12-10", allUnits: true } });
  assert.ok("refused" in disclosureOf({ ...t, legalBasis: " " }));
  assert.ok("refused" in disclosureOf({ ...t, officerName: "" }));
  assert.ok("refused" in disclosureOf({ ...t, allUnits: false }));
  assert.deepEqual((disclosureOf({ ...t, allUnits: false, unitIds: "a, b" }) as { body: { unitIds: string[] } }).body.unitIds, ["a", "b"]);
  const shown = disclosureLine({ ...t, id: "x", actor: "a", at: "2026-12-11T08:00:00Z", disclosedOn: "2026-12-11", allUnits: true, unitIds: [] });
  assert.equal(shown, "11.12.2026 · СДВР, Иван Петров (инспектор) · основание: чл. 7 ал. 4 ЗУЕС · искане рег. 55 от 10.12.2026 · всички обекти");
});

test("PM-FEE-012 the issued charge run of a month whose decision was corrected says so; another month's run or an uncorrected one says nothing", () => {
  const issued = [{ period: "2026-09", basisSupersededBy: "abcdef1234567890" }, { period: "2026-10" }];
  assert.equal(runSuperseded(issued, "2026-09"), "Решението, на което се основава, е поправено — заменено с abcdef12. Сумите остават, както са начислени.");
  assert.equal(runSuperseded(issued, "2026-10"), null);
  assert.equal(runSuperseded(issued, "2026-11"), null);
});

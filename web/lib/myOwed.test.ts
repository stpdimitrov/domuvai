import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { certificateDetail, certificateHref, debtLines, myInterest, OLDEST_FIRST, owedView } from "./myOwed.ts";

const src = (f: string) => readFileSync(new URL(`../app/(resident)/my/statement/[unitId]/${f}`, import.meta.url), "utf8");
const arrears = {
  asOf: "2026-12-31", totalMinor: 123456, advanceMinor: 100, netMinor: 123356, remittedMinor: 0,
  buckets: [{ band: "0-30", amountMinor: 56 }, { band: "90+", amountMinor: 123400 }], oldestDebt: { dueOn: "2026-06-15", overdueDays: 199 },
};

test("PM-SEC-002 the new reads are asked only inside the owner's gate, and only for the unit on the page", () => {
  const gate = src("OwnerDebts.tsx");
  const at = gate.indexOf("if (!entranceId) return null");
  assert.ok(at > 0 && gate.indexOf("<Owed ") > at && gate.indexOf("<Certificate ") > at);
  assert.doesNotMatch(src("page.tsx"), /<Owed |<Certificate |\/arrears|open-debts|default-interest/);
});

test("PM-DEBT-001 the ageing bands and the oldest debt are the API's, in its order", () => {
  const v = owedView(arrears);
  assert.deepEqual(v.bands, ["0–30 дни: €0,56", "над 90 дни: €1.234,00"]);
  assert.match(v.oldest, /15\.06\.2026 — просрочено с 199 дни/);
  assert.doesNotMatch(v.totals, /опростено/);
  assert.match(owedView({ ...arrears, remittedMinor: 500 }).totals, /опростено по решение на ОС €5,00/);
});

test("PM-FEE-016 minor units are formatted by integer arithmetic", () => {
  assert.equal(owedView(arrears).totals, "Дължимо €1.234,56 · аванс €1,00 · нетно €1.233,56");
});

test("PM-SYS-004 the days shown are the API's; only the server's Sofia today is sent as asOf", () => {
  assert.equal(owedView({ ...arrears, asOf: "2027-01-01" }).heading, "Към 01.01.2027");
  const owed = src("Owed.tsx");
  assert.match(owed, /asOf = sofiaToday\(\)/);
  assert.doesNotMatch(owed, /new Date|Date\.now|"use client"/);
});

test("PM-DEBT-008 open debts keep the API's order, and the order of allocation is said beside them", () => {
  assert.deepEqual(debtLines([
    { debtDate: "2026-05-01", dueOn: "2026-06-15", outstandingMinor: 900 }, { debtDate: "2026-11-01", outstandingMinor: 1 },
  ]), ["Задължение от 01.05.2026 · падеж 15.06.2026 · остава €9,00", "Задължение от 01.11.2026 · без падеж — решението не е обявено · остава €0,01"]);
  assert.match(OLDEST_FIRST, /най-старото/);
  assert.match(src("Owed.tsx"), /\{OLDEST_FIRST\}/);
});

test("PM-DEBT-006 while the law holds no rate the API's words are shown, and no figure", () => {
  const got = myInterest({ response: { status: 409 }, error: { error: "awaiting value", rule: "PM-DEBT-006" } });
  assert.deepEqual(got, { said: "API отказа лихвата за забава: PM-DEBT-006: awaiting value" });
  assert.ok("said" in myInterest(null));
  const figures = myInterest({ response: { status: 200 }, data: {
    on: "2026-12-31", totalMinor: 7, basisHash: "h", lawVersion: "l", engineVersion: "e",
    charges: [{ debtDate: "2026-05-01", dueOn: "2026-06-15", unpaidMinor: 900, interestMinor: 7,
      segments: [{ from: "2026-06-16", through: "2026-12-31", baseMinor: 900, interestMinor: 7 }] }],
  } });
  assert.ok("total" in figures && figures.total.includes("€0,07") && figures.charges[0].lines.length === 2);
});

test("PM-DEBT-007 one certificate shows the figures frozen at issue and what they were computed under", () => {
  const d = certificateDetail({ certificateId: "c", unitId: "u", issuedOn: "2026-10-05", totalMinor: 1000, advanceMinor: 250, netMinor: 750, basisHash: "h", lawVersion: "l", engineVersion: "e" });
  assert.equal(d.heading, "Удостоверение от 05.10.2026");
  assert.deepEqual(d.figures.map(([, v]) => v), ["€10,00", "€2,50", "€7,50"]);
  assert.equal(d.signed, "Подписано от: подписалият не е посочен");
  assert.equal(d.trace, "закон l · двигател e · хеш на основата h");
  assert.equal(certificateHref("u 1", "c/2"), "/my/statement/u%201?certificate=c%2F2");
});

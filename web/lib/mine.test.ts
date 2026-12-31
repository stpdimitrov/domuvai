import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { blocks, emptyStatement, lineText, myArrears, myCertificates, noRemissions, owes, refusedStatement, REMISSIONS, remissionLines, shareOf, type MyUnitRow } from "./mine.ts";
import { byPeriod, type StatementLine } from "./statement.ts";

const row = (o: Partial<MyUnitRow>): MyUnitRow => ({ unitId: "11111111-1111-1111-1111-111111111111", entranceLabel: "Вх. А", designation: "ап. 4", unitType: "APARTMENT", titleRole: "OWN", share: "1", ...o });
const line = (o: Partial<StatementLine>): StatementLine => ({ period: "2026-11", component: "MAINTENANCE", allocationKey: "PER_PERSON", quantity: 3, amountMinor: 1860, derivation: "3 person(s)", ...o });

test("PM-SEC-002 only an OWN row links to Моята сметка, a USR row is labelled and links nowhere", () => {
  const [own, usr] = blocks([row({}), row({ unitId: "22222222-2222-2222-2222-222222222222", titleRole: "USR" })]);
  assert.equal(own.statementHref, "/my/statement/11111111-1111-1111-1111-111111111111");
  assert.equal(own.roleLabel, "собственик");
  assert.equal(usr.statementHref, null);
  assert.equal(usr.roleLabel, "ползвател");
  assert.equal(blocks([row({ titleRole: "XYZ" })])[0].statementHref, null);        // an unknown title links nowhere
  assert.equal(shareOf("0.5"), "1/2");
  assert.equal(shareOf("1"), null);
  assert.equal(blocks([row({ share: "0.25" })])[0].share, "1/4");
});

test("PM-SEC-002 a refused statement shows no figure and names no other unit", () => {
  for (const s of [403, 404, 500]) {
    const said = refusedStatement(s);
    assert.equal(said, "Сметката още не е налична");
    assert.doesNotMatch(said, /€|\d/);
  }
  assert.match(refusedStatement(401), /^Входът ви не беше приет/);
  assert.doesNotMatch(refusedStatement(null), /€|\d/);
  const page = readFileSync(new URL("../app/(resident)/my/statement/[unitId]/page.tsx", import.meta.url), "utf8");
  assert.match(page, /refusedStatement\(/);
  assert.doesNotMatch(page, /error\.|\.message/);                                    // none of the api's words are shown
  assert.equal((page.match(/api\.GET\(/g) ?? []).length, 1);                         // one read, never another unit
});

test("PM-FEE-018 every line shows its stream, key, count and amount in Bulgarian", () => {
  assert.deepEqual(lineText(line({})), { what: "Поддръжка", how: "на живущ · 3", amount: "€18,60" });
  assert.deepEqual(lineText(line({ component: "MANAGEMENT", allocationKey: "BY_IDEAL_PARTS", quantity: 1, amountMinor: 450 })), { what: "Управление", how: "по идеални части · 1", amount: "€4,50" });
  assert.equal(lineText(line({ allocationKey: "METERED", item: "Вода" })).what, "Поддръжка · Вода");
  assert.doesNotMatch(JSON.stringify(lineText(line({}))), /person/);                  // the English derivation is not shown
  const ps = byPeriod([line({}), line({ period: "2026-10" }), line({ allocationKey: "METERED", item: "Вода" })]);
  assert.equal(ps[0].keyed.length + ps[0].metered.length, 2);                         // metered stands apart, none dropped
});

test("PM-FEE-018 a line shows the api's Bulgarian derivation under its name", () => {
  const t = lineText(line({ derivationBg: "3 души × 6,20 €", rateMinor: 620 }));
  assert.deepEqual(t, { what: "Поддръжка", how: "3 души × 6,20 €", amount: "€18,60" });
  assert.equal(lineText(line({ allocationKey: "BY_IDEAL_PARTS", quantity: 3, derivationBg: "дял от 1 200,00 € по брой души · 3 души" })).how, "дял от 1 200,00 € по брой души · 3 души");
  const page = readFileSync(new URL("../app/(resident)/my/statement/[unitId]/page.tsx", import.meta.url), "utf8");
  assert.match(page, /t\.how/);                                                       // the page renders what lineText worded
  assert.doesNotMatch(page, /\.derivation\b/);                                         // never the api's English derivation
});

test("PM-FEE-018 a line with no Bulgarian derivation falls back to its key and count, never the English text", () => {
  for (const none of [{}, { derivationBg: null }, { derivationBg: "" }, { derivationBg: "  " }]) {
    const t = lineText(line({ derivation: "3 person(s) x 6.20", ...none }));
    assert.equal(t.how, "на живущ · 3");
    assert.doesNotMatch(JSON.stringify(t), /person/);
  }
});

test("PM-FEE-016 a line's amount is its minor units formatted, with no float arithmetic", () => {
  assert.equal(lineText(line({ amountMinor: 123456 })).amount, "€1.234,56");
  assert.equal(lineText(line({ amountMinor: 5 })).amount, "€0,05");
});

test("PM-FEE-018 an empty statement says nothing is charged, not an error", () => {
  assert.equal(emptyStatement, "Няма начислени суми");
  assert.deepEqual(byPeriod([]), []);
  assert.equal(owes(0), "Нямате дължими суми");
  assert.equal(owes(-500), "Имате преплатено €5,00");
});

test("PM-FEE-016 a balance in minor units is shown as €24,80 with no float arithmetic", () => {
  assert.equal(owes(2480), "Дължите €24,80");
  assert.equal(owes(100000), "Дължите €1.000,00");
  const code = readFileSync(new URL("./mine.ts", import.meta.url), "utf8").replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, "");
  assert.doesNotMatch(code, /parseFloat|toFixed|Math\.|\/ ?100|\* ?100/);
});

const statementPage = () => readFileSync(new URL("../app/(resident)/my/statement/[unitId]/page.tsx", import.meta.url), "utf8");

test("PM-FEE-018 the resident's statement lists each remission with its day, amount and the decision it cites, in the api's order", () => {
  const said = remissionLines([
    { valueDate: "2026-11-20", decisionId: "ОС-2026-07", amountMinor: 8000 },
    { valueDate: "2026-12-01", decisionId: "d-2", amountMinor: 1205 },
  ]);
  assert.deepEqual(said, ["20.11.2026 · опростено €80,00 · по решение ОС-2026-07", "01.12.2026 · опростено €12,05 · по решение d-2"]);
  assert.deepEqual(remissionLines([]), []);
  const page = statementPage();
  assert.match(page, /remissionLines\(r\.data\.remissions\)/);                       // from the same one read, the api's list
  assert.match(page, /r\.data\.remissions\.length === 0 \? <p>\{noRemissions\}<\/p>/);   // none is said, not left blank
  assert.equal(noRemissions, "Няма опростени суми");
  assert.equal((page.match(/api\.GET\(/g) ?? []).length, 1);                          // the statement read only: no other unit, no other call
});

test("PM-DEBT-010 a remission on the resident's statement is said as remitted by the assembly, apart from the charges and never as a payment", () => {
  for (const t of remissionLines([{ valueDate: "2026-11-20", decisionId: "d-1", amountMinor: 8000 }])) {
    assert.match(t, /опростено .* по решение d-1$/);
    assert.doesNotMatch(t, /плат/);
  }
  assert.match(REMISSIONS, /общото събрание/);
  const page = statementPage();
  assert.ok(page.indexOf("{REMISSIONS}") > page.indexOf("periods.map("), "the remissions stand after the periods' charges, apart");
  assert.doesNotMatch(page.slice(page.indexOf("{REMISSIONS}")), /amountMinor|balanceMinor|reduce\(/);   // the web sums none of them
});

test("PM-DEBT-012 the owner reads the balances before and after a transfer apart, with no party id", () => {
  const owners = (partyId: string) => [{ partyId, share: "1" }];
  const b = myArrears([
    { until: "2026-06-01", owners: owners("seller"), chargedMinor: 5000, settledMinor: 1000, outstandingMinor: 4000 },
    { from: "2026-06-01", owners: owners("buyer"), chargedMinor: 2000, settledMinor: 2000, outstandingMinor: 0 },
  ], "2026-12-30");
  assert.deepEqual(b.map((x) => x.heading), ["Преди прехвърлянето на 01.06.2026", "След прехвърлянето на 01.06.2026"]);
  assert.deepEqual(b.map((x) => x.owners), ["собственик · дял 1", "собственик · дял 1"]);
  assert.match(b[0].figures, /остава €40,00/);
  assert.doesNotMatch(JSON.stringify(b), /seller|buyer/);
});

test("PM-DEBT-007 an issued certificate is shown dated, signed and with the figures frozen at issue", () => {
  const [c] = myCertificates([{ certificateId: "c1", unitId: "u1", issuedOn: "2026-12-05", issuedBy: "p1",
    totalMinor: 5000, advanceMinor: 1200, netMinor: 3800, basisHash: "h", lawVersion: "l", engineVersion: "e" }]);
  assert.equal(c.on, "05.12.2026");
  assert.equal(c.signed, "издателя");
  assert.deepEqual(c.figures.map(([, v]) => v), ["€50,00", "€12,00", "€38,00"]);
});

test("PM-SEC-002 the owner's debts are read for the unit of the path only, and only where the person's units say they own it", () => {
  const c = readFileSync(new URL("../app/(resident)/my/statement/[unitId]/OwnerDebts.tsx", import.meta.url), "utf8");
  assert.match(c, /u\.unitId === unitId && u\.titleRole === "OWN"/);
  assert.ok(c.indexOf("if (!entranceId) return null") < c.indexOf("/arrears-by-owner"), "nothing is asked for a unit the person does not own");
  assert.equal((c.match(/api\.GET\(/g) ?? []).length, 3);
  assert.doesNotMatch(c, /api\.POST|partyId/);
});

test("PM-SEC-002 an occupant's row has no share and links its statement, no declaration and no entrance page", () => {
  const [b] = blocks([row({ titleRole: "OCC", share: undefined })]);
  assert.deepEqual([b.roleLabel, b.share, b.statementHref, b.declarationHref, b.buildingHref], ["обитател", null, `/my/statement/${b.unitId}`, null, null]);
});

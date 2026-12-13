import assert from "node:assert/strict";
import { test } from "node:test";
import { nameDays, ownerBlocks, STAYS, type OwnerPeriod } from "./arrearsByOwner.ts";

const transferred: OwnerPeriod[] = [
  { until: "2026-05-15", owners: [{ partyId: "p-old", share: "1.0" }], chargedMinor: 30000, settledMinor: 12050, outstandingMinor: 17950 },
  { from: "2026-05-15", owners: [{ partyId: "p-a", share: "0.5" }, { partyId: "p-b", share: "0.5" }], chargedMinor: 8000, settledMinor: 0, outstandingMinor: 8000 },
];
const names = { "p-old": "Иван Петров", "p-a": "Елена Колева" };

test("PM-DEBT-012 the pre-transfer and post-transfer balances are shown apart, each with its own owners and figures", () => {
  const [before, after] = ownerBlocks(transferred, names, "2026-10-01");
  assert.deepEqual(before, {
    heading: "Преди прехвърлянето на 15.05.2026",
    span: "от началото до 14.05.2026",
    owners: "Иван Петров · дял 1,0",
    figures: "начислено €300,00 · погасено €120,50 · остава €179,50",
  });
  assert.deepEqual(after, {
    heading: "След прехвърлянето на 15.05.2026",
    span: "от 15.05.2026 до 01.10.2026",
    owners: "Елена Колева · дял 0,5; p-b · дял 0,5",   // no name served: the id stands, never a name of another party
    figures: "начислено €80,00 · погасено €0,00 · остава €80,00",
  });
});

test("PM-DEBT-012 the earlier owners' debt is not carried to the new owners: each block shows only its own outstanding", () => {
  const blocks = ownerBlocks(transferred, names, "2026-10-01");
  assert.ok(blocks[1].figures.endsWith("остава €80,00"));
  assert.ok(!blocks[1].figures.includes("€179,50") && !blocks[1].figures.includes("€259,50"));
  assert.match(STAYS, /не преминава автоматично към новия собственик/);
});

test("PM-DEBT-012 a unit with no transfer on record is one block, said as such", () => {
  const [only, ...rest] = ownerBlocks([{ owners: [{ partyId: "p-old", share: "1" }], chargedMinor: 500, settledMinor: 500, outstandingMinor: 0 }], names, "2026-10-01");
  assert.equal(rest.length, 0);
  assert.equal(only.heading, "Без вписано прехвърляне");
  assert.equal(only.span, "от началото до 01.10.2026");
});

test("PM-DEBT-012 a middle period is headed by the transfer that began it and ends the day before the next one", () => {
  const three: OwnerPeriod[] = [transferred[0], { ...transferred[1], until: "2026-08-01" }, { from: "2026-08-01", owners: [], chargedMinor: 0, settledMinor: 0, outstandingMinor: 0 }];
  const blocks = ownerBlocks(three, names, "2026-10-01");
  assert.equal(blocks[1].span, "от 15.05.2026 до 31.07.2026");
  assert.equal(blocks[2].owners, "без вписан собственик");
});

test("PM-DEBT-012 the owners' names are read on each period's own days — the earlier owners on the day before the transfer", () => {
  assert.deepEqual(nameDays(transferred, "2026-10-01"), ["2026-05-14", "2026-05-15"]);
  assert.deepEqual(nameDays([{ owners: [], chargedMinor: 0, settledMinor: 0, outstandingMinor: 0 }], "2026-10-01"), ["2026-10-01"]);
});

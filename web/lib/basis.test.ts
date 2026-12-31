import assert from "node:assert/strict";
import { test } from "node:test";
import { asPreviewed, fundFloorWords, groundWords, lineWords, missingReadingWords, multipleWords, otherWarnings, runKey, runRequest } from "./basis.ts";

test("PM-FEE-012 the body asked for carries no lines, only the run's own fields", () => {
  assert.deepEqual(runRequest("2027-01"), { period: "2027-01", legalDate: "2027-01-01" });
});

test("PM-FEE-012 a line of the version in force is shown as the API stored it", () => {
  assert.equal(lineWords({ stream: "MANAGEMENT", key: "PER_PERSON", rateMinor: 600 }), "управление €6,00/живущ");
  assert.equal(lineWords({ stream: "REPAIR_FUND", key: "BY_IDEAL_PARTS", totalMinor: 60000 }), "фонд „Ремонт“ €600,00 по идеални части");
});

test("PM-FEE-015 the run issued is held to the one previewed: another version or period gives another key", () => {
  const key = runKey("v-1", runRequest("2027-01"));
  assert.ok(asPreviewed(key, "v-1", runRequest("2027-01")));
  for (const [previewed, version, period] of [[key, "v-2", "2027-01"], [key, "v-1", "2027-02"], ["", "v-1", "2027-01"]])
    assert.ok(!asPreviewed(previewed, version, runRequest(period)));
});

test("PM-FEE-010 a run sends no multiple and no decision for one", () => {
  assert.ok(!Object.keys(runRequest("2027-01")).some((k) => k.startsWith("businessMultipli")));
});

test("PM-FEE-010 a unit's multiple is the version's in force, and none for a unit at the standard rate", () => {
  const version = { businessMultiples: [{ unitId: "u-1", multiple: 4 }] };
  const shop = { businessUse: true, separateEntrance: false };
  assert.equal(multipleWords(version, "u-1", shop), "×4");
  assert.equal(multipleWords(version, "u-1"), "×4");   // the registry unread: the version's figure stands
  assert.equal(multipleWords(version, "u-2", shop), "—");
  assert.equal(multipleWords(version, "u-1", { ...shop, separateEntrance: true }), "—");
  assert.equal(multipleWords(version, "u-1", { ...shop, businessUse: false }), "—");
});

test("PM-FEE-017 each reading the preview reports missing is shown, the unit by its designation", () => {
  const run = { charges: [{ unitId: "u1", designation: "ап. 1" }], missingReadings: [{ unitId: "u1", item: "WATER" }, { unitId: "u9", item: "WATER" }] } as never;
  const words = missingReadingWords(run);
  assert.equal(words.length, 2);
  assert.match(words[0], /Вода на обект ап\. 1/);
  assert.match(words[1], /обект u9/);
  assert.deepEqual(missingReadingWords({ charges: [], missingReadings: [] } as never), []);
});

test("PM-FUND-002 a preview below the floor, one not checked and one that meets it are shown as served", () => {
  const below = fundFloorWords({ fundFloor: { checked: true, floorMinor: 200000, readOn: "2027-01-01", lawVersion: "v", units: [{ unitId: "u-1", designation: "Ап. 1", unitChargeMinor: 5 }, { unitId: "u-2", designation: "Ап. 2", unitChargeMinor: 123456 }] } });
  assert.ok(below?.warning);
  assert.match(below.head, /ще бъде отказано.*€2\.000,00.*2027-01-01.*закон v/);
  assert.deepEqual(below.units, ["Ап. 1: €0,05 при минимум €2.000,00", "Ап. 2: €1.234,56 при минимум €2.000,00"]);
  const unchecked = fundFloorWords({ fundFloor: { checked: false, note: "floor not checked: no minimum wage in force", units: [] } });
  assert.equal(unchecked?.warning, false);
  assert.match(unchecked!.head, /^Прагът не е проверен: няма минимална работна заплата в сила/);
  assert.equal(unchecked!.served, "floor not checked: no minimum wage in force");
  assert.equal(fundFloorWords({}), null);
});

test("PM-FUND-002 a preview warning the floor's block does not say is not dropped", () => {
  const floorRefusal = "the fund contribution is below the floor (PM-FUND-002)";
  const checked = { checked: true, units: [] };
  assert.deepEqual(otherWarnings({ warnings: [floorRefusal, "another"], fundFloor: checked }), ["another"]);
  assert.deepEqual(otherWarnings({ warnings: [floorRefusal] }), [floorRefusal]);
});

test("PM-FEE-012 a version shows its GA decision, or a closed complex's contract clause with the contract's hash", () => {
  assert.deepEqual(groundWords({ decisionId: "GA-2027-1" }), { head: "По решение на общото събрание", ref: "GA-2027-1" });
  const hash = "ab".repeat(32);
  assert.deepEqual(
    groundWords({ contractClause: { clauseRef: "чл. 7", contractId: "00000000-0000-0000-0000-000000000001", contractHash: hash } }),
    { head: "По клауза от вписания договор за управление", ref: "чл. 7", hash },
  );
});

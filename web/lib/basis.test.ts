import assert from "node:assert/strict";
import { test } from "node:test";
import { asPreviewed, lineWords, multipleWords, runKey, runRequest } from "./basis.ts";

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

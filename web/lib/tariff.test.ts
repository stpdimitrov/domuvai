import assert from "node:assert/strict";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import { undone, undoneBy, refused } from "./refusal.ts";
import { carriesSplit, multipleUnits, splitRefusal, tariffOf, type TariffInput } from "./tariff.ts";

const base: TariffInput = {
  decision: "d-1", validFrom: "2027-01",
  "line-stream-0": "MANAGEMENT", "line-key-0": "PER_PERSON", "line-kind-0": "rate", "line-amount-0": "6,50",
  "line-stream-1": "REPAIR_FUND", "line-key-1": "BY_IDEAL_PARTS", "line-kind-1": "total", "line-amount-1": "600", "line-item-1": "",
  "price-item-0": "WATER", "price-item-1": "", "price-price-0": "2,05",
};

test("PM-FEE-012 the body carries only schema fields, amounts as integer minor units and no float", () => {
  const got = tariffOf(base, ["d-1"]);
  assert.deepEqual(got, {
    decisionId: "d-1", validFrom: "2027-01",
    lines: [{ stream: "MANAGEMENT", key: "PER_PERSON", rateMinor: 650 }, { stream: "REPAIR_FUND", key: "BY_IDEAL_PARTS", totalMinor: 60000 }],
    consumption: [{ item: "WATER", priceMinor: 205 }],
  });
  const text = JSON.stringify(got);
  assert.ok(!/\d\.\d/.test(text), text);
  assert.ok(!text.includes("null") && !text.includes("undefined"), text);
});

test("PM-FEE-012 validTo and an item go out only when typed; months as typed", () => {
  const got = tariffOf({ ...base, validTo: " 2027-12 ", "line-item-0": "CLEANING" }, ["d-1"]) as { validTo: string; lines: { item?: string }[] };
  assert.equal(got.validTo, "2027-12");
  assert.equal(got.lines[0].item, "CLEANING");
  assert.ok(!("item" in got.lines[1]));
  assert.ok(!("validTo" in (tariffOf(base, ["d-1"]) as object)));
});

test("PM-FEE-012 the decision is required, and only a passed decision of the entrance", () => {
  assert.ok("refused" in tariffOf({ ...base, decision: "" }, ["d-1"]));
  assert.ok("refused" in tariffOf({ ...base, decision: "typed-by-hand" }, ["d-1"]));
  assert.ok("refused" in tariffOf(base, []));
  assert.ok("refused" in tariffOf({ ...base, validFrom: " " }, ["d-1"]));
});

test("PM-FEE-012 malformed input is refused before posting", () => {
  for (const amount of ["6,555", "-1", "x", "1e3", ""]) assert.ok("refused" in tariffOf({ ...base, "line-amount-0": amount }, ["d-1"]), amount);
  assert.ok("refused" in tariffOf({ ...base, "line-kind-0": "" }, ["d-1"]));
  assert.ok("refused" in tariffOf({ ...base, "line-key-0": "METERED" }, ["d-1"]));
  assert.ok("refused" in tariffOf({ ...base, "price-price-0": "" }, ["d-1"]));
  assert.ok("refused" in tariffOf({ decision: "d-1", validFrom: "2027-01" }, ["d-1"]));
});

test("PM-FEE-015 the API's 409 is shown in its words, and a 403 is shown as a refusal of the person", () => {
  const said = "a tariff version already begins 2027-01";
  const conflict = undone(refused({ error: { error: said }, response: { status: 409 } }), "запишете тарифна версия");
  assert.ok(conflict.includes(said), conflict);
  const forbidden = undone(refused({ error: { error: "only the manager or the board" }, response: { status: 403 } }), "запишете тарифна версия");
  assert.ok(forbidden.startsWith("Нямате право") && forbidden.includes("only the manager or the board"), forbidden);
});

test("PM-FEE-015 a version row is never editable: the screen has no edit or delete control, one form that records", () => {
  const dir = new URL("../app/(console)/entrance/charges/tariff/", import.meta.url);
  const [page, form] = ["page.tsx", "TariffForm.tsx"].map((f) => readFileSync(new URL(f, dir), "utf8"));
  assert.ok(!/api\.(PUT|PATCH|DELETE)/.test(page + form));
  assert.ok(!/Редактир|Изтрий|Промени версия/.test(page + form));
  assert.equal((page.match(/<form/g) ?? []).length, 0);
  assert.equal((form.match(/<form/g) ?? []).length, 1);
});

test("PM-SEC-001 the screen holds no role check of its own: who may record is the API's", () => {
  const dir = new URL("../app/(console)/entrance/charges/tariff/", import.meta.url);
  const text = ["page.tsx", "TariffForm.tsx", "actions.ts"].map((f) => readFileSync(new URL(f, dir), "utf8")).join("\n");
  assert.ok(!/titleRole|mandate|\.role\b|role\s*[!=]==|isManager|isBoard|policy|\bBM\b|\bMB\b/.test(text.replace(/\/\/.*|\/\*[\s\S]*?\*\//g, "")));
});

const keyed: TariffInput = { decision: "d-1", validFrom: "2027-01", "line-stream-0": "MANAGEMENT", "line-key-0": "PER_UNIT", "line-kind-0": "rate", "line-amount-0": "6" };
const keyIn = (input: TariffInput) => tariffOf(input, ["d-1"], ["s-1"]) as { keyDecisionId?: string; refused?: string };

test("PM-FEE-003 the chosen split decision goes out as keyDecisionId; none chosen sends none; one not offered is refused", () => {
  assert.equal(keyIn({ ...keyed, keyDecision: "s-1" }).keyDecisionId, "s-1");
  assert.equal(keyIn({ ...keyed, "line-stream-0": "MAINTENANCE", "line-key-0": "BY_IDEAL_PARTS", keyDecision: "s-1" }).keyDecisionId, "s-1");
  assert.ok(!("keyDecisionId" in keyIn(keyed)));
  assert.ok(keyIn({ ...keyed, keyDecision: "d-1" }).refused);
});

test("PM-FEE-002 a split decision no line needs is refused, never dropped: per person, and the repair fund", () => {
  assert.ok(keyIn({ ...keyed, "line-key-0": "PER_PERSON", keyDecision: "s-1" }).refused);
  assert.ok(keyIn({ ...keyed, "line-stream-0": "REPAIR_FUND", "line-key-0": "BY_IDEAL_PARTS", keyDecision: "s-1" }).refused);
});

test("PM-FEE-003 only a split decision shown to have met its majority is offered", () => {
  const sat = { itemType: "RUNNING_COST_SPLIT", majorityRuleId: "RUNNING_COST_SPLIT@2023-09-29", status: "FINAL" };
  assert.ok(carriesSplit(sat, "sitting"));
  assert.ok(carriesSplit({ itemType: "RUNNING_COST_SPLIT", forParts: "60" }, "paper"));
  assert.ok(!carriesSplit({ ...sat, status: "ANNULLED" }, "sitting"));
  assert.ok(!carriesSplit({ ...sat, itemType: "GENERAL" }, "sitting"));
  assert.ok(!carriesSplit({ ...sat, majorityRuleId: "PM-VOTE-004" }, "sitting"));
  assert.ok(!carriesSplit({ itemType: "RUNNING_COST_SPLIT" }, "paper"));
  assert.ok(!carriesSplit({}, "paper"));
});

test("PM-FEE-003 the API's 409 naming the rule is said in plain Bulgarian; any other answer is left as it came", () => {
  const say = (status: number, rule?: string) => splitRefusal({ error: { error: "english words", rule }, response: { status } });
  const said = say(409, "PM-FEE-003")!;
  assert.ok(said.includes("PM-FEE-003") && !said.includes("english"), said);
  assert.equal(say(409), null);
  assert.equal(say(400, "PM-FEE-003"), null);
});

test("PM-FEE-010 each unit's multiple goes out as typed, an empty one is left out, and the law's range is the API's", () => {
  const got = tariffOf({ ...base, "multiple-u-1": " 4 ", "multiple-u-2": "", "multiple-u-3": "99" }, ["d-1"]) as { businessMultiples?: unknown };
  assert.deepEqual(got.businessMultiples, [{ unitId: "u-1", multiple: 4 }, { unitId: "u-3", multiple: 99 }]);
  assert.ok(!("businessMultiples" in (tariffOf({ ...base, "multiple-u-1": " " }, ["d-1"]) as object)));
  for (const typed of ["3,5", "-1", "x"]) assert.ok("refused" in tariffOf({ ...base, "multiple-u-1": typed }, ["d-1"]), typed);
});

test("PM-FEE-010 a multiple is asked only for business use reached through the common parts", () => {
  const units = [{ id: "a", businessUse: true, separateEntrance: false }, { id: "b", businessUse: true, separateEntrance: true }, { id: "c", businessUse: false, separateEntrance: false }];
  assert.deepEqual(multipleUnits(units).map((u) => u.id), ["a"]);
});

test("PM-FUND-002 a version below the fund's floor is refused in the API's words, the floor in them", () => {
  const error = { rule: "PM-FUND-002", error: "unit ап. 1 would pay 100 minor units a month into the fund, below the floor of 621 (PM-FUND-002)" };
  assert.match(undoneBy({ error, response: { status: 400 } }, "запишете тарифна версия"), /below the floor of 621 \(PM-FUND-002\)/);
});

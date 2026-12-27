import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { agreementOf, agreementRefused, breachWords, levelWords, tierOf, tierRefused } from "./firmContract.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/firm-contract/${f}`, import.meta.url), "utf8");
const [actions, forms, page] = ["actions.ts", "FirmForms.tsx", "page.tsx"].map(source);
const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";

test("PM-SEC-006 the onboarding checklist includes the data agreement and it is recorded", () => {
  assert.deepEqual(agreementOf({ mandate: ID, role: "PROCESSOR", document: ID }), { mandateId: ID, role: "PROCESSOR", agreementDocumentId: ID });
  assert.deepEqual(agreementOf({ mandate: ID, role: "CONTROLLER", document: "" }), { mandateId: ID, role: "CONTROLLER" });
  for (const bad of [{ role: "" }, { role: "OTHER" }, { document: "1" }, { mandate: "" }]) assert.ok("refused" in agreementOf({ mandate: ID, role: "", document: "", ...bad }), JSON.stringify(bad));
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/firm-onboarding"/);
  assert.match(page, /i\.missing\.map[^]*i\.dataAgreement/);
  assert.match(actions, /api\.POST\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/\{mandateId\}\/data-agreement"/);
});

test("PM-PMC-012 a service tier is recorded and its breaches are shown before the client raises them", () => {
  const typed = { mandate: ID, from: "2026-12-01", tier: " Базово ", service0: "авария", kind0: "DEFECT_REPORT", target0: "RESPONSE", amount0: "4", unit0: "HOURS" };
  assert.deepEqual(tierOf(typed), { mandateId: ID, inForceFrom: "2026-12-01", tier: "Базово", levels: [{ service: "авария", kind: "DEFECT_REPORT", target: "RESPONSE", amount: 4, unit: "HOURS" }] });
  for (const bad of [{ service0: "" }, { service0: "", amount0: "" }, { amount0: "0" }, { amount0: "1.5" }, { kind0: "" }, { tier: "" }, { from: "" }, { mandate: "" }])
    assert.ok("refused" in tierOf({ ...typed, ...bad }), JSON.stringify(bad));
  assert.equal(levelWords({ service: "авария", kind: "WORK_ORDER", itemClass: "URGENT", target: "RESOLUTION", amount: 2, unit: "DAYS" }), "авария — ремонтна поръчка (URGENT): отстраняване до 2 дни");
  // an instant is shown on Sofia's clock, a day as the API names it
  const breach = { kind: "DEFECT_REPORT", itemId: ID, service: "авария", target: "RESPONSE", state: "BREACHED" } as const;
  assert.equal(breachWords({ ...breach, dueAt: "2026-12-01T22:30:00Z" }), "просрочено · авария · реакция по сигнал за дефект 3f2b8c1e · срок 02.12.2026 00:30");
  assert.match(breachWords({ ...breach, state: "DUE_SOON", dueOn: "2026-12-03" }), /^изтича до 24 часа .* срок 03\.12\.2026$/);
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/service-tiers"/);
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/service-breaches"/);
  assert.match(actions, /mandates\/\{mandateId\}\/service-tiers"/);
});

test("PM-SEC-006 a refusal is shown in the API's words and the form is kept", () => {
  const answer = (status: number, error: string, rule?: string) => ({ error: { error, rule }, response: { status } });
  assert.ok(agreementRefused(answer(403, "only the administrator", "PM-SEC-001")).includes("PM-SEC-001: only the administrator"));
  assert.ok(tierRefused(answer(409, "a change is a new tier from a later day")).includes("a change is a new tier from a later day"));
  assert.equal([...actions.matchAll(/return \{ values, refused: \w+Refused\(answer\) \}/g)].length, 2);
  assert.equal([...forms.matchAll(/key=\{JSON\.stringify\(v\)\}/g)].length, 2);
});

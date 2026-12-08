import assert from "node:assert/strict";
import { test } from "node:test";
import { dunningStepOf, dunningText, nextStep, STEPS, type DunningInput } from "./dunning.ts";

const DOC = "33333333-3333-4333-8333-333333333333";
const chosen = (r: Partial<DunningInput>): DunningInput =>
  ({ unit: "u-1", step: "REMINDER", stepDate: "2026-12-07", decision: "", document: DOC, ...r });

test("PM-DEBT-009 dunning is staged: reminder → formal notice → decision → чл. 410, the next step after the one reached", () => {
  assert.deepEqual([...STEPS], ["REMINDER", "FORMAL_NOTICE", "DECISION", "ART_410"]);
  assert.equal(nextStep(undefined), "REMINDER");
  assert.equal(nextStep("REMINDER"), "FORMAL_NOTICE");
  assert.equal(nextStep("FORMAL_NOTICE"), "DECISION");
  assert.equal(nextStep("DECISION"), "ART_410");
  assert.equal(nextStep("ART_410"), null);
});

test("PM-DEBT-009 each step is evidenced and dated: a decision for DECISION, a stored document otherwise; nothing sent without", () => {
  assert.deepEqual(dunningStepOf(chosen({})), { unitId: "u-1", step: "REMINDER", stepDate: "2026-12-07", documentId: DOC });
  assert.deepEqual(dunningStepOf(chosen({ step: "DECISION", decision: " d-1 ", document: "" })),
    { unitId: "u-1", step: "DECISION", stepDate: "2026-12-07", decisionId: "d-1" });
  // a decision typed with any other step is not sent: only a DECISION cites one
  assert.equal((dunningStepOf(chosen({ step: "FORMAL_NOTICE", decision: "d-1" })) as { decisionId?: string }).decisionId, undefined);
  assert.match((dunningStepOf(chosen({ step: "DECISION", decision: " " })) as { refused: string }).refused, /PM-DEBT-009/);
  assert.match((dunningStepOf(chosen({ step: "ART_410", document: "" })) as { refused: string }).refused, /PM-DEBT-009/);
  for (const r of [{ stepDate: "" }, { unit: "" }, { step: "LAWSUIT" }, { document: "doc-1" }]) assert.ok("refused" in dunningStepOf(chosen(r)), JSON.stringify(r));
});

test("PM-DEBT-009 a recorded step is shown with its day, stage, evidence and timestamp — the API's", () => {
  assert.equal(dunningText({ step: "FORMAL_NOTICE", stepDate: "2026-11-02", documentId: DOC, recordedAt: "2026-11-02T09:15:00.123Z" }),
    `02.11.2026 · Официална покана · документ ${DOC} · записано 2026-11-02 09:15 UTC`);
  assert.equal(dunningText({ step: "DECISION", stepDate: "2026-11-20", decisionId: "d-1" }), "20.11.2026 · Решение на ОС · по решение d-1");
});

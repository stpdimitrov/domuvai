import assert from "node:assert/strict";
import { test } from "node:test";
import { foundingShown, foundingStepOf, generatedLine, obligationRecordOf, obligationRow } from "./obligations.ts";
import { refused, undoneBy } from "./refusal.ts";

const task = { entranceId: "e", taskId: "t", ruleId: "PM-MNT-006", subject: "2026", dueOn: "2026-03-31", state: "OVERDUE" as const, owner: "MB" as const };

test("PM-MNT-006 an obligation shows the API's due day, state, owner and evidence, computing none", () => {
  assert.deepEqual(obligationRow({ ...task, evidenceDocumentId: "d" }),
    { id: "t", title: "PM-MNT-006 · 2026", due: "срок 31.03.2026 · просрочено", owner: "управителен съвет", evidence: "d", overdue: true });
  assert.equal(obligationRow({ ...task, dueOn: "2099-01-01", state: "MET", metOn: "2026-02-02" }).due, "срок 01.01.2099 · изпълнено на 02.02.2026");
  assert.deepEqual(obligationRecordOf({ owner: "CSH", document: "" }), { owner: "CSH", documentId: undefined });
  assert.deepEqual(obligationRecordOf({ owner: "", document: "d" }), { owner: undefined, documentId: "d" });
});

test("PM-GOV-007 the yearly cashbox audit shows the owner the API gives it, the controller", () => {
  assert.equal(obligationRow({ ...task, ruleId: "PM-GOV-007", owner: "CTL" }).owner, "контрольор или контролен съвет");
});

test("PM-GOV-008 a controller who reads the calendar and tries to keep it sees the API's refusal verbatim", () => {
  const answer = { error: { error: "kept by its manager and board", rule: "PM-MNT-006" }, response: { status: 403 } };
  assert.ok(undoneBy(answer, "запишете към задължението").includes(refused(answer).message));
  assert.ok(refused(answer).message.includes("kept by its manager and board"));
});

test("PM-GOV-012 a founding step is sent as typed; an empty field is left for the API to refuse", () => {
  assert.deepEqual(foundingStepOf({ step: "REGISTER_FILED", happenedOn: "2026-12-01", document: " d " }), { step: "REGISTER_FILED", happenedOn: "2026-12-01", documentId: "d" });
  assert.deepEqual(foundingStepOf({ step: "toString" }), { step: undefined, happenedOn: undefined, documentId: undefined });
  const answer = { error: { error: "REGISTER_FILED is recorded first (PM-GOV-012)", rule: "PM-GOV-012" }, response: { status: 400 } };
  assert.ok(undoneBy(answer, "запишете стъпката").includes("REGISTER_FILED is recorded first (PM-GOV-012)"));
});

test("PM-GOV-013 the document is said to be stored only as the API answers, its missing fields shown verbatim", () => {
  assert.notEqual(generatedLine(true), generatedLine(false));
  const answer = { error: { error: "the association agreement does not record seat (PM-GOV-013)", rule: "PM-GOV-013" }, response: { status: 409 } };
  assert.ok(undoneBy(answer, "съставите документа").includes("does not record seat (PM-GOV-013)"));
});

test("PM-SYS-003 the agreement's document is said to be in Bulgarian", () => {
  assert.ok(generatedLine(true).includes("на български език"));
});

test("PM-GOV-012 the steps and the next due date are shown as the API returns them", () => {
  const step = { id: "s", entranceId: "e", step: "REGISTER_FILED" as const, happenedOn: "2026-12-01", documentId: "d", recordedBy: "u", recordedAt: "2026-12-01T10:00:00Z", basis: "b", basisHash: "h", lawVersion: "1", engineVersion: "1" };
  const shown = foundingShown({ steps: [step], nextStep: "BULSTAT_APPLIED", nextDueOn: "2031-01-05", nextDueBasis: "PM-GOV-012" });
  assert.deepEqual(shown.steps, [{ id: "s", document: "d", by: "u", line: "подадено заявление за вписване в общинския регистър на 01.12.2026" }]);
  assert.equal(shown.next, "Следваща стъпка: подадено заявление за БУЛСТАТ · срок 05.01.2031 · основание: PM-GOV-012");
  assert.equal(foundingShown({ steps: [], nextStep: "CERTIFICATE_RECEIVED" }).next, "Следваща стъпка: получено удостоверение · системата не посочва срок");
  assert.equal(foundingShown({ steps: [] }).next, "Системата не посочва следваща стъпка.");
});

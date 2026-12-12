import assert from "node:assert/strict";
import { test } from "node:test";
import { expulsionRefused, filingOf, stepsOf, warningOf } from "./expulsion.ts";

const DOC = "33333333-3333-4333-8333-333333333333";
const ID = "11111111-1111-4111-8111-111111111111";
const warning = { id: ID, givenOn: "2026-11-02", warnedPartyId: ID, documentId: DOC, documentHash: "ab12", basisHash: "h1" };
const filing = { id: ID, filedOn: "2026-11-20", court: "СРС", caseReference: "123/2026", warning, basisHash: "h2" };

test("PM-DEBT-005 the workflow is decision → written warning → court filing; the filing opens only once the warning is on record", () => {
  const none = stepsOf({ decisionId: ID, respondentPartyId: ID });
  assert.deepEqual(none.steps.map((s) => [s.key, s.done]), [["decision", true], ["warning", false], ["filing", false]]);
  assert.equal(none.warningOpen, true);
  assert.equal(none.filingOpen, false);
  assert.equal(none.steps[2].line, "след писменото предупреждение");

  const warned = stepsOf({ decisionId: ID, respondentPartyId: ID, warning });
  assert.equal(warned.warningOpen, false);
  assert.equal(warned.filingOpen, true);
  assert.equal(warned.steps[1].line, `02.11.2026 · документ ${DOC} · SHA-256 ab12`);

  const filed = stepsOf({ decisionId: ID, respondentPartyId: ID, warning, filing });
  assert.deepEqual([filed.warningOpen, filed.filingOpen], [false, false]);
  assert.equal(filed.steps[2].line, "20.11.2026 · СРС, дело 123/2026 · предупреждение от 02.11.2026");
});

test("PM-DEBT-005 a warning names its day and its stored document; a filing is never sent before the warning", () => {
  assert.deepEqual(warningOf({ givenOn: " 2026-11-02 ", document: ` ${DOC} ` }), { givenOn: "2026-11-02", documentId: DOC });
  for (const r of [{ givenOn: "", document: DOC }, { givenOn: "2026-11-02", document: "" }, { givenOn: "2026-11-02", document: "doc-1" }]) {
    assert.ok("refused" in warningOf(r), JSON.stringify(r));
  }
  const input = { filedOn: "2026-11-20", court: " СРС ", caseReference: "123/2026" };
  assert.match((filingOf(input, false) as { refused: string }).refused, /PM-DEBT-005/);
  assert.deepEqual(filingOf(input, true), { filedOn: "2026-11-20", court: "СРС", caseReference: "123/2026" });
  assert.ok("refused" in filingOf({ ...input, court: " " }, true));
  assert.ok("refused" in filingOf({ ...input, filedOn: "" }, true));
});

test("PM-DEBT-005 the API's 409 on the workflow's order is said in plain words, its own words after; other refusals as any act's", () => {
  const said = expulsionRefused({ status: 409, message: "PM-DEBT-005: no written warning under чл. 45 ал. 2 ЗС is on record" }, "впишете исковата молба");
  assert.match(said, /^Стъпката не е по реда на изпълнението: решение за изключване → писмено предупреждение → искова молба/);
  assert.match(said, /Нищо не е вписано/);
  assert.match(said, /no written warning/);
  assert.match(expulsionRefused({ status: 403, message: "PM-SEC-001" }, "впишете исковата молба"), /^Нямате право да впишете исковата молба/);
  assert.match(expulsionRefused({ status: 409, message: "Idempotency-Key k was used for another request" }, "x"), /^Системата не прие това/);
});

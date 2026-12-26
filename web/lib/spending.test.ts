import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { necessaryOf, PURPOSES, respondentOf, spendingLine, spendingOf } from "./spending.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/${f}`, import.meta.url), "utf8");
const after = (code: string, head: string) => code.slice(code.indexOf(head));
const PARTY = "11111111-1111-4111-8111-111111111111";

test("PM-FUND-006 a decision's spending mark is a purpose the law names and, only where one was voted, a ceiling in euros sent as minor units", () => {
  assert.deepEqual(PURPOSES.map((p) => p.value), ["WORKS", "PASSPORT_MEASURE", "GA_PURPOSE"]);
  assert.deepEqual(spendingOf("", ""), {});   // no mark: the body carries none
  assert.deepEqual(spendingOf("WORKS", ""), { mark: { purpose: "WORKS" } });
  assert.deepEqual(spendingOf("PASSPORT_MEASURE", " 12500,5 "), { mark: { purpose: "PASSPORT_MEASURE", ceilingMinor: 1250050 } });
  assert.deepEqual(spendingOf("GA_PURPOSE", "0.07"), { mark: { purpose: "GA_PURPOSE", ceilingMinor: 7 } });
  // a ceiling with no purpose, a purpose the API does not name, or a ceiling that is not an amount in cents is refused before any call
  for (const [purpose, ceiling] of [["", "100"], ["REPAIR", ""], ["WORKS", "12,345"], ["WORKS", "-5"], ["WORKS", "1e3"], ["WORKS", "сто"]]) {
    assert.ok("refused" in spendingOf(purpose, ceiling), `${purpose} ${ceiling}`);
  }
});

test("PM-FUND-006 a stored mark is shown by its purpose and its ceiling, or as voted with none; a purpose the list does not name as it came", () => {
  assert.equal(spendingLine({ purpose: "WORKS", ceilingMinor: 1250050 }), "дейности по чл. 48–49 ЗУЕС и оборудване · до €12.500,50");
  assert.equal(spendingLine({ purpose: "GA_PURPOSE" }), "друга цел, решена от общото събрание · без гласуван таван");
  assert.match(spendingLine({ purpose: "OTHER" as never }), /^OTHER · /);
});

test("PM-FUND-006 the close-item and paper-decision forms send the mark as spendingOf builds it, checked before the call, and show it on the decision", () => {
  for (const [file, call] of [["entrance/assembly/actions.ts", "export async function closeItem"], ["entrance/paper-decisions/actions.ts", "export async function record"]]) {
    const action = after(source(file), call);
    assert.ok(action.indexOf('"refused" in spending') > 0 && action.indexOf('"refused" in spending') < action.indexOf("api.POST"), file);
    assert.match(action, /spending: spending\.mark/, file);
  }
  assert.match(source("entrance/assembly/CloseForm.tsx"), /<SpendingFields values=\{state\.values\} \/>/);
  assert.match(source("entrance/paper-decisions/PaperDecisionForm.tsx"), /<SpendingFields values=\{v\} \/>/);
  const fields = source("SpendingFields.tsx");
  assert.match(fields, /name="spendingPurpose"/);
  assert.match(fields, /name="spendingCeiling"/);
  assert.match(source("entrance/assembly/page.tsx"), /\{d\.spending && .*spendingLine\(d\.spending\)/);
  assert.match(source("entrance/paper-decisions/PaperRecord.tsx"), /\{decision\.spending && .*spendingLine\(decision\.spending\)/);
});

test("PM-VOTE-006 an expulsion's respondent is sent as the party id typed or picked, only when given, and a text that is no id is refused before any call", () => {
  assert.deepEqual(respondentOf(` ${PARTY} `), { respondentPartyId: PARTY });
  assert.deepEqual(respondentOf(""), {});   // none typed: an expulsion without one is the API's to refuse in its words
  assert.ok("refused" in respondentOf("Иван Петров"));
  const action = after(source("entrance/assembly/actions.ts"), "export async function addAgendaItem");
  assert.ok(action.indexOf('"refused" in respondent') < action.indexOf("api.POST"));
  assert.match(action, /absenteeEligible: values\.absenteeEligible === "on", \.\.\.respondent[ ,]/);
  // the field is filled from the book's parties by the picker beside the form, and the item shows whom it concerns
  assert.match(source("entrance/assembly/AgendaForm.tsx"), /<input type="text" name="respondent" list=\{parties\}/);
  const page = source("entrance/assembly/page.tsx");
  assert.match(page, /<PartyPicker id=\{`parties-respondent-\$\{a\.id\}`\} entrance=\{entrance\} \/>/);
  assert.match(page, /parties=\{`parties-respondent-\$\{a\.id\}`\}/);
  assert.match(page, /i\.respondentPartyId && <> · за <Party id=\{i\.respondentPartyId\} \/>/);
});

test("PM-VOTE-008 a major repair or renewal is marked necessary and urgent in words, the row shows the mark, and a refused close stays open with the API's words", () => {
  assert.deepEqual(necessaryOf("  течащ покрив  "), { necessaryReason: "течащ покрив" });
  assert.deepEqual(necessaryOf("   "), {});   // none typed: nothing is sent, and the item is not marked
  const action = after(source("entrance/assembly/actions.ts"), "export async function addAgendaItem");
  // sent only when typed, whatever the item type: a reason on another type is the API's to refuse in its words
  assert.match(action, /"respondent", "necessaryReason"\]/);
  assert.match(action, /\.\.\.respondent, \.\.\.necessaryOf\(values\.necessaryReason\) \}/);
  assert.match(source("entrance/assembly/AgendaForm.tsx"), /<input type="text" name="necessaryReason" defaultValue=\{v\.necessaryReason\}/);
  assert.match(source("entrance/assembly/page.tsx"), /\{i\.necessaryReason && <> · необходим и неотложен: \{i\.necessaryReason\}<\/>\}/);
  // the close the API refuses (409: the item would be refused) shows its words and does not leave the page as if closed
  const close = after(source("entrance/assembly/actions.ts"), "export async function closeItem");
  const refusedAt = close.indexOf('{ refused: notHeld(answer) ?? undoneBy(answer, "приключите точката")');
  assert.ok(refusedAt > 0 && refusedAt < close.indexOf("redirect("));
});

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { GROUND, groundWords, refusalOf, refusalRefused } from "./serviceRefusal.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/mandates/${f}`, import.meta.url), "utf8");
const [actions, forms, page] = ["actions.ts", "MandateForms.tsx", "page.tsx"].map(source);
const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";
const typed = { party: ` ${ID} `, on: "2026-11-02", protocolRef: " протокол 4 ", reason: "LASTING_ILLNESS" };
const said = (status: number, error: string, rule?: string) => ({ error: { error, ...(rule && { rule }) }, response: { status } });

test("PM-GOV-009 declining a nomination requires a reason code — one of the statute's two grounds, and no other", () => {
  // RefusalGround in RefusalToServe.kt: the same two, in the same order
  const kotlin = readFileSync(new URL("../../app/src/main/kotlin/zues/app/identity_org/RefusalToServe.kt", import.meta.url), "utf8");
  const listed = /enum class RefusalGround \{([^}]*)\}/.exec(kotlin)?.[1].split(",").map((s) => s.trim());
  assert.deepEqual(Object.keys(GROUND), listed);
  assert.deepEqual(refusalOf(typed), { partyId: ID, on: "2026-11-02", protocolRef: "протокол 4", reason: "LASTING_ILLNESS" });
  assert.equal((refusalOf({ ...typed, reason: " PROLONGED_ABSENCE " }) as { reason: string }).reason, "PROLONGED_ABSENCE");
  // no ground, or any but the two, is refused here, naming the rule, and nothing is built to send
  for (const reason of ["", "  ", "OTHER", "lasting_illness", "toString", "__proto__"]) {
    const answer = refusalOf({ ...typed, reason });
    assert.ok("refused" in answer && answer.refused.includes("PM-GOV-009"), reason);
  }
  for (const bad of [{ party: "1" }, { on: "" }, { on: "вчера" }, { protocolRef: " " }]) assert.ok("refused" in refusalOf({ ...typed, ...bad }), JSON.stringify(bad));
});

test("PM-GOV-009 the form offers the two grounds alone, none chosen to begin with, and sends the body the contract types", () => {
  assert.match(forms, /Object\.entries\(GROUND\)\.map\(\(\[value, label\]\) => \(\s*<label key=\{value\} className="check"><input type="radio" name="reason" value=\{value\} defaultChecked=\{v\.reason === value\} required \/>/);
  assert.doesNotMatch(forms, /name="reason" value="/);                                     // no ground typed beside the two
  assert.match(actions, /refusalOf\(\{ party: values\.party, on: values\.on, protocolRef: values\.protocolRef, reason: values\.reason \}\);\n\s*if \("refused" in typed\) return \{ values, refused: typed\.refused \};/);
  assert.match(actions, /const body: components\["schemas"\]\["RecordRefusal"\] = typed;/);
  assert.match(page, /<RefusalForm entrance=\{view\.entrance\.id\} \/>/);
});

test("PM-GOV-009 the list says each refusal's ground in words, as the API sent it", () => {
  assert.equal(groundWords("LASTING_ILLNESS"), "трайна неспособност поради заболяване");
  assert.equal(groundWords("PROLONGED_ABSENCE"), "продължително отсъствие през годината");
  assert.equal(groundWords("SOMETHING_NEW"), "SOMETHING_NEW");
  assert.match(page, /api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/refusals"/);
  assert.match(page, /лице <code>\{r\.partyId\}<\/code> · на \{date\(r\.on\)\} · основание: \{groundWords\(r\.reason\)\} · протокол \{r\.protocolRef\}/);
  assert.match(page, /unansweredBy\(refusals, "отказите от участие в управителния съвет"\)/);
});

test("PM-GOV-009 the API's 400 and anybody but the administrator are shown in the API's words, the form kept", () => {
  const ground = "a refusal to serve on the board is recorded only on a statutory ground: reason is one of LASTING_ILLNESS, PROLONGED_ABSENCE (PM-GOV-009)";
  assert.equal(refusalRefused(said(400, ground, "PM-GOV-009")), `Системата не прие това: ${ground}`);
  assert.equal(refusalRefused(said(403, "a refusal to serve is recorded by the deployment's administrator", "PM-SEC-001")),
    "Нямате право да впишете отказ: PM-SEC-001: a refusal to serve is recorded by the deployment's administrator");
  assert.match(actions, /if \(!answer\.data\) return \{ values, refused: refusalRefused\(answer\) \};/);
  assert.match(actions, /"protocolRef", "reason"\]\)/);
});

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { notHeld } from "./assemblyRecords.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/assembly/${f}`, import.meta.url), "utf8");
const [actions, closeForm, page] = ["actions.ts", "CloseForm.tsx", "page.tsx"].map(source);

test("PM-GA-017 closing a tagged item asks whether the sitting decided to hold absentee voting, and sends it only on a yes", () => {
  assert.match(closeForm, /\{eligible && \(/);
  assert.match(closeForm, /name="absenteeHeld" value=\{value\} defaultChecked=\{state\.values\?\.absenteeHeld === value\} required/);
  assert.match(page, /eligible=\{item\.absenteeEligible\}/);
  assert.match(actions, /\.\.\.\(values\.absenteeHeld === "yes" && \{ absenteeHeld: true \}\)/);
});

test("PM-GA-017 ballots and the merge are offered only for a decision the API says held absentee voting", () => {
  assert.match(page, /items\.filter\(\(i, n\) => decisions\[n\]\?\.data\?\.absenteeHeld\)/);
  assert.match(page, /\{decision\?\.ok && decision\.data\.absenteeHeld && !decision\.data\.supersedes && \(/);
});

test("PM-GA-017 the API's 409 naming the rule is said in Bulgarian; any other refusal keeps the API's words", () => {
  const answer = (status: number, rule?: string) => ({ error: { error: "no", rule }, response: { status } });
  assert.match(notHeld(answer(409, "PM-GA-017")) ?? "", /неприсъствено гласуване.*\(PM-GA-017\)/);
  assert.equal(notHeld(answer(409)), undefined);
  assert.equal(notHeld(answer(403, "PM-GA-017")), undefined);
  assert.equal(actions.match(/notHeld\(answer\) \?\? undoneBy/g)?.length, 3);   // the close, the ballot, the merge
});

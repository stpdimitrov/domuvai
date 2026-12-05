import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { lineOf } from "./bindingDecisions.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the rules are quoted in the comments; what is scanned is the code
const [library, page, sidebar] = ["./bindingDecisions.ts", "../app/(console)/entrance/binding-decisions/page.tsx", "../app/(console)/entrance/EntranceSidebar.tsx"].map(read);

const sitting = { id: "d", decidedOn: "2026-11-02", text: "Ремонт на покрива", source: "SITTING", adopted: true, inForce: true } as const;

test("PM-ORG-012 a decision in force is shown with its day, its words, where it was taken and that it was adopted", () => {
  assert.deepEqual(lineOf(sitting), {
    day: "02.11.2026", text: "Ремонт на покрива", source: "на общо събрание", adopted: "прието", standing: { text: "в сила", kind: "calm" },
  });
});

test("PM-ORG-012 the full history says a decision is not adopted, or not in force, exactly as the API says each", () => {
  const rejected = lineOf({ ...sitting, adopted: false, inForce: false });
  assert.deepEqual([rejected.adopted, rejected.standing], ["не е прието", { text: "не е в сила", kind: "warn" }]);
  const fallen = lineOf({ ...sitting, inForce: false });   // adopted, yet not standing: two answers, never one read off the other
  assert.deepEqual([fallen.adopted, fallen.standing.text], ["прието", "не е в сила"]);
  assert.equal(lineOf({ ...sitting, source: "PAPER" }).source, "по хартиен протокол");
});

test("PM-ORG-012 the screen shows every decision the API serves, in its order, and a refusal is never an empty history", () => {
  assert.match(page, /api\.GET\("\/api\/registry\/entrances\/\{entranceId\}\/binding-decisions"/);
  assert.match(page, /listed\?\.data\?\.map\(\(d\) => <Decision key=\{d\.id\} decision=\{d\} \/>\)/);
  assert.match(page, /lineOf\(decision\)/);
  const card = /function Decision\([^]*?\n}\n/.exec(page)![0];   // no decision is hidden by the card that shows it
  assert.equal(card.match(/\breturn\b/g)!.length, 1);
  assert.doesNotMatch(card, /\bif\b|\bnull\b|&&/);
  assert.match(page, /!listed\?\.data && .*unansweredBy\(listed,/);
  assert.match(page, /listed\?\.data\?\.length === 0 &&/);
  assert.match(sidebar, /href: "\/entrance\/binding-decisions"/);
  for (const s of [library, page].map(code)) assert.doesNotMatch(s, /\.filter\(|\.sort\(|\.toSorted\(|\.toReversed\(|\.slice\(/);
});

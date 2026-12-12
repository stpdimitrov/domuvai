import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { idealSum, pctOf } from "./idealParts.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/${f}`, import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");          // what is scanned is the code, not the comments

test("PM-ORG-002 ideal parts read from the API stay exact decimal strings: summed and shown with no float in between", () => {
  assert.equal(idealSum(["33.3334", "33.3333", "33.3333"]), "100.0000");                  // as floats: 99.99999999999999
  assert.equal(idealSum(["3.333", "96.667"]), "100.000");
  assert.equal(idealSum(["0.1", "0.2"]), "0.3");                                           // 0.1 + 0.2 is 0.30000000000000004 as floats
  assert.equal(idealSum(["12.5", "7.125", "80"]), "99.625");                               // the widest scale kept
  assert.equal(idealSum(["0.0001"]), "0.0001");
  assert.equal(idealSum(["3.333", "1e2"]), undefined);                                     // not a plain decimal: not guessed at
  assert.equal(pctOf("3.333"), "3,3330%");                                                 // round-trips exactly, never 3,332999…
  assert.equal(pctOf("33.333412"), "33,333412%");                                          // more than four places: all of them
  assert.equal(pctOf("100"), "100,0000%");
  const charges = code(source("charges/page.tsx"));
  assert.match(charges, /idealSum\(/);
  for (const reader of [charges, code(source("units/page.tsx"))]) assert.doesNotMatch(reader, /idealPartsPct|parseFloat|toLocaleString\(\s*"de-DE"[^)]*\)\s*\+\s*"%"/);
});

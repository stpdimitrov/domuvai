import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { blocks, type MyUnitRow } from "./mine.ts";
import { ANSWER_SECONDS, declarationHref, decodeAnswer, encodeAnswer, filedText, ownDeclaration, PENDING, WHY } from "./myDeclaration.ts";

const U = "11111111-1111-1111-1111-111111111111";
const V = "22222222-2222-2222-2222-222222222222";
const row = (o: Partial<MyUnitRow>): MyUnitRow => ({ unitId: U, entranceLabel: "Вх. А", designation: "ап. 4", unitType: "APARTMENT", titleRole: "OWN", share: "1", ...o });
const src = (path: string) => readFileSync(new URL(`../app/(resident)/my/${path}`, import.meta.url), "utf8");

test("PM-BOOK-003 owners and users file a declaration: an OWN and a USR block link to it, an unknown title does not", () => {
  const [own, usr, other] = blocks([row({}), row({ unitId: V, titleRole: "USR" }), row({ titleRole: "XYZ" })]);
  assert.equal(own.declarationHref, `/my/declaration/${U}`);
  assert.equal(usr.declarationHref, `/my/declaration/${V}`);
  assert.equal(other.declarationHref, null);
  assert.equal(declarationHref("USR", "a/b"), "/my/declaration/a%2Fb");
  assert.match(src("page.tsx"), /b\.declarationHref/);
});

test("PM-BOOK-003 the web types no term, no date and no template: the system dates the declaration", () => {
  assert.doesNotMatch(WHY, /\d+ дни|15/);                                                     // the 15-day term is the API's
  const page = src("declaration/[unitId]/page.tsx") + src("declaration/[unitId]/actions.ts");
  assert.doesNotMatch(page, /type="date"|filedOn:\s*["`]|new Date\(|Date\.now/);
  assert.deepEqual(ownDeclaration(U, "CHANGE"), { kind: "CHANGE", unitId: U });
  assert.deepEqual(ownDeclaration(U, ""), { refused: "Изберете за какво е декларацията." });
  assert.deepEqual(ownDeclaration("x", "ACQUISITION"), { refused: "Изберете обект." });
});

test("PM-BOOK-009 a resident files only for themself, and a filed declaration is said to wait for the manager", () => {
  assert.equal("partyId" in (ownDeclaration(U, "ACQUISITION") as object), false);           // no declarant: the sign-in is
  const filed = { id: V, filedOn: "2026-12-19", templateVersion: "2026-09" };
  assert.equal(filedText(filed), `Декларацията е подадена на 19.12.2026 по образец 2026-09. Номер: ${V}.`);
  assert.match(PENDING, /чака управителят да я впише в книгата/);
  assert.doesNotMatch(filedText(filed) + PENDING, /вписана/);                               // never called entered
  const page = src("declaration/[unitId]/page.tsx");
  assert.match(page, /\{PENDING\}/);
  assert.doesNotMatch(page, /name="(declarant|partyId|entrance)"/);                         // the entrance is the API's listing, not a field
  const actions = src("declaration/[unitId]/actions.ts");
  assert.match(actions, /api\/registry\/me\/units/);
  assert.match(actions, /filingRefused\(r\)/);                                                // a refusal in the API's words
});

test("PM-BOOK-009 the answer rides back for its own unit only, and a forged one is no answer", () => {
  const filed = { unit: U, filed: { id: V, filedOn: "2026-12-19", templateVersion: "2026-09" } };
  assert.deepEqual(decodeAnswer(encodeAnswer(filed), U), filed);
  assert.equal(decodeAnswer(encodeAnswer(filed), V), null);                                   // another unit's answer
  assert.deepEqual(decodeAnswer(encodeAnswer({ unit: U, refused: " Нямате право " }), U), { unit: U, refused: "Нямате право" });
  assert.equal(decodeAnswer(encodeAnswer({ unit: U, filed: { id: "x", filedOn: "2026-12-19", templateVersion: "v" } }), U), null);
  assert.equal(decodeAnswer("%E0%A4%A", U), null);
  assert.equal(decodeAnswer(undefined, U), null);
  assert.ok(ANSWER_SECONDS > 0 && ANSWER_SECONDS <= 60);
});

test("PM-SYS-015 the declaration page is server-rendered with no client script, so the route stays under the budget", () => {
  const page = src("declaration/[unitId]/page.tsx");
  assert.doesNotMatch(page, /"use client"|useActionState|useState|onClick|onSubmit/);
  assert.match(page, /<form action=\{fileMine\}>/);                                           // a plain form post works with no script
  assert.match(src("declaration/[unitId]/actions.ts"), /^"use server";/);
  assert.match(src("declaration/[unitId]/actions.ts"), /redirect\(page\)/);                  // loaded afresh: a reload does not file twice
});

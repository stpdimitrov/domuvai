import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { occupantLine, occupantOf, occupantRefused } from "./temporaryOccupants.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/book/${f}`, import.meta.url), "utf8");
const typed = { unit: "u", displayName: "  Петър Георгиев ", from: "2026-12-01", to: "2026-12-14", corrects: "" };
const ENTRY = "22222222-2222-4222-8222-222222222222";

test("PM-BOOK-002 a temporary occupant is sent as typed: the name trimmed, the stay's two days, a correction only when chosen", () => {
  assert.deepEqual(occupantOf(typed), { body: { displayName: "Петър Георгиев", from: "2026-12-01", to: "2026-12-14" } });
  assert.deepEqual(occupantOf({ ...typed, corrects: ` ${ENTRY} ` }), { body: { displayName: "Петър Георгиев", from: "2026-12-01", to: "2026-12-14", corrects: ENTRY } });
  // the web compares no dates: a stay ending before it began goes to the API, whose refusal is shown in its words
  assert.deepEqual(occupantOf({ ...typed, from: "2026-12-14", to: "2026-12-01" }), { body: { displayName: "Петър Георгиев", from: "2026-12-14", to: "2026-12-01" } });
});

test("PM-BOOK-002 a missing name or day, a text that is not a day, or a malformed correction is refused before any call", () => {
  for (const bad of [{ displayName: "  " }, { from: "" }, { to: "" }, { from: "1.12.2026" }, { to: "2026-12" }, { corrects: "entry 3" }]) {
    assert.ok("refused" in occupantOf({ ...typed, ...bad }), JSON.stringify(bad));
  }
  const action = source("actions.ts").slice(source("actions.ts").indexOf("export async function occupy"));
  assert.ok(action.indexOf('"refused" in entry') < action.indexOf("api.POST"), "the entry is checked after the call");
  assert.match(action, /api\.POST\("\/api\/registry\/entrances\/\{entranceId\}\/units\/\{unitId\}\/temporary-occupants", \{ params: \{ path: \{ entranceId, unitId \} \}, body: entry\.body \}/);
});

test("PM-BOOK-002 the book shows each unit's temporary occupants by name and days, with the entry's number a correction names", () => {
  const leaky = { entryId: ENTRY, displayName: "Петър Георгиев", from: "2026-12-01", to: "2026-12-14", egn: "7501010010" } as never;
  assert.equal(occupantLine(leaky), "Петър Георгиев · 01.12.2026 – 14.12.2026");
  const [form, entry] = [source("BookForm.tsx"), source("OccupantForm.tsx")];
  assert.match(form, /u\.temporaryOccupants\.map\(\(o\) => <div key=\{o\.entryId\}>\{occupantLine\(o\)\} <code>\{o\.entryId\}<\/code>/);
  assert.match(form, /<OccupantForm entrance=\{entrance\} units=\{state\.book\.units\} \/>/);
  // a correction is chosen from the book's own entries, by number — never an edit of one
  assert.match(entry, /<select name="corrects"[^]*u\.temporaryOccupants\.map\(\(o\) => \([^]*value=\{o\.entryId\}/);
  assert.doesNotMatch(entry + form, /api\.(GET|POST|PUT|PATCH|DELETE)/);
});

test("PM-BOOK-002 a refused entry is shown in the API's words, never as entered", () => {
  const said = occupantRefused({ error: { error: "PM-BOOK-002: the stay ends on or after the day it began" }, response: { status: 400 } });
  assert.match(said, /PM-BOOK-002: the stay ends on or after the day it began/);
  assert.match(occupantRefused({ error: { error: "not the board", rule: "PM-BOOK-005" }, response: { status: 403 } }), /^Нямате право да вписвате временен обитател в книгата: PM-BOOK-005/);
});

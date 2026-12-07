import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { rightsLine, rightsOf, rightsRefused } from "./ownerUserRights.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/book/${f}`, import.meta.url), "utf8");
const OWNER = "11111111-1111-4111-8111-111111111111";
const USER = "33333333-3333-4333-8333-333333333333";
const ENTRY = "22222222-2222-4222-8222-222222222222";
const typed = { unit: "u", owner: ` ${OWNER} `, user: USER, agreedOn: "2026-12-01", terms: "  Ползвателят плаща разходите за асансьор. ", documentRef: " ", corrects: "" };
const body = { ownerPartyId: OWNER, userPartyId: USER, agreedOn: "2026-12-01", terms: "Ползвателят плаща разходите за асансьор." };

test("PM-BOOK-002 agreed owner–user rights are sent as chosen and typed: the parties, the day, the terms trimmed, a document and a correction only when given", () => {
  assert.deepEqual(rightsOf(typed), { body });
  assert.deepEqual(rightsOf({ ...typed, documentRef: " Споразумение №4 ", corrects: ` ${ENTRY} ` }), { body: { ...body, documentRef: "Споразумение №4", corrects: ENTRY } });
  // the web compares no parties: the same party on both sides goes to the API, whose refusal is shown in its words
  assert.deepEqual(rightsOf({ ...typed, user: OWNER }), { body: { ...body, userPartyId: OWNER } });
});

test("PM-BOOK-002 a missing party, day or terms, a text that is not a day, or a malformed party or correction is refused before any call", () => {
  for (const bad of [{ owner: "" }, { user: " " }, { owner: "Иван" }, { agreedOn: "" }, { agreedOn: "1.12.2026" }, { terms: "   " }, { corrects: "entry 3" }]) {
    assert.ok("refused" in rightsOf({ ...typed, ...bad }), JSON.stringify(bad));
  }
  const action = source("actions.ts").slice(source("actions.ts").indexOf("export async function agree"));
  assert.ok(action.indexOf('"refused" in entry') < action.indexOf("api.POST"), "the entry is checked after the call");
  assert.match(action, /api\.POST\("\/api\/registry\/entrances\/\{entranceId\}\/units\/\{unitId\}\/owner-user-rights", \{ params: \{ path: \{ entranceId, unitId \} \}, body: entry\.body \}/);
});

test("PM-BOOK-002 the book shows each unit's agreed owner–user rights by the parties' names, the day and the terms, with the entry's number a correction names", () => {
  const leaky = { entryId: ENTRY, agreedOn: "2026-12-01", ownerPartyId: OWNER, ownerName: "Мария Петрова", userPartyId: USER, userName: "Иван Иванов", terms: "Асансьорът е за ползвателя.", egn: "7501010010" } as never;
  assert.equal(rightsLine(leaky), "Мария Петрова → Иван Иванов · 01.12.2026 · Асансьорът е за ползвателя.");
  assert.equal(rightsLine({ ...(leaky as object), ownerName: undefined, documentRef: "Споразумение №4" } as never), "— → Иван Иванов · 01.12.2026 · Асансьорът е за ползвателя. · документ: Споразумение №4");
  const [form, entry] = [source("BookForm.tsx"), source("RightsForm.tsx")];
  assert.match(form, /u\.ownerUserRights\.map\(\(r\) => <div key=\{r\.entryId\}>\{rightsLine\(r\)\} <code>\{r\.entryId\}<\/code>/);
  assert.match(form, /<RightsForm entrance=\{entrance\} units=\{state\.book\.units\} \/>/);
  // the parties are the book's own, by number; a correction is chosen from the book's own entries — never an edit of one
  assert.match(entry, /u\.parties\.map\(\(p\) => \(\{ key: [^\n]*partyId: p\.partyId/);
  assert.match(entry, /<select name="corrects"[^]*u\.ownerUserRights\.map\(\(r\) => \([^]*value=\{r\.entryId\}/);
  assert.doesNotMatch(entry + form, /api\.(GET|POST|PUT|PATCH|DELETE)/);
});

test("PM-BOOK-002 a refused entry is shown in the API's words, never as entered", () => {
  const said = rightsRefused({ error: { error: "PM-BOOK-002: the owner and the user are two parties" }, response: { status: 400 } });
  assert.match(said, /PM-BOOK-002: the owner and the user are two parties/);
  assert.match(rightsRefused({ error: { error: "not the board", rule: "PM-BOOK-005" }, response: { status: 403 } }), /^Нямате право да вписвате права между собственик и ползвател в книгата: PM-BOOK-005/);
});

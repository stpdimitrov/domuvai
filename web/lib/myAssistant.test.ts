import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { asked, chosenEntrance, ENTRY_NOTICE, firstContact, handed, myEntrances } from "./myAssistant.ts";

const read = (path: string) => readFileSync(new URL(`../app/(resident)/${path}`, import.meta.url), "utf8");
const screen = read("my/assistant/Assistant.tsx");

const disclosure = { automated: true, text: "Отговаря асистент.", escalation: { method: "POST", path: "/p", interactionId: "i1" } };
const ok = { answer: "Отговорът.", grounded: true, sourceIds: ["s1"], ruleIds: ["PM-AI-005"], interactionId: "i1", disclosure };

test("PM-AI-011 the disclosure is shown on first contact and the hand-off control is always visible", () => {
  // on entry, with no answer: shown from the first render, hidden only once the session is known to have seen it
  assert.match(ENTRY_NOTICE, /автоматизиран асистент.*управителя/);
  assert.match(screen, /\[first, setFirst\] = useState\(true\)/);
  assert.match(screen, /\{first && <p [^>]*>\{notice \?\? ENTRY_NOTICE\}<\/p>\}/);
  assert.match(screen, /setFirst\(firstContact\(sessionStorage\)\)/);
  assert.deepEqual(asked("q", { data: ok, response: { status: 200 } }).disclosure, disclosure);
  assert.match(screen, /\{notice && <p><small>\{notice\}<\/small><\/p>\}/);     // the line under every answer
  assert.doesNotMatch(screen, /автоматизиран/);                                // the web writes no disclosure of its own
  assert.match(screen, /\n {6}<form action=\{handOff\}>[\s\S]*Попитай управителя<\/button>/);   // under no condition
  assert.match(read("layout.tsx"), /href: "\/my\/assistant"/);
});

test("PM-AI-011 the notice on entry is shown once per browser session", () => {
  const session = () => {
    const kept = new Map<string, string>();
    return { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v) };
  };
  const one = session();
  assert.deepEqual([firstContact(one), firstContact(one), firstContact(one)], [true, false, false]);
  assert.equal(firstContact(session()), true);                                  // a new session is told again
});

test("PM-AI-011 a repeat hand-off shows already handed over", () => {
  const data = { escalationId: "e1", interactionId: "i1", created: true };
  assert.equal(handed("i1", { data, response: { status: 201 } }).said, "Въпросът е предаден на управителя.");
  assert.equal(handed("i1", { data: { ...data, created: false }, response: { status: 200 } }).said, "Въпросът вече е предаден на управителя.");
  assert.match(handed("i1", null).refused ?? "", /Не е ясно/);
});

test("PM-AI-011 a refusal is shown verbatim with no invented answer, its disclosure with it", () => {
  const words = "refused the asking person by PM-SEC-002: the unit's charges";
  const r = asked("q", { error: { error: words, rule: "PM-SEC-002", interactionId: "i1", disclosure }, response: { status: 403 } });
  assert.deepEqual(r, { question: "q", refused: words, disclosure });
  const off = asked("q", { data: { ...ok, answer: "Това не е в записите на тази сграда.", grounded: false, sourceIds: [], ruleIds: [] }, response: { status: 200 } });
  assert.equal(off.answer?.text, "Това не е в записите на тази сграда.");
  assert.equal(asked("q", null).answer, undefined);
});

test("the entrance comes from the units held, once each", () => {
  const unit = (entranceId: string, unitId: string) => ({ entranceId, unitId, entranceLabel: `Вход ${entranceId}`, designation: "1", unitType: "DWELLING", titleRole: "OWN", share: "1" });
  const mine = myEntrances([unit("a", "1"), unit("a", "2"), unit("b", "3")] as never);
  assert.deepEqual(mine.map((e) => e.id), ["a", "b"]);
  assert.equal(chosenEntrance(mine, "b")?.id, "b");
  assert.equal(chosenEntrance(mine, "not-mine")?.id, "a");
});

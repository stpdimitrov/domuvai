import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

// The forms' list of item types is read off its source, as is the agenda form (a .tsx does not load here), the comments taken out first.
const code = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");
const form = code("../app/(console)/entrance/assembly/AgendaForm.tsx");
const list = /const TYPES = \[([^]*?)\n\];/.exec(code("./itemTypes.ts"))?.[1] ?? "";
const offered = new Map([...list.matchAll(/\{ value: "(\w+)", label: "([^"]+)" \}/g)].map((m) => [m[1], m[2]]));
const labelled = (types: Record<string, string>) => {
  for (const [type, label] of Object.entries(types)) assert.equal(offered.get(type), label, type);
};

test("PM-VOTE-003 the agenda form offers an extension of the building as an item type", () => {
  labelled({ EXTENSION: "надстрояване и пристрояване" });
});

test("PM-VOTE-005 the agenda form offers useful expenses and taking credit as item types", () => {
  labelled({ USEFUL_EXPENSE: "полезни разходи", CREDIT: "вземане на кредит" });
});

test("PM-VOTE-007 the agenda form offers major repair, major renewal and energy-efficiency works as item types", () => {
  labelled({ MAJOR_REPAIR: "основен ремонт", MAJOR_RENEWAL: "основно обновяване", ENERGY_EFFICIENCY: "мерки за енергийна ефективност" });
});

test("PM-VOTE-003 PM-VOTE-005 PM-VOTE-007 the agenda form offers each item type law's majorities and pending majorities name, and no other", () => {
  const law = code("../../law/src/main/kotlin/zues/law/Constants.kt");
  const named = ["MAJORITY_RULES: List<MajorityRule>", "PENDING_MAJORITIES: List<PendingMajority>"].flatMap((head) => {
    const rows = law.split(`val ${head} = listOf(`)[1]?.split(/^\)/m)[0] ?? "";
    // a row is a call one step in, its item type the first argument — a row written any other way fails here, not unread
    const types = [...rows.matchAll(/^ {4}\w+\(\s*"(\w+)"/gm)].map((m) => m[1]);
    assert.ok(types.length > 0, head);
    assert.equal(types.length, rows.match(/^ {4}[^\s)]/gm)?.length, `a row of ${head} names no item type this test can read`);
    return types;
  });
  // every entry of the form's list is read, so none is offered unseen
  assert.equal(offered.size, list.match(/\{/g)?.length);
  assert.ok(!list.includes("..."), "no entry is spread into the list");
  assert.deepEqual([...offered.keys()].sort(), [...new Set(named)].sort());
  // GENERAL stays the default, and the select holds the list's options and nothing written beside them
  assert.match(form, /<select name="itemType" defaultValue=\{v\.itemType \|\| "GENERAL"\}>\s*\{TYPES\.map\(\(t\) => <option key=\{t\.value\} value=\{t\.value\}>\{t\.label\}<\/option>\)\}\s*<\/select>/);
});

test("PM-GOV-010 the agenda form offers delegation to a professional manager as an item type", () => {
  labelled({ PM_DELEGATION: "възлагане на управлението на професионален управител" });
});

test("PM-VOTE-010 the agenda form offers each decision art. 17 gives its own majority as an item type", () => {
  labelled({
    DEBT_RELIEF: "опрощаване, отсрочване или разсрочване на задължения",
    BOARD_ELECTION: "избор на управителен съвет (управител)",
    MAINTENANCE_OUTSOURCING: "възлагане на поддържането на общите части на външни лица",
    RUNNING_COST_SPLIT: "разпределяне на разходите за управление и поддържане",
    COMMON_PART_LETTING: "отдаване под наем на общи части",
  });
});

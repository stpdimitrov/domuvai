import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { historyRows, partOf } from "./commonParts.ts";
import { refused, undone } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const entrance = "../app/(console)/entrance";
const page = read(`${entrance}/common-parts/page.tsx`);
const actions = read(`${entrance}/common-parts/actions.ts`);
const sidebar = read(`${entrance}/EntranceSidebar.tsx`);

test("PM-ORG-008 the common parts are listed by nature and cost centre, added, corrected, and seeded only when empty", () => {
  assert.deepEqual(partOf({ name: "покрив", nature: "BY_NATURE", costCentre: "ремонт", entrance: "e" }), { name: "покрив", nature: "BY_NATURE", costCentre: "ремонт" });
  assert.match(page, /api\.GET\("\/api\/registry\/entrances\/\{entranceId\}\/common-parts",/);
  assert.match(page, /history\?\.data\?\.length === 0 && \(\s*<div style=\{CARD\}>\s*<ActForm act=\{seedParts\}/);
  assert.match(actions, /api\.POST\("\/api\/registry\/entrances\/\{entranceId\}\/common-parts\/seed"/);
  assert.match(actions, /api\.POST\("\/api\/registry\/entrances\/\{entranceId\}\/common-parts\/\{partId\}\/entries"/);
  assert.match(sidebar, /href: "\/entrance\/common-parts"/);
  const answer = { error: { error: "PM-ORG-008: the catalogue already holds a part named 'покрив'" }, response: { status: 400 } };
  assert.equal(undone(refused(answer), "впишете обща част"), "Системата не прие това: PM-ORG-008: the catalogue already holds a part named 'покрив'");
});

test("PM-SEC-004 the history is shown newest first and nothing in it can be edited or removed", () => {
  const base = { id: "1", partId: "1", name: "покрив", nature: "BY_NATURE" as const, seeded: true, withdrawn: false, enteredAt: "2026-12-01T08:00:00Z" };
  const rows = historyRows([
    base,
    { ...base, id: "2", corrects: "1", costCentre: "ремонт", enteredBy: "abcdef01-0000-0000-0000-000000000000" },
    { ...base, id: "3", corrects: "2", withdrawn: true },
  ]);
  assert.deepEqual(rows.map((r) => [r.id, r.did]), [["3", "Извадена от регистъра"], ["2", "Поправена"], ["1", "Вписана по подразбиране"]]);
  assert.deepEqual([rows[1].at, rows[1].by, rows[1].costCentre], ["01.12.2026 10:00", "abcdef01", "ремонт"]);
  assert.doesNotMatch(actions, /api\.(PUT|PATCH|DELETE)\(/);
  assert.doesNotMatch(page.slice(page.indexOf("historyRows(history.data)")), /ActForm/);
});

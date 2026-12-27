import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { escalationRows, modeOf, modeState } from "./agent.ts";
import { undone, refused } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const entrance = "../app/(console)/entrance";
const sidebar = read(`${entrance}/EntranceSidebar.tsx`);
const escalations = read(`${entrance}/escalations/page.tsx`);
const modePage = read(`${entrance}/assistant-mode/page.tsx`);
const modeActions = read(`${entrance}/assistant-mode/actions.ts`);

test("PM-AI-011 the manager sees the residents' escalations", () => {
  const rows = escalationRows([
    { escalationId: "e1", interactionId: "i1", capability: "ANSWER_GROUNDED_QUESTION", question: "Кога ⟨PERSON_1⟩ дължи?", escalatedAt: "2026-12-27T08:05:00Z", escalatedByIssuer: "x", escalatedBySubject: "y" },
    { escalationId: "e2", interactionId: "i2", capability: "NEW_ONE", escalatedAt: "2026-07-01T21:30:00Z", escalatedByIssuer: "x", escalatedBySubject: "y" },
  ]);
  assert.deepEqual(rows[0], { id: "e1", at: "27.12.2026 10:05", capability: "Отговор на въпрос", question: "Кога ⟨PERSON_1⟩ дължи?" });
  assert.deepEqual([rows[1].at, rows[1].capability, rows[1].question], ["02.07.2026 00:30", "NEW_ONE", "Въпросът не е запазен."]);
  assert.match(escalations, /api\.GET\("\/api\/agent\/entrances\/\{entranceId\}\/escalations"/);
  assert.match(escalations, /unansweredBy\(read,/);
  assert.doesNotMatch(escalations, /ActForm|<form|<input|escalatedBy/);
  assert.match(sidebar, /href: "\/entrance\/escalations"/);
});

test("PM-AI-013 the mode in force and its history are shown, and a refusal is shown verbatim", () => {
  const off = modeState({ on: "2026-12-27", inForce: "OFF", history: [] });
  assert.equal(off.inForce, "Изключен");
  assert.match(off.means, /не отговаря на нищо/);
  assert.equal(off.lapsed, undefined);
  const lapsed = modeState({
    on: "2026-12-27", inForce: "OFF", recorded: "EXTERNAL_EU",
    history: [{ id: "r1", mode: "EXTERNAL_EU", inForceFrom: "2026-11-02", reason: "решение", role: "BM", recordedAt: "2026-11-02T10:00:00Z" }],
  });
  assert.match(lapsed.lapsed ?? "", /не действа/);
  assert.deepEqual(lapsed.history[0], { id: "r1", mode: "Външен доставчик в ЕС", from: "02.11.2026", by: "Управител", at: "02.11.2026 12:00", reason: "решение" });
  assert.deepEqual(modeOf({ mode: "LOCAL_ONLY", reason: " решение " }), { mode: "LOCAL_ONLY", reason: "решение" });
  assert.ok("refused" in modeOf({ mode: "", reason: "x" }));
  assert.ok("refused" in modeOf({ mode: "OFF", reason: " " }));
  const words = "external processing needs a model provider's processing agreement in force on 2026-12-27";
  const said = undone(refused({ error: { error: words, rule: "PM-AI-013" }, response: { status: 409 } }), "запишете режима");
  assert.ok(said.includes(words) && said.includes("PM-AI-013"));
  assert.match(modeActions, /undoneBy\(answer,/);
  assert.match(modePage, /mode\.history\.map\(/);
  assert.match(sidebar, /href: "\/entrance\/assistant-mode"/);
});

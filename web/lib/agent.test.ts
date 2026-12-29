import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { escalationNoticeRows, escalationRows, evidenceParts, evidenceSources, modeOf, modeState, noticeRows, releaseRows } from "./agent.ts";
import { undone, refused, unansweredBy } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const entrance = "../app/(console)/entrance";
const sidebar = read(`${entrance}/EntranceSidebar.tsx`);
const escalations = read(`${entrance}/escalations/page.tsx`);
const modePage = read(`${entrance}/assistant-mode/page.tsx`);
const modeActions = read(`${entrance}/assistant-mode/actions.ts`);
const notices = read(`${entrance}/escalations/Notices.tsx`);
const noticeActions = read(`${entrance}/escalations/actions.ts`);
const evidencePage = read(`${entrance}/escalations/evidence/page.tsx`);

test("PM-AI-011 the manager sees the residents' escalations", () => {
  const rows = escalationRows([
    { escalationId: "e1", interactionId: "i1", capability: "ANSWER_GROUNDED_QUESTION", question: "Кога ⟨PERSON_1⟩ дължи?", escalatedAt: "2026-12-27T08:05:00Z", escalatedByIssuer: "x", escalatedBySubject: "y" },
    { escalationId: "e2", interactionId: "i2", capability: "NEW_ONE", escalatedAt: "2026-07-01T21:30:00Z", escalatedByIssuer: "x", escalatedBySubject: "y" },
  ]);
  assert.deepEqual(rows[0], { id: "e1", interactionId: "i1", at: "27.12.2026 10:05", capability: "Отговор на въпрос", question: "Кога ⟨PERSON_1⟩ дължи?", readAt: undefined, closed: undefined });
  assert.deepEqual([rows[1].at, rows[1].capability, rows[1].question], ["02.07.2026 00:30", "NEW_ONE", "Въпросът не е запазен."]);
  assert.match(escalations, /api\.GET\("\/api\/agent\/entrances\/\{entranceId\}\/escalations"/);
  assert.match(escalations, /unansweredBy\(read,/);
  assert.doesNotMatch(escalations, /escalatedBy/);
  assert.match(sidebar, /href: "\/entrance\/escalations"/);
});

test("PM-AI-011 the manager sees the escalation notices and marks an escalation read or closes it", () => {
  const notice = { id: "n1", escalationId: "e1", escalatedAt: "2026-12-27T08:05:00Z", basis: "b", basisHash: "h", lawVersion: "l", engineVersion: "e", createdAt: "2026-12-27T08:05:00Z" };
  assert.deepEqual(escalationNoticeRows([notice]), [{ id: "n1", escalationId: "e1", at: "27.12.2026 10:05" }]);
  const [row] = escalationRows([{
    escalationId: "e1", interactionId: "i1", capability: "ANSWER_GROUNDED_QUESTION", question: "?", escalatedAt: "2026-12-27T08:05:00Z",
    escalatedByIssuer: "x", escalatedBySubject: "y", readAt: "2026-12-27T09:00:00Z", closedAt: "2026-12-28T09:00:00Z", closeReason: "отговорено",
  }]);
  assert.deepEqual([row.readAt, row.closed], ["27.12.2026 11:00", { at: "28.12.2026 11:00", reason: "отговорено" }]);
  assert.match(escalations, /api\.GET\("\/api\/compliance\/entrances\/\{entranceId\}\/escalation-notices"/);
  assert.match(escalations, /unansweredBy\(noticed,/);
  assert.match(escalations, /r\.closed\s*\?[\s\S]*act=\{markRead\}[\s\S]*act=\{closeEscalation\}/);
  assert.match(noticeActions, /api\.POST\("\/api\/agent\/entrances\/\{entranceId\}\/escalations\/\{escalationId\}\/read"/);
  assert.match(noticeActions, /api\.POST\("\/api\/agent\/entrances\/\{entranceId\}\/escalations\/\{escalationId\}\/close"[^\n]*body: \{ reason \}/);
  assert.match(noticeActions, /const reason = String\(form\.get\("reason"\) \?\? ""\);/);
  assert.doesNotMatch(escalations, /!r\.readAt/);
  const [readAct, closeAct] = noticeActions.split("export async function markRead")[1].split("export async function closeEscalation");
  assert.match(readAct, /refused: answer \? undoneBy\(answer, /);
  assert.match(closeAct, /refused: answer \? undoneBy\(answer, /);
  const words = "a close states its reason, in at most 500 characters";
  assert.ok(undone(refused({ error: { error: words }, response: { status: 400 } }), "затворите въпроса").includes(words));
});

test("PM-AI-007 an escalation opens its interaction's evidence, read only, and a refused read shows nothing", () => {
  const evidence = {
    interactionId: "i1", question: "Въпрос?", released: "Отговор.", retrieved: ["r1", "r2"], modelProvider: "p", modelId: "m", modelVersion: "1",
    basis: "{}", basisHash: "h", lawVersion: "l", engineVersion: "e", releases: [],
  };
  const parts = evidenceParts(evidence);
  assert.deepEqual(evidenceSources(evidence).map((p) => p.text), ["r1\nr2", "p/m/1", "{}", "h", "l", "e"]);
  assert.equal(evidenceSources({ ...evidence, retrieved: [] })[0].text, "Няма извлечени записи.");
  assert.deepEqual(releaseRows(evidence), []);
  const release = { releaseRef: "n1", releasedByIssuer: "iss", releasedBySubject: "sub", releasedAt: "2026-12-27T08:05:00Z", contentHash: "c", corrected: true, contentHashKeyed: false };
  assert.deepEqual(releaseRows({ ...evidence, releases: [release] }), [{ ref: "n1", by: "iss · sub", at: "27.12.2026 10:05", hash: "c", keyed: "не", corrected: "да" }]);
  assert.match(evidencePage, /\[\.\.\.parts, \.\.\.sources\]\.map\(/);
  assert.match(evidencePage, /releases\?\.map\(/);
  assert.deepEqual(parts.map((p) => p.text), ["Въпрос?", undefined, undefined, undefined, "Отговор."]);
  assert.match(escalations, /<a href=\{`\/entrance\/escalations\/evidence\?/);
  assert.match(evidencePage, /api\.GET\("\/api\/agent\/entrances\/\{entranceId\}\/interactions\/\{interactionId\}\/evidence"/);
  assert.match(evidencePage, /unansweredBy\(read,/);
  assert.match(evidencePage, /const parts = read\?\.data && evidenceParts\(read\.data\);/);
  assert.doesNotMatch(evidencePage, /ActForm|<form|<input/);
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

test("PM-AI-014 the holder sees a demotion notice and marks it seen", () => {
  const notice = {
    id: "n1", capability: "DRAFT_NOTICE", previousClass: "AUTONOMOUS", newClass: "HUMAN_RELEASE", demotedOn: "2026-12-20",
    modelProvider: "p", modelId: "m", modelVersion: "1", released: 20, corrected: 7, correctionThreshold: "0.25", window: "P30D",
    basis: "b", basisHash: "h", lawVersion: "l", engineVersion: "e", createdAt: "2026-12-20T09:00:00Z",
  };
  const [row, marked] = noticeRows([notice, { ...notice, id: "n2", seenAt: "2026-12-27T08:05:00Z" }]);
  assert.deepEqual(row, {
    id: "n1", capability: "Проект на покана", change: "от „самостоятелно“ на „след одобрение от човек“", on: "20.12.2026",
    rates: "7 поправени от 20 одобрени; праг: 0.25; период: P30D", model: "p/m/1", seen: undefined,
  });
  assert.equal(marked.seen, "27.12.2026 10:05");
  assert.match(notices, /api\.GET\("\/api\/compliance\/entrances\/\{entranceId\}\/notices"/);
  assert.match(notices, /rows\.map\(/);
  assert.doesNotMatch(notices, /\.filter\(/);
  assert.match(notices, /n\.seen\s*\?[\s\S]*act=\{markSeen\}/);
  assert.match(noticeActions, /api\.POST\("\/api\/compliance\/entrances\/\{entranceId\}\/notices\/\{noticeId\}\/seen"/);
  assert.match(read(`${entrance}/escalations/page.tsx`), /<Notices entranceId=\{entranceId\}/);
});

test("PM-AI-014 a refused read shows the API's words", () => {
  const words = "an entrance's demotion notices are its manager's or board's";
  const said = unansweredBy({ error: { error: words, rule: "PM-AI-011" }, response: { status: 403 } }, "известията за понижение");
  assert.ok(said.includes(words) && said.includes("PM-AI-011"));
  assert.match(notices, /unansweredBy\(read,/);
  assert.match(noticeActions, /undoneBy\(answer,/);
});

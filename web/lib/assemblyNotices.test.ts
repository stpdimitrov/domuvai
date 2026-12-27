import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ANNOUNCED, archiveOf, custodianOf, draftRow, protocolTitle, releaseOf, removalOf } from "./assemblyNotices.ts";
import { refused, undone } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const entrance = "../app/(console)/entrance";
const page = read(`${entrance}/assembly/page.tsx`);
const actions = read(`${entrance}/assembly/noticeActions.ts`);
const posted = read(`${entrance}/posted-notices/page.tsx`);
const shown = (status: number, error: string, act: string) => undone(refused({ error: { error }, response: { status } }), act);

test("PM-AI-002 a draft is released only by a person's button, as written, and the posting names the release", () => {
  assert.deepEqual(releaseOf({ proposal: " p1 " }), { proposalId: "p1" });
  assert.equal(actions.match(/assemblyId\}\/notice-releases"/g)?.length, 1);
  assert.match(actions, /export async function releaseNotice\(_: FormState, form: FormData\)/);
  assert.match(page, /<ActForm act=\{releaseNotice\}/);
  assert.doesNotMatch(page, /notice-releases|releaseNotice\(/);   // the page reads; it never releases by itself
  assert.match(page, /releaseId=\{release\}/);
  assert.match(read(`${entrance}/assembly/actions.ts`), /releaseId: values\.releaseId/);
});

test("PM-AI-010 a draft is shown read-only and only as the API offers it; its refusal is shown verbatim", () => {
  assert.match(page, /notice-drafts\/\{proposalId\}/);
  assert.match(page, /<pre[^>]*>\{draft\.data\.content\}<\/pre>/);
  assert.match(page, /unanswered\(draft\.by, "черновата"\)/);
  const said = "the draft lacks: часът на събранието (18:00) (PM-AI-010)";
  assert.ok(shown(422, said, "освободите поканата").includes(said));
});

test("PM-GOV-007 the template's item is removed with the reason as typed, and the refusal is shown verbatim", () => {
  assert.deepEqual(removalOf({ reason: " отчетът е отложен " }), { reason: "отчетът е отложен" });
  assert.deepEqual(removalOf({}), { reason: "" });
  assert.match(page, /a\.agenda\.filter\(\(i\) => i\.templateRef\)/);
  assert.match(actions, /agenda\/\{itemId\}\/removal"/);
  const said = "only an item the agenda template put there is taken off";
  assert.equal(shown(409, said, "махнете точката"), `Системата не прие това: ${said}`);
});

test("PM-GA-006 removing from a noticed assembly says the notice is void, and the posted notice states what the API states", () => {
  assert.match(actions, /input\.noticed \? "&removed=1" : ""/);
  assert.match(page, /Точка е махната след обявяването на поканата/);
  assert.match(posted, /\{i\.agenda\}/);
  assert.match(posted, /\{i\.place\}/);
});

test("PM-GA-022 the protocol's archive is listed oldest first as returned and a new record added, none edited", () => {
  assert.match(page, /archive\.data\.history\.map/);
  assert.doesNotMatch(page, /history\.(sort|reverse)/);
  assert.match(actions, /api\.POST\("\/api\/assembly\/entrances\/\{entranceId\}\/assemblies\/\{assemblyId\}\/protocol-archive"/);
});

test("PM-DOC-007 location and custodian are sent, and what is empty is left for the API to name", () => {
  assert.deepEqual(archiveOf({ location: " шкаф 2 ", custodian: "Иван" }), { location: "шкаф 2", custodian: "Иван" });
  assert.deepEqual(JSON.parse(JSON.stringify(archiveOf({ location: "  " }))), {});
  assert.match(page, /Сканираното копие не е оригиналът/);
});

test("PM-SYS-014 a record goes under the form's key, so the same form sent again is the same record", () => {
  assert.match(actions, /"Idempotency-Key": input\.key/);
  assert.match(page, /key: randomUUID\(\) \}\} button="Впиши мястото"/);
});

test("PM-SEC-001 who may act is the API's: a 403 is shown in its words", () => {
  assert.match(shown(403, "PM-GA-022: not allowed", "впишете"), /Нямате право да впишете: PM-GA-022: not allowed/);
  assert.doesNotMatch(page, /role === "(BM|MB)"/);
});

test("PM-SEC-002 a custodian the API leaves out is not filled in, and posted notices show only what was posted", () => {
  const entry = { id: "1", location: "шкаф", recordedAt: "2026-12-01T10:00:00Z" };
  assert.equal(custodianOf(entry), "не се показва за вашата роля");
  assert.equal(custodianOf({ ...entry, custodian: "Иван" }), "Иван");
  assert.doesNotMatch(posted, /PartyName|votes|units/);
});

test("PM-SEC-004 every record is added by a POST; nothing on these screens edits or deletes one", () => {
  assert.doesNotMatch(actions, /api\.(PUT|DELETE|PATCH)/);
});

test("PM-GA-004 the invitation shows the day it was posted as the API returns it", () => {
  assert.match(posted, /sofiaTime\(i\.postedAt\)/);
  assert.match(read(`${entrance}/EntranceSidebar.tsx`), /href: "\/entrance\/posted-notices"/);
});

test("PM-GA-020 a posted protocol is listed with its day, place and each decision's standing", () => {
  assert.equal(protocolTitle({ decisions: [], postedOn: "2026-12-01" }), "Протокол от общо събрание");
  assert.equal(protocolTitle({ decisions: [], postedOn: "2026-12-01", paperDecisionId: "d", protocolRef: "7" }), "Протокол на неприсъствено решение 7");
  assert.equal(ANNOUNCED.PROVISIONAL, "предварително");
  assert.match(posted, /date\(p\.postedOn\)/);
});

test("PM-SYS-004 no screen here computes a date or a deadline: the API's are shown", () => {
  for (const source of [posted, actions, read("./assemblyNotices.ts")]) assert.doesNotMatch(source, /new Date\(|Date\.now|setDate|\+ ?30|\+ ?7\b/);
});

test("PM-AI-002 the drafts are listed with their releases", () => {
  const listed = { proposalId: "p1", proposedAt: "2026-12-01T10:00:00Z", passedValidation: false, missing: ["часът на събранието"] };
  const open = draftRow(listed);
  assert.equal(open.validation, "не минава проверката: часът на събранието");
  assert.equal(open.release, null);
  const release = { id: "r", proposalId: "p1", proposedHash: "aa", contentHash: "bb", releasedBy: "u", roleHeld: "BM", releasedAt: "2026-12-02T10:00:00Z" };
  const done = draftRow({ ...listed, passedValidation: true, missing: [], release });
  assert.equal(done.validation, "минава проверката");
  assert.deepEqual(done.release, { by: "u", role: "BM", at: "02.12.2026 12:00", hash: "bb", proposedHash: "aa" });
  assert.match(page, /assemblyId\}\/notice-drafts", of\)/);
  assert.match(page, /drafts\.data\.map\(draftRow\)/);
  assert.match(page, /unanswered\(drafts\.by, "черновите на поканата"\)/);
  assert.doesNotMatch(page, /name="draft"/);   // opened from the list, never an id typed by hand
});

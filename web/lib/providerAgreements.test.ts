import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { agreementOf, agreementRows } from "./providerAgreements.ts";
import { refused, undone } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const firm = "../app/(console)/(firm)";
const page = read(`${firm}/provider-agreements/page.tsx`);
const actions = read(`${firm}/provider-agreements/actions.ts`);
const sidebar = read(`${firm}/FirmSidebar.tsx`);

const record = (id: string, over: object = {}) => ({
  id, provider: "Модел АД", locality: "EXTERNAL_EU" as const, agreementRef: "DPA-1", documentHash: "a".repeat(64),
  validFrom: "2026-01-01", recordedByIssuer: "x", recordedBySubject: "y", recordedAt: "2026-01-01T08:00:00Z", ...over,
});

test("PM-AI-013 the provider agreements are listed with their last day in force", () => {
  const [ended, open, local] = agreementRows([
    record("1", { validTo: "2026-03-01" }),
    record("2", { validFrom: "2026-03-01" }),
    record("3", { provider: "Друг", locality: "LOCAL" }),
  ], "2026-12-27");
  assert.equal(ended.until, "последен ден в сила: 28.02.2026");
  assert.match(ended.replaced ?? "", /01\.03\.2026/);
  assert.deepEqual([open.until, open.from, open.replaced], ["в сила", "01.03.2026", undefined]);
  assert.deepEqual([local.locality, local.reference, local.hash], ["Локален модел", "DPA-1", "a".repeat(64)]);
  // an open record a later one replaces is not said to be in force
  assert.equal(agreementRows([record("1"), record("2", { validFrom: "2026-05-01" })], "2026-12-27")[0].until, "без крайна дата");
  assert.equal(agreementRows([record("1", { validFrom: "2027-02-01" })], "2026-12-27")[0].until, "влиза в сила на 01.02.2027");
  assert.match(page, /api\.GET\("\/api\/agent\/provider-agreements"\)/);
  assert.match(page, /unansweredBy\(read,/);
  assert.match(sidebar, /href: "\/provider-agreements"/);
});

test("PM-AI-013 a refusal is shown verbatim and the form is kept", () => {
  const words = "Модел АД already stands from 2026-03-01: a record for it is dated from then or later";
  const said = undone(refused({ error: { error: words, rule: "PM-AI-013" }, response: { status: 409 } }), "запишете споразумението");
  assert.ok(said.includes(words) && said.includes("PM-AI-013"));
  assert.match(actions, /return \{ input, refused: answer \? undoneBy\(answer,/);
  const input = { provider: " Модел АД ", locality: "LOCAL", agreementRef: "DPA-2", documentHash: "A".repeat(64), validFrom: "2026-04-01", validTo: "" };
  assert.deepEqual(agreementOf(input), { provider: "Модел АД", locality: "LOCAL", agreementRef: "DPA-2", documentHash: "a".repeat(64), validFrom: "2026-04-01" });
  for (const name of ["provider", "locality", "agreementRef", "documentHash", "validFrom"]) assert.ok("refused" in agreementOf({ ...input, [name]: "" }), name);
});

test("PM-AI-013 a withdrawal is labelled as never in force", () => {
  assert.equal(agreementRows([record("1", { validTo: "2026-01-01" })], "2026-12-27")[0].until, "оттеглено, никога в сила");
});

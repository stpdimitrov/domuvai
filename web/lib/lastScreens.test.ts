import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { birthMonthOf, paperActOf } from "./lastScreens.ts";
import { undoneBy } from "./refusal.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/${f}`, import.meta.url), "utf8");

test("PM-DOC-008 the stored validation report is downloaded through this site's route, never an API address", () => {
  const link = source("entrance/ValidationReport.tsx");
  assert.match(link, /href=\{`\/entrance\/signature-report\?/);
  assert.doesNotMatch(link, /API_URL|\/api\//);
  const route = source("entrance/signature-report/route.ts");
  assert.match(route, /api\.GET\("\/api\/evidence\/entrances\/\{entranceId\}\/documents\/\{documentId\}\/signature-report"/);
  assert.match(route, /unansweredBy\(answer, /);
  for (const page of ["energy", "violations", "constative-protocols", "case-files"]) assert.match(source(`entrance/${page}/page.tsx`), /<ValidationReport /, page);
});

test("PM-GOV-018 the paper act is sent as typed, and an unfilled field is refused before anything is sent", () => {
  const typed = { signedHash: "ab", evidenceRef: " акт 1 ", signedOn: "2026-12-01" };
  assert.deepEqual(paperActOf(typed), { signedHash: "ab", evidenceRef: "акт 1", signedOn: "2026-12-01" });
  for (const gap of ["signedHash", "evidenceRef", "signedOn"]) assert.ok("refused" in paperActOf({ ...typed, [gap]: "" }), gap);
});

test("PM-SEC-002 the paper act shows who recorded it only when the API gives it", () => {
  assert.match(source("entrance/fund/handover/PaperAct.tsx"), /act\.recordedByParty &&/);
});

test("PM-FEE-005 a month of birth is sent as year and month only, never a day", () => {
  assert.deepEqual(birthMonthOf({ bornIn: "2021-03" }), { bornIn: "2021-03" });
  for (const bornIn of ["2021-03-04", "2021-13", "2021", ""]) assert.ok("refused" in birthMonthOf({ bornIn }), bornIn);
});

test("PM-BOOK-005 the month of birth is entered by the API alone, and its refusal keeps the form", () => {
  const actions = source("entrance/household/birth.ts");
  assert.match(actions, /household\/\{memberId\}\/birth-month/);
  assert.match(actions, /\{ input, refused: undoneBy\(answer, /);
});

test("PM-BOOK-011 a party without an entrance is shown by id alone", () => {
  const section = source("(firm)/registry/Unattached.tsx").split("export default")[1];
  assert.match(section, /p\.partyId/);
  assert.doesNotMatch(section, /fullName|idValue|address/);
});

test("PM-SEC-001 a refusal is shown in the API's own words, led by its rule", () => {
  assert.equal(undoneBy({ error: { error: "not yours", rule: "PM-SEC-001" }, response: { status: 403 } }, "записвате"), "Нямате право да записвате: PM-SEC-001: not yours");
});

test("PM-SEC-004 the web names no author of an entry: who made it is the sign-in's, recorded by the API", () => {
  assert.doesNotMatch(source("entrance/household/birth.ts") + source("entrance/fund/handover/recordPaperAct.ts"), /recordedBy/);
});

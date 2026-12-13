import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { officesIn, professional, PROFESSIONAL_MANAGER } from "./deployment.ts";
import { FIRM, OFFICE } from "./mandate.ts";

const answer = (data?: unknown, status = 200) => ({ data, response: { status } });
const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const kotlin = read("../../app/src/main/kotlin/zues/app/identity_org/Deployment.kt");
const console_ = read("./console.ts");
const mandates = read("../app/(console)/entrance/mandates/page.tsx");
const forms = read("../app/(console)/entrance/mandates/MandateForms.tsx");
const dashboard = read("../app/(console)/entrance/page.tsx");

test("PM-PMC-014 a self-managed deployment is offered no firm's office, register entry or banner; the statutory forms stay", () => {
  // the feature's name is the API's own
  assert.match(kotlin, new RegExp(`enum class DeploymentFeature \\{[^}]*\\b${PROFESSIONAL_MANAGER},`));
  // the API's answer decides: no feature named — self-managed; the feature named — professional
  assert.equal(professional(answer({ mode: "SELF_MANAGED", features: [] })), false);
  assert.equal(professional(answer({ mode: "PROFESSIONAL", features: [PROFESSIONAL_MANAGER] })), true);
  // unread is shown as before: the API's refusal stays the guard, a firm's blocking banner never vanishes on a failed read
  for (const unread of [null, answer(undefined, 500), answer(undefined, 403), answer({ mode: "SELF_MANAGED" })]) assert.equal(professional(unread), true);
  // the offices: every statutory one in both modes, the firm's only where professional
  assert.deepEqual(officesIn(true), OFFICE);
  assert.ok(!(FIRM in officesIn(false)));
  assert.deepEqual(Object.keys(officesIn(false)), Object.keys(OFFICE).filter((o) => o !== FIRM));
  // read once per request, from the API's own endpoint
  assert.match(console_, /export const isProfessional = cache\(async \(\) => professional\(await reach\(\(\) => api\.GET\("\/api\/identity\/deployment"\)\)\)\)/);
  // the mandates page: the offices are the deployment's, the register form and its read only where professional
  assert.match(mandates, /<RecordForm entrance=\{view\.entrance\.id\} offices=\{officesIn\(pro\)\} \/>/);
  assert.match(mandates, /\{pro && <RegisterForm /);
  assert.match(mandates, /view\.kind === "ok" && pro \? await reach\(\(\) => api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/pm-registration"/);
  for (const statutory of ["BoardForm", "EndForm", "RefusalForm", "TieForm", "UntieForm"]) assert.match(mandates, new RegExp(`\\n {10}<${statutory} `), statutory);
  // the form: the offices it is given, the delegation field with the firm's office alone
  assert.match(forms, /Object\.entries\(offices\)\.map/);
  assert.match(forms, /\{FIRM in offices && \(\s*<>\s*<label className="wide">Решение на общото събрание за възлагане/);
  // the dashboard: the register is neither read nor bannered in a self-managed deployment
  assert.match(dashboard, /pro \? reach\(\(\) => api\.GET\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/pm-registration"/);
  assert.match(dashboard, /const register = pro \? registrationBanner\(entry\) : null;/);
});

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { checkLine, unavailable, unconfirmed } from "./qesBallot.ts";

const source = (f: string) => readFileSync(new URL(f, import.meta.url), "utf8");
const assembly = "../app/(console)/entrance/assembly";
const [actions, form, page] = ["qesActions.ts", "QesBallotForm.tsx", "page.tsx"].map((f) => source(`${assembly}/${f}`));
const port = source("../../app/src/main/kotlin/zues/app/evidence/QesValidation.kt");

test("PM-GA-018 each check is the API's verdict, a failed one with the API's own reason", () => {
  assert.equal(checkLine({ check: "QUALIFIED_SIGNATURE", passed: true }), "подписът е квалифициран: да");
  assert.equal(checkLine({ check: "SIGNER_NAME", passed: false, reason: "the certificate's name is not the owner's name of record" }),
    "името в удостоверението е на собственика: не — the certificate's name is not the owner's name of record");
});

test("PM-GA-018 with no validator the API's 503 words are shown verbatim, and nothing else is a 503", () => {
  const said = /class QesValidationUnavailable : RuntimeException\("([^"]+)"\)/.exec(port)?.[1];
  assert.ok(said);
  assert.equal(unavailable({ error: { error: said, rule: "PM-GA-018" }, response: { status: 503 } }), said);
  assert.equal(unavailable({ error: { error: said }, response: { status: 409 } }), undefined);
  assert.equal(unavailable({ response: { status: 503 } }), undefined);
});

test("PM-GA-018 nothing is recorded without the tick that the certificate names the owner", () => {
  assert.ok(unconfirmed(false));
  assert.equal(unconfirmed(true), undefined);
  assert.match(form, /name="nameMatch"[^>]*required/);
  assert.match(actions, /unconfirmed\(form\.get\("nameMatch"\) === "on"\)/);
  assert.ok(actions.indexOf("unconfirmed(form") < actions.indexOf('agenda/{itemId}/absentee-ballots", {'));
});

test("PM-GA-018 the signer's name is shown before the record form, offered only for a signature the API accepts", () => {
  assert.ok(form.indexOf("view.signerName") < form.indexOf('name="nameMatch"'));
  assert.match(form, /view\.acceptable/);
  assert.match(page, /<BallotForm [^]*<QesBallotForm /);      // the handwritten path stays beside it
});

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { checkLine, MAX_SIGNED_BYTES, offersRecord, recordBody, tooBig, unavailable } from "./qesBallot.ts";

const port = readFileSync(new URL("../../app/src/main/kotlin/zues/app/evidence/QesValidation.kt", import.meta.url), "utf8");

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

const typed = { ownerPartyId: "o", choice: "FOR", documentRef: "12", receivedOn: "2026-12-30", documentSha256: "ab", signature: "AA==" };

test("PM-GA-018 with no tick, or one from another check, there is a refusal and no body", () => {
  for (const ticked of [undefined, "", "on", "earlier-check"]) {
    const built = recordBody(typed, "this-check", ticked);
    assert.ok("refused" in built && built.refused);
    assert.ok(!("body" in built));
  }
  assert.ok("refused" in recordBody(typed, "", ""));
});

test("PM-GA-018 the tick on the matching check records the checked signature with nameMatchConfirmed", () => {
  const { signature, ...fields } = typed;
  assert.deepEqual(recordBody(typed, "this-check", "this-check"), { body: { ...fields, signature: "QES", qes: { signature, nameMatchConfirmed: true } } });
});

test("PM-GA-018 recording is offered only for an acceptable check, not changed after and not yet entered", () => {
  const check = { acceptable: true, checkId: "c" };
  assert.equal(offersRecord(check, undefined, false), true);
  assert.equal(offersRecord({ ...check, acceptable: false }, undefined, false), false);
  assert.equal(offersRecord(check, "c", false), false);
  assert.equal(offersRecord(check, undefined, true), false);
  assert.equal(offersRecord(undefined, undefined, false), false);
});

test("PM-GA-018 a signed file over the cap is refused in words, one at the cap is not", () => {
  assert.equal(tooBig(MAX_SIGNED_BYTES), undefined);
  assert.ok(tooBig(MAX_SIGNED_BYTES + 1));
  assert.ok(Math.ceil(MAX_SIGNED_BYTES / 3) * 4 < 15 * 1024 * 1024);
});

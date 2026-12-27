import assert from "node:assert/strict";
import { test } from "node:test";
import { drawOf, protocolView } from "./constativeProtocol.ts";
import { refused, undone } from "./refusal.ts";

const protocol = {
  documentId: "d1", contentHash: "abc", violationId: "v1", drawnOn: "2026-12-01", complete: false,
  required: { executive: "MANAGER" as const, boardMembers: [], manager: "m1", ownersOrUsers: 2 },
  signatures: [{ partyId: "m1", capacity: "MANAGER" as const, signedHash: "abc", signedAt: "2026-12-01T10:00:00.123456Z" }],
};

test("PM-DOC-003 the signatories, signatures, hash and dates are shown exactly as returned", () => {
  const v = protocolView(protocol);
  assert.equal(v.drawnOn, "2026-12-01");
  assert.equal(v.hash, "abc");
  assert.deepEqual(v.required, ["управител: m1", "собственик или ползвател: 2 души"]);
  assert.deepEqual(v.signatures, [{ party: "m1", capacity: "управител", signedAt: "2026-12-01T10:00:00.123456Z", signedHash: "abc" }]);
  assert.equal(v.offersSigning, true);
});

test("PM-DOC-003 a signed protocol offers no further signing and no edit", () => {
  const v = protocolView({ ...protocol, complete: true });
  assert.equal(v.offersSigning, false);
  assert.equal(v.state, "подписан от всички изискуеми лица");
});

test("PM-DOC-003 a refusal to sign is shown in the API's words", () => {
  const said = "you have signed this protocol already: a signature is recorded once (PM-DOC-003)";
  assert.ok(undone(refused({ error: { error: said }, response: { status: 409 } }), "подпишете").includes(said));
});

test("PM-SYS-003 the protocol is asked for in Bulgarian, and what is empty is left for the API to name", () => {
  assert.deepEqual(JSON.parse(JSON.stringify(drawOf({ violation: "v1", party: "", location: "  вход " }))), { violationId: "v1", location: "вход", language: "BG" });
});

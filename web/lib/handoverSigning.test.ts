import assert from "node:assert/strict";
import { test } from "node:test";
import { bothSides, NOT_QUALIFIED, sideLines, sideOf, signingLine, signRefused } from "./handoverSigning.ts";

const hash = "a".repeat(64);
const sig = (side: "OUTGOING" | "INCOMING", signedHash = hash) =>
  ({ side, signedHash, provider: "test-qes", signature: "x", signedAt: "2026-12-01T10:00:00Z", signerPartyId: "p-" + side });

test("PM-FUND-010 the handover statement reads signed by both parties only when the API records both sides", () => {
  assert.equal(bothSides({ status: "ISSUED" }), false);
  assert.equal(bothSides({ status: "SIGNED" }), true);
  const one = sideLines({ basisHash: hash, status: "ISSUED", signatures: [sig("OUTGOING")] });
  assert.deepEqual(one.map((l) => l.line), ["предаваща страна: записан 01.12.2026 · test-qes · лице p-OUTGOING", "приемаща страна: няма записан подпис"]);
  // a signature over another hash than the statement's is said so, never passed as the statement's
  const off = sideLines({ basisHash: hash, status: "ISSUED", signatures: [sig("INCOMING", "b".repeat(64))] });
  assert.ok(off[1].mismatch && off[1].line.endsWith("хешът НЕ е на отчета"));
  // an owner reads no signer: none is named
  assert.equal(sideLines({ basisHash: hash, status: "ISSUED", signatures: [{ ...sig("OUTGOING"), signerPartyId: undefined }] })[0].line, "предаваща страна: записан 01.12.2026 · test-qes");
  assert.match(NOT_QUALIFIED, /не са квалифицирани/);
  assert.match(NOT_QUALIFIED, /#57/);
});

test("PM-SEC-001 only the named party signs a side: the API's 403, 409 and 503 in its words, and only its two sides are sent", () => {
  assert.equal(sideOf("OUTGOING"), "OUTGOING");
  assert.equal(sideOf("BOTH"), null);
  assert.equal(signRefused({ error: { error: "the OUTGOING side is signed by the party the statement names on it, and only by them", rule: "PM-FUND-010" }, response: { status: 403 } }),
    "Нямате право да подпишете отчета от тази страна: PM-FUND-010: the OUTGOING side is signed by the party the statement names on it, and only by them");
  assert.equal(signRefused({ error: { error: "qualified signing is not available: no signature provider is configured (ADR-015)" }, response: { status: 503 } }),
    "Системата не прие това: qualified signing is not available: no signature provider is configured (ADR-015)");
});

test("PM-FUND-010 the lists show each statement's signing as the API reads it, never a fixed line", () => {
  const issued = (signatures: ReturnType<typeof sig>[]) => ({ basisHash: hash, status: "ISSUED" as const, signatures });
  assert.equal(signingLine(issued([])), "Не е подписан от страните — няма записан подпис.");
  assert.equal(signingLine(issued([sig("OUTGOING")])), "Подписан само от едната страна (предаваща страна) — чака подписа на приемаща страна.");
  assert.equal(signingLine({ basisHash: hash, status: "SIGNED", signatures: [sig("OUTGOING"), sig("INCOMING")] }), "Подписан от двете страни (записани подписи).");
  // two sides in the list but not the API's SIGNED: not called signed by both
  assert.equal(signingLine(issued([sig("OUTGOING"), sig("INCOMING")])), "Записани са подписи на страните, но системата не води отчета за подписан — отворете го.");
  assert.match(signingLine(issued([sig("INCOMING", "b".repeat(64))])), /НЕ е на отчета/);
});

import test from "node:test";
import assert from "node:assert/strict";
import { accountLines, documentLines, paperActLine, partHistoryLines, partLines, signingFacts, statementFacts, statementLines } from "./myFund.ts";

const PARTY = "33333333-3333-3333-3333-333333333333";
const statement = {
  id: "s1", basisHash: "abc", lawVersion: "L1", engineVersion: "E1", recordedBy: PARTY, basis: `{"party":"${PARTY}"}`,
  statement: {
    entranceId: "e", fundAccountId: "f", handoverOn: "2026-10-01", issuedOn: "2026-10-02", issuedAt: "2026-10-02T09:00:00Z",
    iban: "BG00TEST", holderName: "Етажна собственост", openingMinor: 0, receivedMinor: 105000, paidOutMinor: 48000, closingMinor: 57000,
    bankBalanceMinor: 57000, differenceMinor: 0, committedMinor: 42500, availableMinor: 14500, reconciled: true, inherited: [],
    outgoingPartyId: PARTY, incomingPartyId: PARTY,
  },
};

test("PM-FUND-004 each account is shown with its IBAN and holder, the fund's first, and no holder's id", () => {
  const lines = accountLines([
    { id: "2", purpose: "OPERATING", iban: "BG02", holderName: "Х", holderKind: "MANAGER", holderParty: PARTY },
    { id: "1", purpose: "REPAIR_RENEWAL", iban: "BG01", holderName: "ЕС", holderKind: "CONDOMINIUM" },
  ]);
  assert.deepEqual(lines.map((l) => l.iban), ["BG01", "BG02"]);
  assert.match(lines[0].holder, /етажната собственост/);
  assert.doesNotMatch(JSON.stringify(lines), /3333/);
});

test("PM-FUND-010 a statement, its signing and its paper act show the API's figures and no party", () => {
  assert.equal(statementLines([statement], "/x")[0].href, "/x?statement=s1");
  const facts = statementFacts(statement);
  assert.ok(facts.some(([k, v]) => k === "Крайно салдо" && v.includes("570,00")));
  assert.doesNotMatch(JSON.stringify(facts), /3333/);
  const signing = signingFacts({ statementId: "s1", basisHash: "abc", status: "ISSUED",
    signatures: [{ side: "OUTGOING", signedHash: "abc", provider: "p", signature: "x", signedAt: "2026-10-02T09:00:00Z", signerPartyId: PARTY }] });
  assert.match(signing.summary, /само от едната страна/);
  assert.doesNotMatch(JSON.stringify(signing), /3333/);
  const act = paperActLine({ id: "a", statementId: "s1", signedHash: "abc", evidenceRef: "акт 1", signedOn: "2026-10-03", recordedOn: "2026-10-04", recordedAs: "INCOMING", recordedByParty: PARTY });
  assert.match(act, /03\.10\.2026.*акт 1/);
  assert.doesNotMatch(act, /3333/);
});

test("PM-DOC-001 a document shows its hash, time and entity, newest first, not its author", () => {
  const d = { id: "d1", documentKey: "k", entranceId: "e", authorPartyId: PARTY, contentHash: "h1", entityRef: "unit:1", kind: "NOTICE" as const, mediaType: "application/pdf", storedAt: "2026-10-01T09:00:00Z", versionNo: 1 };
  const lines = documentLines([d, { ...d, id: "d2", versionNo: 2 }]);
  assert.equal(lines[0].title, "Покана · версия 2");
  assert.equal(lines[0].hash, "h1");
  assert.doesNotMatch(JSON.stringify(lines), /3333/);
});

test("PM-ORG-008 parts by nature apart from those by agreement, with their cost centre, and a history without who entered", () => {
  assert.equal(partLines([{ partId: "p", entryId: "e", name: "Покрив", nature: "BY_NATURE", seeded: true }])[0].detail, "обща по предназначение · разходен център: не е посочен");
  const history = partHistoryLines([{ id: "1", partId: "p", name: "Покрив", nature: "BY_AGREEMENT", seeded: false, withdrawn: false, enteredAt: "2026-10-01T09:00:00Z", enteredBy: PARTY }]);
  assert.match(history[0].text, /Вписана: Покрив, обща по споразумение/);
  assert.doesNotMatch(JSON.stringify(history), /3333/);
});

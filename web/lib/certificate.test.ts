import assert from "node:assert/strict";
import { test } from "node:test";
import { certificateLine, figures, signatory, type Certificate } from "./certificate.ts";

const MANAGER = "11111111-1111-4111-8111-111111111111";
const CHAIR = "22222222-2222-4222-8222-222222222222";
const issued: Certificate = {
  certificateId: "c-1", unitId: "u-1", issuedOn: "2026-12-07", issuedAt: "2026-12-07T08:00:00Z", issuedBy: MANAGER,
  totalMinor: 18300, advanceMinor: 16800, netMinor: 1500, basisHash: "h", lawVersion: "1.3", engineVersion: "e",
};

test("PM-DEBT-007 the certificate's figures are the API's, frozen at issue — unpaid, advance and owed, none computed", () => {
  assert.deepEqual(figures(issued), [
    ["Неплатени задължения", "€183,00"],
    ["Аванс, внесен от обекта", "€168,00"],
    ["Дължимо към датата на удостоверението", "€15,00"],
  ]);
  // a figure the web would compute (183 − 168) is not what is shown when the API froze another
  assert.equal(figures({ ...issued, netMinor: 0 })[2][1], "€0,00");
});

test("PM-DEBT-007 the certificate is dated and signed: its day, what was owed and its signatory, by name and office", () => {
  const offices = [
    { partyId: MANAGER, partyName: "Георги Илиев", role: "BM", chair: false },
    { partyId: CHAIR, partyName: "Мария Иванова", role: "MB", chair: true },
    { partyId: CHAIR, partyName: "Мария Иванова", role: "OWN", chair: false },
  ];
  assert.equal(certificateLine(issued, signatory(MANAGER, offices)), "07.12.2026 · дължимо €15,00 · подписано от Георги Илиев (управител)");
  assert.equal(signatory(CHAIR, offices), "Мария Иванова (председател на управителния съвет)");
  // no office on the day names the party: said by its id, never a name from elsewhere, never blank
  assert.equal(signatory(MANAGER, [{ partyId: MANAGER, partyName: "Георги Илиев", role: "OWN", chair: false }]), `страна ${MANAGER}`);
  assert.equal(signatory(MANAGER, undefined), `страна ${MANAGER}`);
  assert.equal(signatory(undefined, offices), "подписалият не е посочен");
});

import assert from "node:assert/strict";
import { test } from "node:test";
import { announcementLine, claimRows, debtorGroups, debtorLine, groupHeading, groupRows, packetLine, packetRequest, periodLine, tallyLines, totalRows, type Packet, type PacketGroup } from "./enforcement.ts";

const OWNER = "11111111-1111-4111-8111-111111111111";
const issued: Packet = {
  packetId: "p-1", issuedBy: "b-1", issuedAt: "2026-12-08T09:00:00Z", basisHash: "h", lawVersion: "1.3", engineVersion: "e",
  contents: {
    rule: "PM-DEBT-003", unitId: "u-1", issuedOn: "2026-12-08",
    decision: { decisionId: "GA-2026-03-12-4", text: "Такса управление", takenOn: "2026-03-12", protocolRef: "П-1" },
    tally: { majorityRuleId: "PM-VOTE-003", denominator: "REPRESENTED", comparison: "MORE_THAN", thresholdPct: "50", represented: "72.500", forParts: "60.000", againstParts: "10.000", abstainParts: "2.500", merged: false },
    announcement: { postedOn: "2026-03-14", place: "входното табло", recordedAt: "2026-03-14T10:30:00Z" },
    debtors: [{ partyId: OWNER, share: "1/2", name: "Надя Тодорова" }, { partyId: "22222222-2222-4222-8222-222222222222", share: "1/2" }],
    items: [{ debtDate: "2026-09-01", dueOn: "2026-09-15", outstandingMinor: 8000 }, { debtDate: "2026-10-01", dueOn: "2026-10-15", outstandingMinor: 12000 }],
    overdueMinor: 20000, advanceMinor: 1500, claimMinor: 18500,
  },
};

test("PM-DEBT-003 a packet is issued under a passed decision, its tally shown on its denominator, its claim the API's", () => {
  assert.equal(packetLine(issued), "08.12.2026 · решение GA-2026-03-12-4 · претендирано €185,00");
  assert.deepEqual(tallyLines(issued.contents.tally), [
    "Мнозинство: повече от 50% от представените идеални части · PM-VOTE-003",
    "Представени: 72.500% · за 60.000% · против 10.000% · въздържали се 2.500%",
  ]);
  // a decision taken on paper carries no tally: said so, never given one
  assert.deepEqual(tallyLines(undefined), ["Решението е без записано преброяване (взето по протокол на хартия)."]);
});

test("PM-DEBT-004 the packet holds the announcement act, the debtors by name and share, and the itemised claim", () => {
  assert.equal(announcementLine(issued.contents.announcement), "Протоколът е обявен на 14.03.2026 — входното табло (актът записан 2026-03-14 10:30 UTC)");
  assert.equal(announcementLine({ postedOn: "2026-03-14", recordedAt: "2026-03-14T10:30:00Z" }), "Протоколът е обявен на 14.03.2026 (актът записан 2026-03-14 10:30 UTC)");
  assert.deepEqual(issued.contents.debtors.map(debtorLine), ["Надя Тодорова · дял 1/2", "страна 22222222-2222-4222-8222-222222222222 · дял 1/2"]);
  assert.deepEqual(claimRows(issued.contents), [
    ["Задължение от 01.09.2026, падеж 15.09.2026", "€80,00"],
    ["Задължение от 01.10.2026, падеж 15.10.2026", "€120,00"],
    ["Просрочено общо", "€200,00"],
    ["Аванс, внесен от обекта", "€15,00"],
    ["Претендирана сума", "€185,00"],
  ]);
  // the claim is the API's as frozen, not one the web would compute from the items
  assert.equal(claimRows({ ...issued.contents, claimMinor: 0 }).at(-1)?.[1], "€0,00");
});

const [first, second] = issued.contents.debtors;
const sold: PacketGroup = { until: "2026-10-01", debtors: [first], items: [issued.contents.items[0]], overdueMinor: 8000, advanceMinor: 1500, claimMinor: 6500 };
const bought: PacketGroup = { from: "2026-10-01", debtors: [second], items: [issued.contents.items[1]], overdueMinor: 12000, advanceMinor: 0, claimMinor: 12000 };
const split = { ...issued.contents, groups: [sold, bought] };

test("PM-DEBT-004 each debtor's group has its own items and claim, the advance named as what was applied to them", () => {
  assert.deepEqual(groupRows(sold), [
    ["Задължение от 01.09.2026, падеж 15.09.2026", "€80,00"],
    ["Просрочено", "€80,00"],
    ["Аванс, приспаднат от претендираните задължения", "€15,00"],
    ["Претендирана сума", "€65,00"],
  ]);
  assert.deepEqual(totalRows(split), [
    ["Просрочено общо", "€200,00"],
    ["Аванс, приспаднат от претендираните задължения", "€15,00"],
    ["Претендирана сума", "€185,00"],
  ]);
});

test("PM-DEBT-004 a packet with one group names its advance as what was applied to the claimed items", () => {
  assert.equal(totalRows({ ...issued.contents, groups: [sold] })[1][0], "Аванс, приспаднат от претендираните задължения");
});

test("PM-DEBT-012 a request for one debtor carries debtorPartyId, and a debtor naming no one is refused", () => {
  assert.deepEqual(packetRequest("GA-1", null), { decisionId: "GA-1" });
  assert.deepEqual(packetRequest("GA-1", OWNER), { decisionId: "GA-1", debtorPartyId: OWNER });
  for (const bad of ["", "  ", "not-a-uuid"]) assert.ok("refused" in packetRequest("GA-1", bad));
  assert.equal(packetLine({ ...issued, contents: { ...issued.contents, debtorPartyId: OWNER } }),
    "08.12.2026 · решение GA-2026-03-12-4 · претендирано €185,00 · само за един длъжник");
});

test("PM-DEBT-012 debts are shown under the person liable when they accrued, apart only where there is more than one", () => {
  assert.deepEqual(debtorGroups(split), [sold, bought]);
  assert.deepEqual(debtorGroups({ ...issued.contents, groups: [sold] }), []);
  assert.deepEqual(debtorGroups(issued.contents), []); // issued before groups
  assert.equal(groupHeading(sold, 1, 2), "Длъжник 1 от 2: Надя Тодорова");
  assert.equal(periodLine(sold), "Собственост до 01.10.2026 (без този ден)");
  assert.equal(periodLine(bought), "Собственост от 01.10.2026");
  assert.equal(periodLine({ ...sold, from: "2026-01-01" }), "Собственост от 01.01.2026 до 01.10.2026 (без този ден)");
  assert.equal(periodLine({ ...bought, from: undefined }), "Собственост без записани начало и край");
});

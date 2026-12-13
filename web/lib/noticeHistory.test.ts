import assert from "node:assert/strict";
import { test } from "node:test";
import { historyOf, sendOf, type Delivery } from "./noticeHistory.ts";

const send = (id: string, channel: string, sentAt: string, recipientCount: number) => ({ id, channel, sentAt, recipientCount, recordedBy: "p-manager" });
const HISTORY: Delivery[] = [
  { notice: "NOTICE", postingId: "n1", postedOn: "2026-11-02", postedAt: "2026-11-02T08:00:00Z", postedBy: "p-manager", inForce: false, electronicSends: [] },
  { notice: "NOTICE", postingId: "n2", postedOn: "2026-11-05", postedAt: "2026-11-05T16:30:00Z", postedBy: "p-manager", inForce: true,
    electronicSends: [send("s1", "EMAIL", "2026-11-05T17:00:00Z", 12), send("s2", "SMS", "2026-11-06T07:15:00Z", 1)] },
  { notice: "PROTOCOL", postingId: "p1", postedOn: "2026-12-01", place: "таблото във входа", postedBy: "p-board", inForce: true,
    electronicSends: [send("s3", "PORTAL", "2026-12-01T10:00:00Z", 24)] },
];

test("PM-PMC-018 every notice has a delivery record — each posting act with its sends, in the API's order, a voided notice too", () => {
  const lines = historyOf(HISTORY);
  assert.deepEqual(lines.map((l) => [l.postingId, l.what, l.voided]), [
    ["n1", "Покана за събранието", true],
    ["n2", "Покана за събранието", false],
    ["p1", "Протокол на събранието", false],
  ], "every posting is a line, the voided one kept and marked");
  assert.deepEqual(lines[1].sends.map((s) => s.line), ["имейл · 05.11.2026 19:00 · до 12 получатели", "SMS · 06.11.2026 09:15 · до 1 получател"]);
  assert.deepEqual(lines[0].sends, [], "a posting with no send still has its record");
  assert.equal(historyOf([{ ...HISTORY[2], notice: "MEMO", electronicSends: [send("s9", "FAX", "2026-12-01T10:00:00Z", 2)] }])[0].what, "MEMO", "an unknown code is shown as it came");
  assert.match(historyOf([{ ...HISTORY[2], electronicSends: [send("s9", "FAX", "2026-12-01T10:00:00Z", 2)] }])[0].sends[0].line, /^FAX · /);
  assert.deepEqual(historyOf([]), [], "nothing posted: no record");
});

test("PM-SYS-007 physical posting remains a first-class, recorded action — the posting act leads each record, the sends only beside it", () => {
  const [, notice, protocol] = historyOf(HISTORY);
  assert.equal(notice.act, "обявено на 05.11.2026 18:30", "the notice's posting at its instant, in Sofia");
  assert.equal(protocol.act, "обявено на 01.12.2026 · таблото във входа", "the protocol's by its day and its place");
  assert.equal(protocol.postedBy, "p-board", "who posted it");
  assert.equal(protocol.sends[0].line, "портал · 01.12.2026 12:00 · до 24 получатели");
});

test("PM-SYS-007 a send is recorded as typed — which notice, the channel, Sofia's time, how many; the rest is the API's", () => {
  assert.deepEqual(sendOf({ notice: "PROTOCOL", channel: "EMAIL", sentAt: "2026-12-01T12:00", recipientCount: " 24 " }),
    { notice: "PROTOCOL", channel: "EMAIL", sentAt: "2026-12-01T10:00:00Z", recipientCount: 24 });
  assert.deepEqual(sendOf({ notice: "PAPER_PROTOCOL", channel: "SMS", sentAt: "2026-07-01T09:00:05", recipientCount: "0" }),
    { notice: "PAPER_PROTOCOL", channel: "SMS", sentAt: "2026-07-01T06:00:05Z", recipientCount: 0 }, "zero goes to the API, which refuses it in its words");
  const ok = { notice: "NOTICE", channel: "EMAIL", sentAt: "2026-12-01T12:00", recipientCount: "3" };
  assert.ok("refused" in sendOf({ ...ok, notice: "" }), "no notice named");
  assert.ok("refused" in sendOf({ ...ok, channel: "POSTED" }), "posting is not a channel: it is the act itself");
  assert.ok("refused" in sendOf({ ...ok, sentAt: "2026-03-29T03:30" }), "an hour Sofia's clocks skip");
  assert.ok("refused" in sendOf({ ...ok, recipientCount: "2.5" }), "not a whole number");
  assert.ok("refused" in sendOf({ ...ok, recipientCount: "" }), "no number");
});

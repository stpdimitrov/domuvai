/**
 * A чл. 410 ал. 1 т. 1 ГПК application packet, as issued (WEB-91). Pure: no import but `eur`, so it is tested on Node's
 * own runner. Every part — the decision, its tally, the act of its announcement, the debtors and the itemised claim — is
 * the API's, frozen at issue (DEBT-03b): the web computes no figure, and shows a packet exactly as it reads it back.
 */
import { eur } from "./money.ts";

/** The packet as the API keeps it (EnforcementPacketView) — only what is shown. */
export type Packet = {
  packetId: string; issuedBy?: string; issuedAt?: string; basisHash: string; lawVersion: string; engineVersion: string;
  contents: {
    rule: string; unitId: string; issuedOn: string;
    decision: { decisionId: string; text: string; takenOn: string; protocolRef?: string };
    tally?: { majorityRuleId: string; denominator: string; comparison: string; thresholdPct: string; represented: string; forParts: string; againstParts: string; abstainParts: string; merged: boolean };
    announcement: { postedOn: string; place?: string; recordedAt: string };
    debtors: { partyId: string; share: string; name?: string }[];
    items: { debtDate: string; dueOn: string; outstandingMinor: number }[];
    overdueMinor: number; advanceMinor: number; claimMinor: number;
  };
};

const DENOMINATOR: Record<string, string> = { REPRESENTED: "от представените идеални части", TOTAL: "от всички идеални части" };
const COMPARISON: Record<string, string> = { MORE_THAN: "повече от", AT_LEAST: "поне" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;
const day = (iso: string) => iso.split("-").reverse().join(".");

/** Rule: PM-DEBT-003 — one issued packet in a line: its day, the decision it is issued under and the sum claimed. */
// Rule: PM-DEBT-003
export const packetLine = (p: Packet) =>
  `${day(p.contents.issuedOn)} · решение ${p.contents.decision.decisionId} · претендирано ${eur(p.contents.claimMinor)}`;

/**
 * Rule: PM-DEBT-003 — the decision's tally as recorded: the majority it needed, on its denominator (ADR-008), and the
 * parts for, against and abstaining — exact decimals as the API sends them. A decision with no tally (taken on paper)
 * is said to have none, never given one.
 */
// Rule: PM-DEBT-003
export function tallyLines(tally: Packet["contents"]["tally"]): string[] {
  if (!tally) return ["Решението е без записано преброяване (взето по протокол на хартия)."];
  return [
    `Мнозинство: ${word(COMPARISON, tally.comparison)} ${tally.thresholdPct}% ${word(DENOMINATOR, tally.denominator)} · ${tally.majorityRuleId}`,
    `Представени: ${tally.represented}% · за ${tally.forParts}% · против ${tally.againstParts}% · въздържали се ${tally.abstainParts}%${tally.merged ? " · с гласовете при отсъствие" : ""}`,
  ];
}

/** Rule: PM-DEBT-004 — the evidence of the decision's announcement: the recorded act of posting its protocol. */
// Rule: PM-DEBT-004
export const announcementLine = (a: Packet["contents"]["announcement"]) =>
  `Протоколът е обявен на ${day(a.postedOn)}${a.place ? ` — ${a.place}` : ""} (актът записан ${a.recordedAt.slice(0, 16).replace("T", " ")} UTC)`;

/**
 * Rule: PM-DEBT-004 — the debtor's identification: each owner on the issue day, by name and title share. A name the API
 * did not serve is said by the party's id, never left blank and never taken from elsewhere.
 */
// Rule: PM-DEBT-004
export const debtorLine = (d: Packet["contents"]["debtors"][number]) => `${d.name ?? `страна ${d.partyId}`} · дял ${d.share}`;

/**
 * Rule: PM-DEBT-004 — the itemised claim: each debt open and past due on the issue day, then the overdue total, the
 * advance held against it and the sum claimed — the API's figures, none of them the web's own.
 */
// Rule: PM-DEBT-004
export const claimRows = (c: Packet["contents"]): [string, string][] => [
  ...c.items.map((i): [string, string] => [`Задължение от ${day(i.debtDate)}, падеж ${day(i.dueOn)}`, eur(i.outstandingMinor)]),
  ["Просрочено общо", eur(c.overdueMinor)],
  ["Аванс, внесен от обекта", eur(c.advanceMinor)],
  ["Претендирана сума", eur(c.claimMinor)],
];

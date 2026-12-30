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
    /** The claim by debtor, and the one debtor the packet was asked for; a packet issued before groups has neither. */
    groups?: PacketGroup[]; debtorPartyId?: string;
  };
};

/** One owner period's claim: its co-owners are jointly the debtor; `from` inclusive, `until` exclusive. */
export type PacketGroup = {
  from?: string; until?: string;
  debtors: Packet["contents"]["debtors"]; items: Packet["contents"]["items"];
  overdueMinor: number; advanceMinor: number; claimMinor: number;
};

const DENOMINATOR: Record<string, string> = { REPRESENTED: "от представените идеални части", TOTAL: "от всички идеални части" };
const COMPARISON: Record<string, string> = { MORE_THAN: "повече от", AT_LEAST: "поне" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;
const day = (iso: string) => iso.split("-").reverse().join(".");

/** Rule: PM-DEBT-003 — one issued packet in a line: its day, the decision it is issued under and the sum claimed. */
// Rule: PM-DEBT-003
export const packetLine = (p: Packet) =>
  `${day(p.contents.issuedOn)} · решение ${p.contents.decision.decisionId} · претендирано ${eur(p.contents.claimMinor)}${p.contents.debtorPartyId ? " · само за един длъжник" : ""}`;

const PARTY_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Rule: PM-DEBT-012 — the issue request's body from the form: with no `debtor` field, the unit's whole claim; with one,
 * the claim against that person alone. A `debtor` that names no one is refused, never read as the whole unit.
 */
// Rule: PM-DEBT-012
export function packetRequest(decisionId: string, debtor: unknown): { decisionId: string; debtorPartyId?: string } | { refused: string } {
  if (debtor === null) return { decisionId };
  const debtorPartyId = typeof debtor === "string" ? debtor.trim() : "";
  if (!PARTY_ID.test(debtorPartyId)) return { refused: "Длъжникът не е посочен — пакет не е поискан." };
  return { decisionId, debtorPartyId };
}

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

const itemRows = (items: Packet["contents"]["items"]): [string, string][] =>
  items.map((i) => [`Задължение от ${day(i.debtDate)}, падеж ${day(i.dueOn)}`, eur(i.outstandingMinor)]);
const sumRows = (c: { overdueMinor: number; advanceMinor: number; claimMinor: number }, overdue: string, advance: string): [string, string][] => [
  [overdue, eur(c.overdueMinor)], [advance, eur(c.advanceMinor)], ["Претендирана сума", eur(c.claimMinor)],
];
const APPLIED = "Аванс, приспаднат от претендираните задължения";

/**
 * Rule: PM-DEBT-004 — the claim's totals: the overdue total, the advance and the sum claimed, the API's figures. In a
 * packet with groups the advance is the part applied to the claimed items; one issued before groups holds the unit's whole.
 */
// Rule: PM-DEBT-004
export const totalRows = (c: Packet["contents"]) => sumRows(c, "Просрочено общо", c.groups?.length ? APPLIED : "Аванс, внесен от обекта");

/** Rule: PM-DEBT-004 — the itemised claim: each debt open and past due on the issue day, then the totals. */
// Rule: PM-DEBT-004
export const claimRows = (c: Packet["contents"]): [string, string][] => [...itemRows(c.items), ...totalRows(c)];

/**
 * Rule: PM-DEBT-012 — the claim by the person liable when each debt accrued: the packet's groups where there is more than
 * one, shown apart. With one group, or none, the packet is shown whole.
 */
// Rule: PM-DEBT-012
export const debtorGroups = (c: Packet["contents"]): PacketGroup[] => ((c.groups?.length ?? 0) > 1 ? c.groups! : []);

/** Rule: PM-DEBT-012 — a group's heading and its owner period, the end day not part of it; no bound is made up. */
// Rule: PM-DEBT-012
export const groupHeading = (g: PacketGroup, n: number, of: number) =>
  `Длъжник ${n} от ${of}: ${g.debtors.map((d) => d.name ?? `страна ${d.partyId}`).join(", ")}`;
// Rule: PM-DEBT-012
export const periodLine = (g: PacketGroup) =>
  g.from && g.until ? `Собственост от ${day(g.from)} до ${day(g.until)} (без този ден)`
  : g.from ? `Собственост от ${day(g.from)}`
  : g.until ? `Собственост до ${day(g.until)} (без този ден)`
  : "Собственост без записани начало и край";

/** Rule: PM-DEBT-004, PM-DEBT-012 — one debtor's itemised claim, the API's figures for the group. */
// Rule: PM-DEBT-004, PM-DEBT-012
export const groupRows = (g: PacketGroup): [string, string][] => [...itemRows(g.items), ...sumRows(g, "Просрочено", APPLIED)];

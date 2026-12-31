/**
 * Моят вход (WEB-111): what a resident reads about the building they hold a unit in — its assemblies, the decisions
 * that bind them, the fund and the house rules — from the reads the API already serves, as data. Pure: no import but
 * the pure helpers, so it is tested on Node's own runner. The API decides who reads what (PM-SEC-002, enforced at the
 * query layer); this only words what it gave. It computes no money and no term: the balance, the committed and the
 * available amounts, the protocol's posting day and the last day to challenge it are the API's figures as they came.
 * Nothing about another person is shown (PM-BOOK-011): no party id, no payee, no name.
 */
import { eur } from "./money.ts";
import { sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";
import { unansweredBy } from "./refusal.ts";
import { lineOf } from "./bindingDecisions.ts";
import { ANNOUNCED, protocolTitle } from "./assemblyNotices.ts";
import { openWorkLine, summaryItemLine } from "./repairAccess.ts";
import { FORM, SCOPE, AGENT_KIND } from "./proxy.ts";
import { dayOf } from "./registers.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];
type Answer = Parameters<typeof unansweredBy>[0];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Rule: PM-SEC-002 — a unit block links to its entrance's page; an id not in the API's form links nowhere. */
// Rule: PM-SEC-002
export const buildingHref = (entranceId: string | undefined): string | null =>
  entranceId && UUID.test(entranceId) ? `/my/building/${entranceId}` : null;

const STATUS: Record<string, string> = { DRAFT: "в подготовка — поканата не е обявена", NOTICED: "свикано", OPEN: "открито" };
const MODE: Record<string, string> = { IN_PERSON: "присъствено", VIDEO: "видеоконферентно", HYBRID: "смесено" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;   // a code not here is shown as it came

/** One assembly of the list as the resident reads it: when, in what state, and the link to its agenda — newest first. */
// Rule: PM-SEC-002
export function assemblyLines(list: S["AssemblySummaryView"][], entranceId: string) {
  return [...list]
    .sort((a, b) => (a.scheduledAt < b.scheduledAt ? 1 : a.scheduledAt > b.scheduledAt ? -1 : 0))
    .map((a) => ({ id: a.id, when: sofiaTime(a.scheduledAt), status: word(STATUS, a.status), href: `/my/building/${encodeURIComponent(entranceId)}/assembly/${encodeURIComponent(a.id)}` }));
}

/**
 * Rule: PM-BOOK-011 — one assembly as the resident reads it: when, where, how, in what state, when its notice was
 * posted, and its agenda in order, each item by its words. Who convened it is said by office, never by person; an
 * item's respondent (a party id) is not carried over.
 */
// Rule: PM-BOOK-011, PM-SEC-002
export function assemblyFacts(a: S["AssemblyView"]) {
  return {
    facts: [
      ["Дата и час", sofiaTime(a.scheduledAt)],
      ["Място", a.place],
      ["Начин", word(MODE, a.mode)],
      ["Състояние", word(STATUS, a.status)],
      ...(a.noticePostedAt ? [["Поканата обявена", sofiaTime(a.noticePostedAt)]] : []),
      ...(a.urgent ? [["Спешно", a.urgencyReason ?? "да"]] : []),
    ] as [string, string][],
    agenda: [...a.agenda].sort((x, y) => x.ordinal - y.ordinal).map((i) => ({ ordinal: i.ordinal, text: i.text })),
  };
}

/**
 * Rule: PM-GA-020 — the notice that the minutes were drawn up, as the API read it: the day it was posted, where, and
 * the last day to challenge the decisions, which runs from that posting — the API's day, the web adds none. A 404 is
 * a protocol not yet posted; anything else is said in the API's words.
 */
// Rule: PM-GA-020
export function protocolNotice(read: { data?: S["ProtocolPostingView"] } & Answer | null): { facts: [string, string][] } | { said: string } {
  if (read?.data) {
    return { facts: [
      ["Съобщението за протокола поставено на", day(read.data.postedOn)],
      ...(read.data.place ? [["Място", read.data.place] as [string, string]] : []),
      ["Срок за оспорване на решенията", `до ${day(read.data.annulmentCloses)}`],
    ] };
  }
  if (read?.response.status === 404) return { said: "Протоколът още не е обявен." };
  return { said: unansweredBy(read, "обявяването на протокола") };
}

/**
 * Rule: PM-ORG-012 — the full history of the GA's decisions, newest first, none left out: each with its day, its
 * words, where it was taken, whether adopted and whether in force — the API's, never the web's.
 */
// Rule: PM-ORG-012
export function decisionHistory(list: S["BindingDecision"][]) {
  return [...list]
    .sort((a, b) => (a.decidedOn < b.decidedOn ? 1 : a.decidedOn > b.decidedOn ? -1 : 0))
    .map((d) => ({ id: d.id, ...lineOf(d) }));
}

/**
 * Rule: PM-FUND-009 — the fund shown net of committed but unpaid work: the balance, what is committed, and what is
 * available, each the API's figure, apart. Rule: PM-BOOK-011 — no payee and no disbursement line: whom the fund pays
 * is not shown to residents.
 */
// Rule: PM-FUND-009, PM-BOOK-011
export const fundFacts = (f: S["FundView"]): [string, string][] => [
  ["Наличност по сметката", eur(f.balanceMinor)],
  ["Поети, неплатени разходи", eur(f.committedMinor)],
  ["Свободни средства", eur(f.availableMinor)],
];

/**
 * The house rules in force today, as the API says it: the version it names in force, with its text, or that none is.
 * Which one is in force is the API's; the web only finds the text of the number it named.
 */
// Rule: PM-SEC-002
export function rulesInForce(standing: S["HouseRulesStanding"], versions: S["HouseRulesVersion"][]): { since: string; text: string } | { said: string } {
  if (standing.missing || !standing.version) return { said: "Етажната собственост няма правилник за вътрешния ред в сила." };
  const v = versions.find((x) => x.number === standing.version!.number);
  return v ? { since: `Редакция ${v.number}, в сила от ${day(v.inForceFrom)}`, text: v.text } : { said: "Текстът на правилника не е наличен." };
}

/**
 * Rule: PM-ORG-012 — the decisions bind owners and users, so they read the plan in force and the works still open from the
 * narrow summary the API keeps for them: its version, its items in the order given, each open work. Nothing added.
 */
// Rule: PM-ORG-012
export function planSummary(s: S["PlanSummary"]) {
  return {
    plan: s.plan ? { title: `Редакция ${s.plan.version}, ${s.plan.fromYear}–${s.plan.toYear} г., приета на ${dayOf(s.plan.adoptedOn)}`, items: s.plan.items.map(summaryItemLine) } : null,
    open: s.openWorks.map(openWorkLine),
  };
}

/**
 * Rule: PM-GA-004, PM-GA-006, PM-GA-020 — what is posted at the entrance, as the API keeps it: each invitation with its
 * date, place and agenda, each protocol's notice with the decisions it announced. The web computes no day.
 */
// Rule: PM-GA-004, PM-GA-006, PM-GA-020
export function postedLines(n: S["PostedNoticesView"]) {
  return {
    invitations: n.invitations.map((i) => ({ key: i.assemblyId, when: `Обявена на ${sofiaTime(i.postedAt)} · събрание на ${sofiaTime(i.scheduledAt)}, ${i.place}`, agenda: i.agenda })),
    protocols: n.protocols.map((p) => ({
      key: p.assemblyId ?? p.paperDecisionId ?? p.postedOn,
      title: `${protocolTitle(p)} · обявен на ${day(p.postedOn)}${p.place ? `, ${p.place}` : ""}`,
      decisions: p.decisions.map((d) => `Точка ${d.ordinal}: ${d.text} — ${ANNOUNCED[d.status]} (${day(d.takenOn)})${d.statedTerm ? `, посочен срок ${day(d.statedTerm)}` : ""}${d.mergedAfterPosting ? ", резултатът е определен след обявяването" : ""}`),
    })),
  };
}

/**
 * Rule: PM-GA-012 — the quorum as the API weighs it: the share present and the threshold in force on its day, whether it
 * is met and why it cannot be weighed. The web adds up and compares nothing, and carries no percentage of its own.
 * Each sitting the API has recorded is said with what it recorded then, apart from the meter, which is weighed now.
 * Rule: PM-BOOK-011 — who holds a large share is not carried over.
 */
// Rule: PM-GA-012, PM-BOOK-011
export function quorumFacts(q: S["QuorumView"]): { facts: [string, string][]; cannotWeigh: string[]; recorded: { key: string; text: string; note: string }[] } {
  return {
    facts: [
      ["Заседание", q.sittings.some((s) => s.sessionNo === q.sessionNo) ? `№ ${q.sessionNo}` : `№ ${q.sessionNo}, може да започне от ${sofiaTime(q.opensFrom)}`],
      ["Представени идеални части", `${q.representedPct}%`],
      ["Праг", `${q.thresholdPct}% (${q.thresholdSource}${q.thresholdVerified ? "" : "; числото чака потвърждение от юрист"})`],
      ["Кворум", q.met ? "има кворум" : "няма кворум"],
      ["Претеглено към", day(q.weighedOn)],
      ...(q.derivedParts ? [["Внимание", "Част от тежестта стои на идеални части, изведени от площта."] as [string, string]] : []),
    ],
    cannotWeigh: q.cannotWeigh,
    recorded: q.sittings.map((s) => ({
      key: s.id,
      text: `Заседание № ${s.sessionNo}: ${s.quorumMet ? `открито${s.openedAt ? ` на ${sofiaTime(s.openedAt)}` : ""}` : "без кворум"}`,
      note: `${s.representedPct}% при праг ${s.thresholdPct}% · претеглено на ${sofiaTime(s.weighedAt)}`,
    })),
  };
}

/**
 * Rule: PM-GA-009, PM-GA-012 — the register of those present, one line each: how they attend, how many they stand for and
 * whether the API counts them. Rule: PM-BOOK-011 — no person: no id, no name, though the API may send one.
 */
// Rule: PM-GA-009, PM-GA-012, PM-BOOK-011
export const attendanceLines = (lines: S["AttendanceView"][]) =>
  lines.map((l, i) => ({
    key: l.id,
    text: `${i + 1}. ${l.channel === "VIDEO" ? `видео${l.identityVerified ? ", самоличността е проверена" : ", самоличността не е проверена"}` : word({ IN_PERSON: "лично" }, l.channel)}`,
    note: `заседание № ${l.sessionNo} · представени собственици: ${l.represents.length} · ${l.counted ? "брои се" : "не се брои"}`,
  }));

/**
 * Rule: PM-GA-009 — each proxy registered: who the agent is to the principal, what it covers and in what form. Rule:
 * PM-BOOK-011 — no principal, agent or lawyer's number. The API marks none as the reader's own, so neither does the web.
 */
// Rule: PM-GA-009, PM-BOOK-011
export const proxyLines = (proxies: S["ProxyView"][]) =>
  proxies.map((p, i) => ({
    key: p.id,
    text: `${i + 1}. пълномощник: ${word(AGENT_KIND, p.agentKind)} · за ${p.scope === "LISTED_ITEMS" ? `${SCOPE.LISTED_ITEMS} ${p.items.join(", ")}` : word(SCOPE, p.scope)}`,
    note: `${word(FORM, p.form)} · вписано на ${sofiaTime(p.registeredAt)}`,
  }));

/**
 * Rule: PM-SEC-002 — the entrance's units, by designation: what each is, never who holds or uses it. The ideal parts
 * are the API's exact decimal string (ADR-006); a set derived from the area is said so (PM-ORG-003).
 */
// Rule: PM-SEC-002, PM-SEC-001, PM-ORG-003
export const unitLines = (units: S["UnitView"][]) =>
  [...units]
    .sort((a, b) => a.designation.localeCompare(b.designation, "bg", { numeric: true }))
    .map((u) => ({
      key: u.id,
      name: u.designation,
      detail: [
        u.unitType,
        u.areaM2 === undefined || u.areaM2 === null ? null : `${u.areaM2} кв. м`,
        `${u.idealParts}% идеални части${u.idealPartsSource === "DERIVED" ? " (изведени от площта)" : ""}`,
        u.businessUse ? "стопанска дейност" : null,
        u.separateEntrance ? "самостоятелен вход" : null,
      ].filter(Boolean).join(" · "),
    }));

/** Rule: PM-SEC-002 — a read the API refused is said in its words, with nothing of what it would have shown. */
// Rule: PM-SEC-002
export const notShown = (read: Answer | null, what: string): string => unansweredBy(read, what);

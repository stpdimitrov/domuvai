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

/** Rule: PM-SEC-002 — a read the API refused is said in its words, with nothing of what it would have shown. */
// Rule: PM-SEC-002
export const notShown = (read: Answer | null, what: string): string => unansweredBy(read, what);

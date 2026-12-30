/**
 * Фонд и документи (WEB-160): the fund's accounts, the common parts' income, the handover statements, the documents and
 * the common parts, as a resident reads them. Pure: no import but the pure helpers, so it is tested on Node's own runner.
 * The API decides who reads what; this only words what it gave and computes nothing. No party id is carried over
 * (PM-BOOK-011): not an account holder's, a signer's, who recorded an act or entered a part, or a document's author.
 */
import { HOLDER, PURPOSE, byPurpose, type Account } from "./fundAccount.ts";
import { sideLines, signingLine } from "./handoverSigning.ts";
import { historyRows, NATURE } from "./commonParts.ts";
import { eur } from "./money.ts";
import { sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];

const KIND: Record<string, string> = {
  PROTOCOL: "Протокол", NOTICE: "Покана", POSTING_ACT: "Акт за обявяване", CONSTATIVE_PROTOCOL: "Констативен протокол",
  FILING: "Подадено заявление", CERTIFICATE: "Удостоверение", DEFECT_PHOTO: "Снимка на дефект", ASSOCIATION_AGREEMENT: "Споразумение за сдружение",
};

/** Rule: PM-FUND-004 — each purpose apart, the fund's first: IBAN, holder and in whose name. A purpose with no account is left out. */
// Rule: PM-FUND-004
export const accountLines = (accounts: Account[]) =>
  byPurpose(accounts).flatMap(({ purpose, accounts: held }) => held.map((a) => ({
    key: a.id, what: PURPOSE[purpose] ?? purpose, iban: a.iban, holder: `${a.holderName} · на името на ${HOLDER[a.holderKind] ?? a.holderKind}`,
  })));

/** One statement in the list: the day handed over and the closing figure, as issued, with the link that opens it. */
// Rule: PM-FUND-010
export const statementLines = (list: S["HandoverStatementView"][], href: string) =>
  list.map((h) => ({
    id: h.id, href: `${href}?statement=${encodeURIComponent(h.id)}`,
    text: `Предаване на ${day(h.statement.handoverOn)} · крайно по книгата ${eur(h.statement.closingMinor)} · банка ${eur(h.statement.bankBalanceMinor)}`,
  }));

/** One statement opened: its figures, account and hash as the API served them. Neither side's party and not the basis that names them. */
// Rule: PM-FUND-010
export function statementFacts({ statement: s, basisHash, lawVersion, engineVersion }: S["HandoverStatementView"]): [string, string][] {
  return [
    ["Издаден", day(s.issuedOn)], ["Предаване на", day(s.handoverOn)], ["Сметка на фонда", `${s.iban} · ${s.holderName}`],
    ["Начално салдо", eur(s.openingMinor)], ["Постъпления", eur(s.receivedMinor)], ["Изплатени", eur(s.paidOutMinor)], ["Крайно салдо", eur(s.closingMinor)],
    ["По банка", eur(s.bankBalanceMinor)], ["Разлика", `${eur(s.differenceMinor)} · ${s.reconciled ? "съвпада с банката" : "разлика с банката"}`],
    ["Поети, неплатени", eur(s.committedMinor)], ["Разполагаемо след тях", eur(s.availableMinor)],
    ["Версии", `закон ${lawVersion} · двигател ${engineVersion}`], ["Хеш на основата", basisHash],
  ];
}

/** Both sides' signing as the API records it, without the signers' ids. */
// Rule: PM-FUND-010
export const signingFacts = (s: S["HandoverSigning"]) => {
  const bare = { ...s, signatures: s.signatures.map(({ signerPartyId: _, ...rest }) => rest) };
  return { summary: signingLine(bare), sides: sideLines(bare) };
};

// Rule: PM-FUND-010
export const paperActLine = (a: S["HandoverPaperActView"]) =>
  `Подписан на ${day(a.signedOn)} · документ ${a.evidenceRef} · записан на ${day(a.recordedOn)} · хеш ${a.signedHash}`;

/** Rule: PM-DOC-001 — kind, version, what it belongs to, when stored and its content hash; the author's id is not shown. */
// Rule: PM-DOC-001
export const documentLines = (list: S["StoredDocument"][]) =>
  [...list].reverse().map((d) => ({
    key: d.id, title: `${KIND[d.kind] ?? d.kind} · версия ${d.versionNo}`,
    detail: `запазен на ${sofiaTime(d.storedAt)} · към ${d.entityRef}`, hash: d.contentHash,
  }));

/** Rule: PM-ORG-008 — the parts by nature or by agreement, each with its cost centre. */
// Rule: PM-ORG-008
export const partLines = (parts: S["CommonPart"][]) =>
  parts.map((p) => ({ key: p.partId, name: p.name, detail: `обща ${NATURE[p.nature] ?? p.nature} · разходен център: ${p.costCentre ?? "не е посочен"}` }));

/** The history newest first, without who entered each. */
// Rule: PM-ORG-008
export const partHistoryLines = (entries: S["CommonPartEntry"][]) =>
  historyRows(entries).map((h) => ({ key: h.id, text: `${h.at} — ${h.did}: ${h.name}, обща ${h.nature}${h.costCentre ? `, разходен център ${h.costCentre}` : ""}` }));

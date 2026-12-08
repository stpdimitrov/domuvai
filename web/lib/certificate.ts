/**
 * A certificate of a unit's outstanding obligations, as issued (WEB-90). Pure: no import but `eur`, so it is tested on
 * Node's own runner. Every figure, the day and the signatory are the API's, frozen at issue (DEBT-07): the web computes
 * none, and shows a certificate exactly as it reads it back — never the unit's arrears of today.
 */
import { eur } from "./money.ts";

/** A certificate as the API keeps it (ObligationCertificateView): the figure frozen at issue, its day and its signatory. */
export type Certificate = {
  certificateId: string; unitId: string; issuedOn: string; issuedAt?: string; issuedBy?: string;
  totalMinor: number; advanceMinor: number; netMinor: number;
  basisHash: string; lawVersion: string; engineVersion: string;
};
/** A standing mandate as the API lists it on the certificate's day — only what names a signatory. */
export type Office = { partyId?: string; partyName?: string; role: string; chair: boolean };

const OFFICE: Record<string, string> = { BM: "управител", MB: "член на управителния съвет" };
const day = (iso: string) => iso.split("-").reverse().join(".");

/**
 * Rule: PM-DEBT-007 — the certificate is signed: by the party the API names as its issuer. Its name and office are read
 * from the entrance's mandates on the day it was issued — the manager's, or the board's (its chair said as one); a party
 * no mandate names is said by its id, never left blank and never given a name from elsewhere.
 */
// Rule: PM-DEBT-007
export function signatory(issuedBy: string | undefined, offices: Office[] | undefined): string {
  if (!issuedBy) return "подписалият не е посочен";
  const held = (offices ?? []).filter((o) => o.partyId === issuedBy && o.role in OFFICE);
  const office = held.find((o) => o.role === "BM") ?? held.find((o) => o.chair) ?? held[0];
  if (!office) return `страна ${issuedBy}`;
  const title = office.role === "MB" && office.chair ? "председател на управителния съвет" : OFFICE[office.role];
  return `${office.partyName ?? `страна ${issuedBy}`} (${title})`;
}

/**
 * Rule: PM-DEBT-007 — the figures as issued: what was unpaid, the advance held against it, and what was owed after it,
 * on the certificate's day — the API's three, frozen at issue, none of them the web's own.
 */
// Rule: PM-DEBT-007
export const figures = (c: Certificate): [string, string][] => [
  ["Неплатени задължения", eur(c.totalMinor)],
  ["Аванс, внесен от обекта", eur(c.advanceMinor)],
  ["Дължимо към датата на удостоверението", eur(c.netMinor)],
];

/** Rule: PM-DEBT-007 — one issued certificate in a line: its day, what was owed after the advance, and who signed it. */
// Rule: PM-DEBT-007
export const certificateLine = (c: Certificate, signer: string) =>
  `${day(c.issuedOn)} · дължимо ${eur(c.netMinor)} · подписано от ${signer}`;

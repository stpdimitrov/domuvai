/**
 * The resident's two screens as data (WEB-58): Начало's blocks from `GET /api/registry/me/units`, and Моята сметка's
 * lines from `GET /api/money/units/{unitId}/statement`. Pure: no import beyond the pure helpers, so it is tested on
 * Node's own runner. The api decides who sees what; this only words what it gave. It computes no money.
 */
import { COMPONENT, KEY, type StatementLine } from "./statement.ts";
import { eur } from "./money.ts";
import { ownerBlocks, type OwnerPeriod, type PeriodBlock } from "./arrearsByOwner.ts";
import { figures, signatory, type Certificate } from "./certificate.ts";
import { remissionText, type RemissionLine } from "./remission.ts";
import { declarationHref } from "./myDeclaration.ts";
import { buildingHref } from "./myBuilding.ts";
import { occupantOnly } from "./occupant.ts";

export type MyUnitRow = { unitId: string; entranceId?: string; entranceLabel: string; designation: string; unitType: string; titleRole: string; share?: string | null };
export type Block = { unitId: string; where: string; roleLabel: string; share: string | null; statementHref: string | null; declarationHref: string | null; buildingHref: string | null };

const gcd = (a: bigint, b: bigint): bigint => (b === BigInt(0) ? a : gcd(b, a % b));

/** An exact decimal ("0.5", "0.3333") as a fraction ("1/2") by integer arithmetic; "1" is whole, so it is not shown. */
// Rule: PM-ORG-005
export function shareOf(decimal: string): string | null {
  const m = /^(\d+)(?:\.(\d+))?$/.exec(decimal.trim());
  if (!m) return decimal || null;
  const frac = m[2] ?? "";
  const den = BigInt("1" + "0".repeat(frac.length));
  const num = BigInt(m[1] + frac);
  if (num === den) return null;
  const g = gcd(num, den);
  return `${num / g}/${den / g}`;
}

/**
 * Rule: PM-SEC-002 — Начало lists exactly the rows the api returned. An OWN row links to Моята сметка, and so does an
 * OCC row unless an OWN row of the same unit already does (the api lets either read the unit's charges); a USR row is
 * labelled "ползвател" and links no statement. A title the web does not know is shown by its code and links no
 * statement. Rule: PM-BOOK-003 — an OWN or a USR block links to its declaration. Every block but an occupant's links to
 * its entrance's page (WEB-111, WEB-172): what the API lets this person read there is the API's to say.
 */
// Rule: PM-SEC-002, PM-SEC-001, PM-BOOK-003
export function blocks(rows: MyUnitRow[]): Block[] {
  return rows.map((r) => {
    const owned = rows.some((o) => o.unitId === r.unitId && o.titleRole === "OWN");
    return {
      unitId: r.unitId,
      where: `${r.entranceLabel} · ${r.designation} · ${r.unitType}`,
      roleLabel: r.titleRole === "OWN" ? "собственик" : r.titleRole === "USR" ? "ползвател" : r.titleRole === "OCC" ? "обитател" : r.titleRole,
      share: r.share ? shareOf(r.share) : null,   // an occupant holds no share
      statementHref: r.titleRole === "OWN" || (r.titleRole === "OCC" && !owned) ? `/my/statement/${encodeURIComponent(r.unitId)}` : null,
      declarationHref: declarationHref(r.titleRole, r.unitId),
      buildingHref: r.titleRole === "OCC" ? null : buildingHref(r.entranceId),
    };
  });
}

/** The entrances this person only occupies, once each: Начало shows their posted notices, as there is no page to link. */
// Rule: PM-SEC-002
export function occupiedEntrances(rows: MyUnitRow[]): { entranceId: string; label: string }[] {
  const only = rows.filter((r) => r.entranceId && occupantOnly(rows, { entranceId: r.entranceId }));
  return [...new Map(only.map((r) => [r.entranceId!, { entranceId: r.entranceId!, label: r.entranceLabel }])).values()];
}

/** What an OWN block says it owes: the api's ledger balance as euros, shown as it is — no arithmetic. */
// Rule: PM-FEE-016
export const owes = (balanceMinor: number): string => (balanceMinor > 0 ? `Дължите ${eur(balanceMinor)}` : balanceMinor < 0 ? `Имате преплатено ${eur(-balanceMinor)}` : "Нямате дължими суми");

/**
 * Rule: PM-FEE-018 — one line worded in Bulgarian. `how` is the api's `derivationBg` as it came (already formatted from
 * minor units, so the web computes nothing); when the api sent none, it is the stream's key and the count used. The
 * api's English `derivation` is never shown. Rule: PM-FEE-016 — `amount` is the line's minor units through `eur`.
 */
// Rule: PM-FEE-018, PM-FEE-016
export function lineText(l: StatementLine): { what: string; how: string; amount: string } {
  const what = l.allocationKey === "METERED" && l.item ? `${COMPONENT[l.component] ?? l.component} · ${l.item}` : COMPONENT[l.component] ?? l.component;
  const how = l.derivationBg?.trim() ? l.derivationBg : `${KEY[l.allocationKey] ?? l.allocationKey} · ${l.quantity}`;
  return { what, how, amount: eur(l.amountMinor) };
}

/** Rule: PM-FEE-018 — nothing charged is a statement, not an error. */
export const emptyStatement = "Няма начислени суми";

/**
 * Rule: PM-SEC-002 — a refused statement says only that it is not available: no figure, no other unit, and none of
 * the api's words (they may name a rule or an entrance). The web never tries another unit.
 */
// Rule: PM-SEC-002
export const refusedStatement = (status: number | null): string =>
  status === null ? "Бекендът не отговори. Опитайте отново по-късно." : status === 401 ? "Входът ви не беше приет. Излезте и влезте отново." : "Сметката още не е налична";

/** Rule: PM-DEBT-010 — the heading of the unit's remissions, apart from its charges, and its words when there is none. */
export const REMISSIONS = "Опростено по решение на общото събрание";
export const noRemissions = "Няма опростени суми";

/**
 * Rule: PM-FEE-018 — the resident traces what is owed: each remission the api listed, in its order, with its day, its
 * amount and the decision it cites (WEB-83's words, `remissionText`). Rule: PM-DEBT-010 — said as „опростено“, never as
 * a payment; the web adds none of them up: the balance above is the api's, from the ledger.
 */
// Rule: PM-FEE-018, PM-DEBT-010
export const remissionLines = (remissions: RemissionLine[]): string[] => remissions.map((r) => remissionText(r, eur));

/**
 * Rule: PM-DEBT-012 — the unit's arrears per owner period, as the API serves them, the pre-transfer and post-transfer
 * balances apart. The API names no one here, only ids, so an owner is said as one, with their share and no id.
 */
// Rule: PM-DEBT-012, PM-BOOK-011
export function myArrears(periods: OwnerPeriod[], on: string): PeriodBlock[] {
  const unnamed = Object.fromEntries(periods.flatMap((p) => p.owners.map((o) => [o.partyId, "собственик"])));
  return ownerBlocks(periods, unnamed, on);
}

/**
 * Rule: PM-DEBT-007 — each issued certificate of the unit, the latest first as listed: its day, its three figures as
 * frozen at issue and who signed it — the API serves only the issuer's id, so it is said as the issuer, with no id.
 */
// Rule: PM-DEBT-007
export const myCertificates = (issued: Certificate[]) =>
  issued.map((c) => ({ id: c.certificateId, on: c.issuedOn.split("-").reverse().join("."), figures: figures(c), signed: c.issuedBy ? "издателя" : signatory(undefined, undefined) }));

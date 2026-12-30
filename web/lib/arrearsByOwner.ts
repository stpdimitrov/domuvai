/**
 * A unit's arrears per owner period (WEB-103), laid out as the API serves them from `GET …/units/{unitId}/arrears-by-owner`.
 * Pure: no import but `eur`, so it is tested on Node's own runner. Which periods there are, who owned the unit in each and
 * what was charged, settled and is still owed are the API's (Rule: PM-DEBT-012): the web splits, sums and moves nothing.
 */
import { eur } from "./money.ts";

export type OwnerOfRecord = { partyId: string; share: string };
export type OwnerPeriod = {
  from?: string; until?: string; owners: OwnerOfRecord[];
  chargedMinor: number; settledMinor: number; outstandingMinor: number;
};

/** One block of the section: its heading, its days, its owners and its three figures, worded as the console prints them. */
export type PeriodBlock = { heading: string; span: string; owners: string; figures: string };

/**
 * The note under the section, worded for the default convention (Rule: PM-ORG-011, BY_DUE_DAY): a debt stays with whoever
 * owned the unit on its due day, or at its month's end if that is earlier, and never passes to a new owner.
 */
export const STAYS = "Задължението е на лицата, които са били собственици на падежа му, но не по-късно от края на месеца, за който е начислено — не преминава автоматично към новия собственик.";

const day = (iso: string) => iso.split("-").reverse().join(".");

/** The day before an ISO date — `until` is the first day of the next period, so the last day of this one is the day before. */
const dayBefore = (iso: string) => {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d - 1)).toISOString().slice(0, 10);
};

/** An owner's share as the console writes a decimal — a comma, the digits as they came ("0.5" is "0,5"), never through a float. */
const share = (s: string) => s.replace(".", ",");

/**
 * Rule: PM-DEBT-012 — the API's periods as blocks, oldest first, the pre-transfer and post-transfer ones apart: each one
 * headed by the transfer that bounds it, with its own days, owners (by name where `names` has one, else the id) and its own
 * charged, settled and outstanding. A unit with no transfer on record is one block, said as such.
 */
// Rule: PM-DEBT-012
export function ownerBlocks(periods: OwnerPeriod[], names: Record<string, string>, on: string): PeriodBlock[] {
  return periods.map((p, i) => ({
    heading: periods.length === 1 ? "Без вписано прехвърляне"
      : i === 0 ? `Преди прехвърлянето на ${day(p.until ?? "")}`
      : `След прехвърлянето на ${day(p.from ?? "")}`,
    span: `${p.from ? `от ${day(p.from)}` : "от началото"} до ${p.until ? day(dayBefore(p.until)) : day(on)}`,
    owners: p.owners.length === 0 ? "без вписан собственик"
      : p.owners.map((o) => `${Object.hasOwn(names, o.partyId) ? names[o.partyId] : o.partyId} · дял ${share(o.share)}`).join("; "),
    figures: `начислено ${eur(p.chargedMinor)} · погасено ${eur(p.settledMinor)} · остава ${eur(p.outstandingMinor)}`,
  }));
}

/** The days to read the owners' names on: each period's first day, and `on` for the one before the first transfer. */
export const nameDays = (periods: OwnerPeriod[], on: string): string[] =>
  [...new Set(periods.map((p) => p.from ?? (p.until ? dayBefore(p.until) : on)))];

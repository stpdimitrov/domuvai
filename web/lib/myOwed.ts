/**
 * What a resident owes on their own unit and why (WEB-169): ageing, open debts, default interest and one certificate,
 * worded as the API gives them. Pure: tested on Node's own runner. It computes no amount, no due day and no band.
 */
import { chargeLines, type UnitInterest } from "./defaultInterest.ts";
import { eur } from "./money.ts";
import { figures, signatory, type Certificate } from "./certificate.ts";
import { unanswered, refused } from "./refusal.ts";
import { ageing, day, oldest, type Bucket } from "./statement.ts";

export type Arrears = {
  asOf: string; totalMinor: number; advanceMinor: number; netMinor: number; remittedMinor: number;
  buckets: Bucket[]; oldestDebt?: { dueOn: string; overdueDays: number };
};
/** `dueOn` is absent while the decision that set the charge is not announced (PM-DEBT-002). */
export type Debt = { debtDate: string; dueOn?: string; outstandingMinor: number };

/** Rule: PM-DEBT-008 — the order a payment is applied in, said beside the debts it applies to. */
export const OLDEST_FIRST = "Плащане, за което платецът не е посочил друго, погасява първо най-старото задължение.";

/**
 * Rule: PM-DEBT-001 — the arrears as of the day the API answered for: the three figures (and what was remitted, apart,
 * never as paid), each ageing band in the API's order, and the oldest debt's due day as the API derived it.
 */
// Rule: PM-DEBT-001, PM-DEBT-010, PM-FEE-016
export const owedView = (a: Arrears) => ({
  heading: `Към ${day(a.asOf)}`,
  totals: `Дължимо ${eur(a.totalMinor)} · аванс ${eur(a.advanceMinor)} · нетно ${eur(a.netMinor)}`
    + (a.remittedMinor > 0 ? ` · опростено по решение на ОС ${eur(a.remittedMinor)}` : ""),
  bands: ageing(a.buckets).map((b) => `${b.label}: ${eur(b.amountMinor)}`),
  oldest: oldest(a.oldestDebt),
});

/** Rule: PM-DEBT-008 — the open debts in the API's order (oldest first), each with its day, due day and what is left. */
// Rule: PM-DEBT-008, PM-SYS-004
export const debtLines = (debts: Debt[]): string[] => debts.map((d) =>
  `Задължение от ${day(d.debtDate)} · ${d.dueOn ? `падеж ${day(d.dueOn)}` : "без падеж — решението не е обявено"} · остава ${eur(d.outstandingMinor)}`);

/**
 * Rule: PM-DEBT-006 — the interest as the API computed it, or its refusal in its own words (the 409 while the law holds
 * no rate included): a refusal carries no figure, so no zero ever stands for a missing rate.
 */
// Rule: PM-DEBT-006
export function myInterest(answer: { data?: UnitInterest; error?: unknown; response: { status: number } } | null):
  { said: string } | { total: string; charges: { key: string; lines: string[] }[] } {
  if (!answer?.data) return { said: unanswered(answer ? refused(answer) : null, "лихвата за забава") };
  return {
    total: `Лихва към ${day(answer.data.on)}: ${eur(answer.data.totalMinor)} · изчислена, не е начислена`,
    charges: answer.data.charges.map((c) => ({ key: c.debtDate + c.dueOn, lines: chargeLines(c) })),
  };
}

/** Rule: PM-DEBT-007 — one certificate as read back: the figures frozen at issue and what they were computed under. */
// Rule: PM-DEBT-007
export const certificateDetail = (c: Certificate) => ({
  heading: `Удостоверение от ${day(c.issuedOn)}`,
  figures: figures(c),
  signed: `Подписано от: ${c.issuedBy ? "издателя" : signatory(undefined, undefined)}`,
  trace: `закон ${c.lawVersion} · двигател ${c.engineVersion} · хеш на основата ${c.basisHash}`,
});

export const certificateHref = (unitId: string, certificateId: string) =>
  `/my/statement/${encodeURIComponent(unitId)}?certificate=${encodeURIComponent(certificateId)}`;

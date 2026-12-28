/**
 * The firm's own invoices to the condominium (WEB-142). Pure: imports only `money` and `refusal`, so it is tested on
 * Node's own runner. The series, its numbers, who may keep it and which entrance the firm manages are the API's: the web
 * sends the form as typed and shows the answer in its words. Amounts are integer minor units, never floats.
 */
import { eur, minorOf } from "./money.ts";
import { undoneBy } from "./refusal.ts";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const MONTH = /^\d{4}-(0[1-9]|1[0-2])$/;
const shown = (iso: string) => iso.split("-").reverse().join(".");

export const BILLED_TO = { CONDOMINIUM: "Етажната собственост", ASSOCIATION: "Сдружението на собствениците" } as const;
type BilledTo = keyof typeof BILLED_TO;

/** The request's `IssueFirmInvoiceRequest`, as typed. */
export type NewInvoice = { entranceId: string; billedTo: BilledTo; period: string; description: string; amountMinor: number };

/** Rule: PM-PMC-009 — an invoice as typed: the amount in euro becomes integer minor units (PM-FEE-016). */
// Rule: PM-PMC-009
export function invoiceOf(t: Record<string, string>): NewInvoice | { refused: string } {
  const at = (name: string) => (t[name] ?? "").trim();
  const [entranceId, billedTo, period, description, amount] = ["entrance", "billedTo", "period", "description", "amount"].map(at);
  if (!UUID.test(entranceId)) return { refused: "Изберете вход." };
  if (!Object.hasOwn(BILLED_TO, billedTo)) return { refused: "Изберете на кого е фактурата." };
  if (!MONTH.test(period)) return { refused: "Периодът е месец във вида ГГГГ-ММ, например 2026-12." };
  if (!description) return { refused: "Посочете за какво е фактурата." };
  const amountMinor = minorOf(amount);
  if (amountMinor == null) return { refused: `„${amount}“ не е сума в евро — например 120 или 120,50.` };
  return { entranceId, billedTo: billedTo as BilledTo, period, description, amountMinor };
}

type Invoice = Omit<NewInvoice, "description"> & {
  invoiceId: string; number: number; issuedOn: string; description?: string; descriptionWithheld?: boolean;
};
export const WITHHELD = "Описанието не е достъпно: ключът на входа вече го няма.";

/** Rule: PM-PMC-009 — the firm's series as the API returns it, in its order; `names` are the entrances' own labels. */
// Rule: PM-PMC-009
export const invoiceRows = (series: Invoice[], names: Record<string, string>) =>
  series.map((i) => ({
    id: i.invoiceId,
    number: i.number,
    entrance: names[i.entranceId] ?? i.entranceId,
    billedTo: BILLED_TO[i.billedTo] ?? i.billedTo,
    period: i.period,
    description: i.descriptionWithheld ? WITHHELD : i.description,
    amount: eur(i.amountMinor),
    issuedOn: shown(i.issuedOn),
  }));

/** The firms that manage an entrance today, each once: the ids come from the mandates, never from a person. */
export const firmsOf = (contracts: { partyId?: string | null }[]): string[] =>
  [...new Set(contracts.flatMap((c) => (c.partyId ? [c.partyId] : [])))];

export const issueRefused = (answer: { error?: unknown; response: { status: number } }): string => undoneBy(answer, "издадете фактура");

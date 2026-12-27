/**
 * The controller's reports of a cashbox audit (WEB-145, Rule: PM-GOV-007), as the compliance module serves them. Who may
 * file and read, and whether a report is complete, are the API's: the form is sent as typed, so a refusal is in the API's
 * words. Pure, so it is tested on Node's own runner.
 */
import type { components } from "./api/schema.d.ts";
import { dayOf } from "./registers.ts";
import { sofiaTime } from "./sofia.ts";

type Report = components["schemas"]["CashboxReport"];
type Filing = components["schemas"]["FileCashboxReport"];

/**
 * Rule: PM-GOV-007 — the report as typed: the audit's day, the period, the findings and the stored document. What is
 * empty is not sent, so the API names what is missing.
 */
// Rule: PM-GOV-007
export function filingOf(input: Record<string, string>): Filing {
  const sent = (name: string) => (input[name] ?? "").trim() || undefined;
  return { auditedOn: sent("auditedOn"), periodFrom: sent("periodFrom"), periodTo: sent("periodTo"), findings: sent("findings"), documentId: sent("document") };
}

/** Rule: PM-GOV-007 — the reports in the API's order, each with its evidence and the basis and versions it was filed with. */
// Rule: PM-GOV-007
export const reportRows = (list: Report[]) =>
  list.map((r) => ({
    id: r.id,
    audited: dayOf(r.auditedOn),
    period: `${dayOf(r.periodFrom)} – ${dayOf(r.periodTo)}`,
    findings: r.findings,
    document: r.documentId,
    filed: `${sofiaTime(r.filedAt)} от ${r.filedBy}`,
    basis: r.basis,
    stamps: `основание ${r.basisHash} · закон ${r.lawVersion} · изчислител ${r.engineVersion}`,
  }));

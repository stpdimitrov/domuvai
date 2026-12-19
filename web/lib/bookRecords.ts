/**
 * The records the console keeps for good (WEB-108): a paper decision corrected by one that supersedes it, who read a
 * paper decision's custodian, a basis whose decision was corrected, and the book disclosed to the Ministry of Interior.
 * Pure: no import but types and `paperDecision`'s, so it is tested on Node's own runner. Nothing here is edited or
 * deleted: a correction is a new record with a reason, and who may make one is the API's.
 */
import type { components } from "./api/schema.d.ts";
import { recordOf, type PaperDecisionInput } from "./paperDecision.ts";

type Disclosure = components["schemas"]["BookDisclosureView"];
type DisclosureBody = components["schemas"]["DisclosureRequest"];
type Read = components["schemas"]["PaperDecisionReadView"];

const day = (iso: string) => iso.slice(0, 10).split("-").reverse().join(".");

/**
 * Rule: PM-SEC-004 — a mis-recorded decision is corrected by a new record that supersedes it, never edited: the body
 * the API takes is the record as it should have read, and the reason, which is required. Rule: PM-FEE-012 — the
 * decision a tariff cites stays traceable: the corrected one is kept, and says by which it was superseded.
 */
// Rule: PM-SEC-004, PM-FEE-012
export function correctionOf(reason: string, typed: PaperDecisionInput): { body: { reason: string; decision: Partial<PaperDecisionInput> } } | { refused: string } {
  if (!reason.trim()) return { refused: "Посочете защо решението се поправя — поправката се вписва с причина и не се изтрива." };
  return { body: { reason: reason.trim(), decision: recordOf(typed) } };
}

/** Rule: PM-SEC-004 — a decision's place in its chain of corrections, as the API keeps it; none for one never corrected. */
// Rule: PM-SEC-004
export function correctionLine(d: { supersededBy?: string; supersedes?: string; correctionReason?: string }): string | null {
  if (d.supersededBy) return `Заменено с поправка ${d.supersededBy.slice(0, 8)} — не се посочва вече.`;
  if (d.supersedes) return `Поправка на ${d.supersedes.slice(0, 8)} · причина: ${d.correctionReason ?? "—"}`;
  return null;
}

/** Rule: PM-FEE-012 — a tariff version or charge run whose decision was corrected says so, naming the record that superseded it. */
// Rule: PM-FEE-012
export const supersededBasis = (v: { basisSupersededBy?: string }): string | null =>
  v.basisSupersededBy ? `Решението, на което се основава, е поправено — заменено с ${v.basisSupersededBy.slice(0, 8)}. Сумите остават, както са начислени.` : null;

/** Rule: PM-FEE-012 — the charge run issued for [period], as the API lists the issued runs, said corrected where its decision was (FEE-14); null when none was issued or none corrected. */
// Rule: PM-FEE-012
export const runSuperseded = (issued: { period: string; basisSupersededBy?: string }[], period: string): string | null =>
  supersededBasis(issued.find((run) => run.period === period) ?? {});

/** Rule: PM-SEC-004 — one read of a paper decision's custodian, from the API's log: when, by whom, the outcome. */
// Rule: PM-SEC-004
export const readLine = (r: Read): string =>
  `${r.at.slice(0, 16).replace("T", " ")} · ${r.actor ? r.actor.slice(0, 8) : "без вход"} · ${r.outcome}${r.ruleId ? ` · ${r.ruleId}` : ""}`;

export type DisclosureInput = Record<"requestingBody" | "officerName" | "officerPosition" | "legalBasis" | "requestReference" | "requestDate" | "unitIds", string> & { allUnits: boolean };

/**
 * Rule: PM-SEC-003 — the Ministry's lawful request as typed: who asks (body, officer, position), on which legal basis,
 * under which reference and date, for all units or those listed. Every field is required; the web refuses an empty one
 * before the call, and the API refuses what else it finds wanting.
 */
// Rule: PM-SEC-003
export function disclosureOf(t: DisclosureInput): { body: DisclosureBody } | { refused: string } {
  const unitIds = t.unitIds.split(/[\s,]+/).filter(Boolean);
  const missing = (["requestingBody", "officerName", "officerPosition", "legalBasis", "requestReference", "requestDate"] as const).filter((k) => !t[k].trim());
  if (missing.length) return { refused: "Попълнете органа, служителя и длъжността му, правното основание, номера и датата на искането." };
  if (!t.allUnits && unitIds.length === 0) return { refused: "Посочете обектите или изберете всички." };
  const { requestingBody, officerName, officerPosition, legalBasis, requestReference, requestDate } = t;
  return { body: { requestingBody, officerName, officerPosition, legalBasis, requestReference, requestDate, allUnits: t.allUnits, ...(t.allUnits ? {} : { unitIds }) } };
}

/** Rule: PM-SEC-003 — one disclosure as recorded: the officer, the legal basis and the request it answered. */
// Rule: PM-SEC-003
export const disclosureLine = (d: Disclosure): string =>
  `${day(d.disclosedOn)} · ${d.requestingBody}, ${d.officerName} (${d.officerPosition}) · основание: ${d.legalBasis} · искане ${d.requestReference} от ${day(d.requestDate)} · ${d.allUnits ? "всички обекти" : `${d.unitIds.length} обект(а)`}`;

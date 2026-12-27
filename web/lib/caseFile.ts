/**
 * The case file of one matter (WEB-146, Rule: PM-DOC-006): a zip the API composes and logs (PM-SEC-004). The web asks for
 * it and passes it on; a refusal is kept with what was typed, in the API's words, in a short-lived cookie the page reads
 * back — never in the address, where anyone could write words of their own. Pure, so it is tested on Node's own runner.
 */
import type { operations } from "./api/schema.d.ts";

type Query = operations["post_evidence_entrances_entranceId_case_files"]["parameters"]["query"];

export const MATTER: Record<Query["matter"], string> = { ARREARS: "Неплатени задължения (чл. 38 ЗУЕС)", EXPULSION: "Изваждане на собственик или ползвател" };

export const REFUSAL_COOKIE = "case-file-refused";

export type CaseFileRefusal = { entrance: string; matter: string; entityRef: string; refused: string };

/** Rule: PM-DOC-006 — the matter as typed; the API decides whether it names one. */
// Rule: PM-DOC-006
export const exportQuery = (matter: string, entityRef: string): Query => ({ matter: matter as Query["matter"], entityRef: entityRef.trim() });

/** The stored documents' matters, each once, in the order the API lists the documents. */
// Rule: PM-DOC-006
export const mattersOf = (documents: { entityRef: string }[]) => [...new Set(documents.map((d) => d.entityRef))];

export const packRefusal = (r: CaseFileRefusal) => JSON.stringify({ ...r, entityRef: r.entityRef.slice(0, 200), refused: r.refused.slice(0, 1000) });

/** What was refused for this entrance, or nothing — a cookie that is not one is nothing. */
export function readRefusal(value: string | undefined, entrance: string): CaseFileRefusal | null {
  try {
    const r = JSON.parse(value ?? "") as CaseFileRefusal;
    return r.entrance === entrance && typeof r.refused === "string" ? r : null;
  } catch {
    return null;
  }
}

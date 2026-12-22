/**
 * What the console says of an entrance's handover pack and of the trail of its exports (WEB-115). Pure: types only, so
 * it is tested on Node's own runner. What goes into a pack, its hashes and who may export it are the API's.
 */
import type { components } from "./api/schema.d.ts";

type Pack = components["schemas"]["HandoverPackView"];

/** The pack's parts in words — the six PM-PMC-010 names, and the other stored documents. A code not here is shown as it came. */
// Rule: PM-PMC-010
export const PARTS: Record<string, string> = {
  BOOK: "книга на етажната собственост",
  PROTOCOLS: "протоколи",
  LEDGERS: "счетоводни дневници",
  FUND_BALANCE: "наличност на фонда",
  CONTRACTS: "договори",
  COMPLIANCE_HISTORY: "история на изпълнението на задълженията по закон",
  DOCUMENTS: "други съхранени документи",
};

/** The trail as shown: the newest export first; the API lists them oldest first. */
// Rule: PM-PMC-010
export const newestFirst = (packs: Pack[]): Pack[] => [...packs].reverse();

/** A manifest's files grouped by part, in the manifest's order. */
// Rule: PM-PMC-010
export function partsIn(manifest: Pack["manifest"]) {
  const parts = [...new Set(manifest.map((f) => f.part))];
  return parts.map((p) => ({ part: p, label: PARTS[p] ?? p, files: manifest.filter((f) => f.part === p) }));
}

/**
 * The line after an export that gave no archive. `code` is the API's status, or "unanswered" when it did not answer —
 * then the export may have been recorded, and the trail below says whether.
 */
export function exportFailed(code: string | undefined): string | null {
  if (!code) return null;
  if (code === "unanswered") return "Не е ясно дали пакетът е изготвен — системата не отговори. Проверете списъка по-долу, преди да опитате отново.";
  if (code === "403") return "Нямате право да изготвите предавателния пакет на този вход. Нищо не е изтеглено.";
  return /^\d{3}$/.test(code) ? `Системата не изготви пакета (HTTP ${code}). Нищо не е изтеглено.` : null;
}

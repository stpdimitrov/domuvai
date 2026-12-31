/**
 * The charge run the screen asks for, and the tariff version it is billed on (WEB-60). Pure: no import but `eur`, so it
 * is tested on Node's own runner. The API bills the tariff version in force for the period and ignores any lines a caller
 * sends (TARIFF-02a, PM-FEE-012), so the request holds no tariff: the screen shows that version and names it.
 */
import type { components } from "./api/schema.d.ts";
import { eur } from "./money.ts";

type Schemas = components["schemas"];

/** The body of both the preview and the issue: only what the API's `StoredChargeRunRequest` holds — an extra field fails the build. */
export type RunRequest = Schemas["StoredChargeRunRequest"];

const STREAM: Record<string, string> = { MANAGEMENT: "управление", MAINTENANCE: "поддръжка на общи части", REPAIR_FUND: "фонд „Ремонт“" };
const KEY: Record<string, string> = { PER_PERSON: "живущ", PER_UNIT: "обект" };

/**
 * What the version in force rests on, in words: the general assembly's decision, or — a closed complex only — the clause
 * of its registered management contract and the hash of the contract's stored copy (catalogue v1.10, the owner's
 * assumption A3, released without legal sign-off).
 */
// Rule: PM-FEE-012
export function groundWords(version: Pick<Schemas["TariffVersionView"], "decisionId" | "contractClause">): { head: string; ref: string; hash?: string } {
  if (version.contractClause) {
    return { head: "По клауза от вписания договор за управление", ref: version.contractClause.clauseRef, hash: version.contractClause.contractHash };
  }
  return { head: "По решение на общото събрание", ref: version.decisionId ?? "" };
}

/**
 * The multiple a unit pays on [version], in words: the version's own figure, as the API serves it — "—" where it sets
 * none, or where the unit is not in business use reached through the common parts (it pays the standard rate; [unit]
 * unread leaves the version's figure shown).
 */
// Rule: PM-FEE-010
export function multipleWords(
  version: Pick<Schemas["TariffVersionView"], "businessMultiples">,
  unitId: string,
  unit?: Pick<Schemas["UnitView"], "businessUse" | "separateEntrance">,
): string {
  if (unit && (!unit.businessUse || unit.separateEntrance)) return "—";
  const set = version.businessMultiples.find((m) => m.unitId === unitId);
  return set ? `×${set.multiple}` : "—";
}

/** One line of the version in force, in words: every figure is the API's, as stored (PM-FEE-012). */
// Rule: PM-FEE-012
export const lineWords = (l: Schemas["AdoptedLine"]): string =>
  `${STREAM[l.stream] ?? l.stream}${l.item ? ` (${l.item})` : ""} ${l.rateMinor != null ? `${eur(l.rateMinor)}/${KEY[l.key] ?? l.key}` : `${eur(l.totalMinor ?? 0)} по ${l.key === "BY_IDEAL_PARTS" ? "идеални части" : l.key}`}`;

/**
 * The run asked for [period]: the first day of the month is its legal date. No tariff travels with it, and no business
 * multiple: both are the version's in force (PM-FEE-012, PM-FEE-010), and the API refuses a multiple sent with a run.
 */
// Rule: PM-FEE-012, PM-FEE-010
export const runRequest = (period: string): RunRequest => ({ period, legalDate: `${period}-01` });

/**
 * The run as text, with the version it is billed on, so the one issued can be held to the one previewed. A guard
 * against issuing what the person did not see, not the PM-FEE-015 backstop: the key travels in the form, and an issued
 * run is kept unaltered by the API (a period billed is its 409). The version is read just before the call: a version adopted
 * in between is the API's to bill, and its immutability is the backstop.
 */
// Rule: PM-FEE-015
export const runKey = (versionId: string, request: RunRequest) => JSON.stringify([versionId, request.period]);

/** Whether the run to issue is the one previewed: [previewed] is the key the preview's answer carried in the form. */
// Rule: PM-FEE-015
export const asPreviewed = (previewed: string, versionId: string, request: RunRequest) => previewed === runKey(versionId, request);

/** The intake's multiple with the decision picked for it: what is empty is left out, for the API to judge. */
// Rule: PM-FEE-010
export const multipleFields = (multiple: string, decision: string): { businessMultiplier?: number; businessMultiplierDecisionId?: string } =>
  multiple ? { businessMultiplier: Number(multiple), ...(decision && { businessMultiplierDecisionId: decision }) } : {};

/** The named costs, in words: a line's item or a metered one. */
export const ITEM = { CONCIERGE: "Портиер", WATER: "Вода", HEATING: "Отопление" };

/**
 * The preview's warnings, as the API serves them: each unit a metered line did not bill, nothing estimated. Such a run is
 * refused on issue. Rule: PM-FEE-017. The unit is named by the designation the preview itself gives it.
 */
// Rule: PM-FEE-017
export const missingReadingWords = (run: Schemas["ChargeRunResponse"]): string[] =>
  run.missingReadings.map((m) => `Няма показание за ${ITEM[m.item as keyof typeof ITEM] ?? m.item} на обект ${run.charges.find((c) => c.unitId === m.unitId)?.designation ?? m.unitId}: не е начислено и издаването ще бъде отказано (PM-FEE-017).`);

/** The note the API serves when no floor could be checked. */
const NO_WAGE_NOTE = "floor not checked: no minimum wage in force";

/**
 * The fund's floor as the preview found it, in words: absent when the floor is met. Below it, a [warning] — issuing is the
 * API's to refuse (409) — and each unit served with its monthly fund charge; unchecked, the API's own note. Every figure
 * is the API's. Only the not-checked note is put in Bulgarian, the served words kept in [served]. Rule: PM-FUND-002.
 */
// Rule: PM-FUND-002
export function fundFloorWords({ fundFloor }: Pick<Schemas["ChargeRunResponse"], "fundFloor">): { warning: boolean; head: string; units: string[]; served?: string } | null {
  if (!fundFloor) return null;
  if (!fundFloor.checked) {
    const why = fundFloor.note === NO_WAGE_NOTE ? "няма минимална работна заплата в сила" : fundFloor.note;
    return { warning: false, head: `Прагът не е проверен${why ? `: ${why}` : ""} (PM-FUND-002).`, units: [], served: fundFloor.note };
  }
  const floor = eur(fundFloor.floorMinor!);   // a checked floor is served with its figure
  return {
    warning: true,
    head: `Издаването ще бъде отказано: вноската във фонд „Ремонт“ е под минимума от ${floor} на обект на месец към ${fundFloor.readOn}, закон ${fundFloor.lawVersion} (PM-FUND-002).`,
    units: fundFloor.units.map((u) => `${u.designation}: ${eur(u.unitChargeMinor)} при минимум ${floor}`),
  };
}

/**
 * The preview's warnings that the floor's block does not already say, as served: with the units below the floor shown,
 * the API's own PM-FUND-002 refusal is theirs; every other warning is kept. Rule: PM-FUND-002.
 */
// Rule: PM-FUND-002
export const otherWarnings = ({ warnings, fundFloor }: Pick<Schemas["ChargeRunResponse"], "warnings" | "fundFloor">): string[] =>
  fundFloor?.checked ? warnings.filter((w) => !w.includes("(PM-FUND-002)")) : warnings;

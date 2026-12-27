/**
 * The go-live check of a fee sheet (ADR-012 §7; WEB-155) — what the screen says of the recorded reproductions. Every
 * verdict and figure is the API's, as served. Pure: no import that needs the server, so it is tested on Node's runner.
 */
import type { components } from "./api/schema.d.ts";
import { eur } from "./money.ts";
import { undone, refused, unknownOutcome } from "./refusal.ts";
import { sofiaTime } from "./sofia.ts";

export type Reproduction = components["schemas"]["ReproductionRecord"];

/**
 * Whether any record opens real billing: one that reproduced to the cent AND covers every unit — the two fields the
 * API's own gate asks for (`GoLiveGate`); the API serves no verdict of the gate itself.
 */
// Rule: PM-FEE-014
export const gateOpen = (records: Reproduction[]) => records.some((r) => r.report.reproduced && r.covered);

// Rule: PM-FEE-014
export const gateWords = (records: Reproduction[]) =>
  gateOpen(records)
    ? "Реалното начисляване е отворено"
    : "Реалното начисляване е затворено, докато таблица не бъде възпроизведена до стотинка и не обхване всеки обект";

const yes = (v: boolean) => (v ? "да" : "не");

/** One record in words: the API's flags and lists as they are, its amounts from integer minor units (PM-FEE-016). */
// Rule: PM-FEE-014, PM-FEE-016
export function recordWords(r: Reproduction) {
  const c = r.coverage;
  const listed = (word: string, units: string[] | undefined) => (units?.length ? [`${word}: ${units.join(", ")}`] : []);
  return {
    when: sofiaTime(r.recordedAt),
    sheet: r.sheetSha256,
    verdict: `Възпроизведена: ${yes(r.report.reproduced)} · обхваща всеки обект: ${yes(r.covered)}`,
    coverage: [
      ...listed("Липсващи обекти", c?.missingUnits),
      ...listed("Непознати обекти", c?.unknownUnits),
      ...listed("Повторени обекти", c?.repeatedUnits),
      ...(c?.zeroTotal ? ["Таблицата не носи никакви суми."] : []),
    ],
    differences: r.report.differences.map((d) => ({
      unit: d.designation, theirs: eur(d.theirMinor), ours: eur(d.ourMinor), delta: eur(d.deltaMinor),
    })),
    violations: r.report.violations,
  };
}

/**
 * A recording the API did not answer with a record: the form as it was ([kept]) with the API's words — or, when no
 * answer came at all, that it is not known whether the record was stored.
 */
// Rule: PM-FEE-014
export function refusedRecording<T>(kept: T, answer: { error?: unknown; response: { status: number } } | null) {
  const what = "записването на възпроизвеждането";
  return { ...kept, refused: answer ? undone(refused(answer), "запишете възпроизвеждане") : unknownOutcome(what) };
}

/**
 * Ideal parts read from the API (REG-02d): exact decimal strings, as `UnitView.idealParts` sends them (ADR-006). Pure: no
 * import, so it is tested on Node's own runner. What the registration sends, and its sum, are the API's (`units.ts`).
 */
const EXACT = /^(\d+)(?:\.(\d+))?$/;

/**
 * Rule: PM-ORG-002 — the units' ideal parts, as the API sends them (exact decimal strings), summed by integer arithmetic:
 * "33.3334" + "33.3333" + "33.3333" is "100.0000", never 99.99999999. The widest scale is kept. A value not a plain
 * decimal is not guessed at: the sum is `undefined`, for the page to show a dash (ADR-006).
 */
// Rule: PM-ORG-002
export function idealSum(parts: string[]): string | undefined {
  const read = parts.map((p) => EXACT.exec(p));
  if (read.some((m) => !m)) return undefined;
  const scale = Math.max(0, ...read.map((m) => (m![2] ?? "").length));
  const total = read.reduce((sum, m) => sum + BigInt(m![1] + (m![2] ?? "").padEnd(scale, "0")), BigInt(0)).toString().padStart(scale + 1, "0");
  return scale ? `${total.slice(0, -scale)}.${total.slice(-scale)}` : total;
}

/** An exact decimal percent as the console prints it — a comma, at least four places: "3.333" is "3,3330%". Never through a float. */
export function pctOf(parts: string): string {
  const m = EXACT.exec(parts);
  if (!m) return `${parts}%`;                    // not a plain decimal: shown as it came
  return `${m[1]},${(m[2] ?? "").padEnd(4, "0")}%`;
}

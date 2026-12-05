/**
 * What the console says of one GA decision in an entrance's history (WEB-75). Pure: types only, so it is tested on
 * Node's own runner. Whether it was adopted and whether it is in force are the API's; the web decides neither.
 */
import type { components } from "./api/schema.d.ts";

type Decision = components["schemas"]["BindingDecision"];

const SOURCE: Record<Decision["source"], string> = { SITTING: "на общо събрание", PAPER: "по хартиен протокол" };

/** One decision as a line of the history: its day, its words, where it was taken, adopted or not, in force or not. */
// Rule: PM-ORG-012
export function lineOf(d: Decision) {
  return {
    day: d.decidedOn.split("-").reverse().join("."),
    text: d.text,
    source: SOURCE[d.source] ?? d.source,
    adopted: d.adopted ? "прието" : "не е прието",
    standing: d.inForce ? { text: "в сила", kind: "calm" as const } : { text: "не е в сила", kind: "warn" as const },
  };
}

/**
 * The entrance's catalogue of common parts (Rule: PM-ORG-008), as the registry's endpoints serve it. The web words the
 * answers and sends what is typed; what a part may be, who may enter it and whether it may be seeded are the API's.
 * Pure, so it is tested on Node's own runner.
 */
import type { components } from "./api/schema";
import { sofiaTime } from "./sofia.ts";

type Schemas = components["schemas"];

export const NATURE: Record<Schemas["CommonPart"]["nature"], string> = {
  BY_NATURE: "по предназначение",
  BY_AGREEMENT: "по споразумение",
};

export const STRUCTURE = { WITH_LIFT: "сграда с асансьор", WITHOUT_LIFT: "сграда без асансьор" };

/** The history newest first — the API's order reversed; each entry says what it did. Nothing here is ever changed. */
// Rule: PM-SEC-004, PM-ORG-008
export function historyRows(entries: Schemas["CommonPartEntry"][]) {
  return [...entries].reverse().map((e) => ({
    id: e.id,
    did: e.withdrawn ? "Извадена от регистъра" : e.corrects ? "Поправена" : e.seeded ? "Вписана по подразбиране" : "Вписана",
    name: e.name,
    nature: NATURE[e.nature] ?? e.nature,
    costCentre: e.costCentre,
    at: sofiaTime(e.enteredAt),
    by: e.enteredBy?.slice(0, 8),
  }));
}

/** A part, or all its particulars restated, as typed: an empty name or nature is the API's to refuse, in its words. */
// Rule: PM-ORG-008
export const partOf = (input: Record<string, string>): Schemas["RecordCommonPart"] => ({
  name: input.name ?? "",
  nature: input.nature ?? "",
  costCentre: input.costCentre ?? "",
});

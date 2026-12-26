/**
 * What the console says of the violation register and of energy-efficiency programmes (WEB-119), and what their forms
 * send. Pure: types only, so it is tested on Node's own runner. What moves a violation or a programme on is the API's.
 */
import type { components } from "./api/schema.d.ts";
import { dayOf } from "./registers.ts";
import { sofiaInstant, sofiaLocal } from "./sofia.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

const DAY = /^\d{4}-\d{2}-\d{2}$/;

export const VIOLATION = {
  LOAD_BEARING_STRUCTURE: "засяга носещата конструкция", ARCHITECTURAL_APPEARANCE: "засяга архитектурния облик", SEIZURE_OF_COMMON_PARTS: "заемане на обща част",
};
export const VIOLATION_STATUS = { OPEN: "открито", CONFIRMED: "констатирано", REMEDIED: "отстранено", REFERRED: "предадено на компетентния орган" };
export const SOURCE = { STATE: "държавна", EU: "от ЕС" };
export const STAGE = { APPLICATION: "кандидатстване", AUDIT: "обследване", WORKS: "изпълнение", MONITORING: "мониторинг" };
export const KIND = {
  PROTOCOL: "протокол", NOTICE: "покана", POSTING_ACT: "акт за залепване", CONSTATIVE_PROTOCOL: "констативен протокол",
  FILING: "подаден или получен документ", CERTIFICATE: "удостоверение", DEFECT_PHOTO: "снимка",
  QUOTE: "оферта", PROGRAMME_EVIDENCE: "доказателство по програма", VIOLATION_PHOTO: "снимка на нарушение", ASSOCIATION_AGREEMENT: "споразумение за сдружаване",
};

/** A stored document as a select names it: what, when (Sofia), and enough of its id to tell two apart. */
// Rule: PM-DOC-002
export const docLabel = (d: Pick<Schemas["StoredDocument"], "kind" | "storedAt" | "id">) =>
  `${KIND[d.kind]} · ${dayOf(sofiaLocal(d.storedAt).slice(0, 10))} · ${d.id.slice(0, 8)}`;

const text = (input: Input, name: string) => (input[name] ?? "").trim();
const chosen = <T extends string>(labels: Record<T, string>, value: string) => (Object.hasOwn(labels, value) ? (value as T) : null);

// Rule: PM-MNT-011
export function violationOf(input: Input, photoDocumentIds: string[]): Schemas["RecordViolation"] | Refused {
  const kind = chosen(VIOLATION, text(input, "kind"));
  const [description, observedOn] = [text(input, "description"), text(input, "observedOn")];
  if (!kind || !description || !DAY.test(observedOn)) return { refused: "Изберете вида и опишете кога и какво е видяно." };
  if (!photoDocumentIds.length) return { refused: "Нарушението се вписва със снимки: изберете или качете поне една." };
  return { kind, description, observedOn, unitId: text(input, "unit") || undefined, photoDocumentIds };
}

/** The breach a constative protocol records: the person, what was done, when (typed as Sofia's clock) and where. */
// Rule: PM-DOC-004
export function breachOf(input: Input): Schemas["BreachUpload"] | Refused {
  const [partyId, description, location, occurredAt] = [text(input, "party"), text(input, "description"), text(input, "location"), sofiaInstant(text(input, "occurredAt"))];
  if (!partyId || !description || !location || !occurredAt) return { refused: "Констативният протокол вписва лицето, нарушението, деня и часа и мястото." };
  return { partyId, description, occurredAt, location };
}

// Rule: PM-MNT-011
export function violationStepOf(input: Input): Schemas["RecordViolationStep"] | Refused {
  const status = chosen(VIOLATION_STATUS, text(input, "status"));
  if (!status || !DAY.test(text(input, "on"))) return { refused: "Посочете новото състояние и деня." };
  return { status, on: text(input, "on"), protocolDocumentId: text(input, "document") || undefined, note: text(input, "note") || undefined };
}

// Rule: PM-MNT-012
export function programmeOf(input: Input): Schemas["OpenProgramme"] | Refused {
  const source = chosen(SOURCE, text(input, "source"));
  const [programmeName, programmeRef, appliedOn, document] = ["name", "ref", "appliedOn", "document"].map((n) => text(input, n));
  if (!source || !programmeName || !programmeRef || !DAY.test(appliedOn!)) return { refused: "Посочете програмата, номера ѝ, източника и деня на кандидатстване." };
  if (!document) return { refused: "Изберете съхранен документ или качете файл." };
  return { programmeName, programmeRef, source, appliedOn, documentIds: [document] };
}

// Rule: PM-MNT-012
export function stageOf(input: Input): Schemas["RecordProgrammeStage"] | Refused {
  const stage = chosen(STAGE, text(input, "stage"));
  const document = text(input, "document");
  if (!stage || !DAY.test(text(input, "on"))) return { refused: "Посочете етапа и деня му." };
  if (!document) return { refused: "Изберете съхранен документ или качете файл." };
  return { stage, on: text(input, "on"), documentIds: [document], workOrderIds: text(input, "order") ? [text(input, "order")] : undefined, note: text(input, "note") || undefined };
}

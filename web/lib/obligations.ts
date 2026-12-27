/**
 * The entrance's compliance calendar as the console shows it, and what its forms send (WEB-148). Pure: types only, so it
 * is tested on Node's own runner. The due day, the state and the owner are the API's; nothing here reads a clock or counts a day.
 */
import type { components } from "./api/schema.d.ts";
import { dayOf } from "./registers.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Owner = NonNullable<Schemas["RecordObligation"]["owner"]>;

export const ROLE: Partial<Record<Owner, string>> = { BM: "управител", MB: "управителен съвет", CTL: "контрольор или контролен съвет", CSH: "касиер", PMC_STAFF: "служител на фирмата" };
export const STATE = { UPCOMING: "предстои", OVERDUE: "просрочено", MET: "изпълнено" };
export const STEP = {
  REGISTER_FILED: "подадено заявление за вписване в общинския регистър",
  CERTIFICATE_RECEIVED: "получено удостоверение",
  BULSTAT_APPLIED: "подадено заявление за БУЛСТАТ",
};

const text = (input: Input, name: string) => (input[name] ?? "").trim();

/** One obligation as listed: its rule and subject, the API's due day and state, who owns it, and its evidence document. */
// Rule: PM-MNT-006, PM-GOV-007
export function obligationRow(o: Schemas["Obligation"]) {
  return {
    id: o.taskId,
    title: `${o.ruleId} · ${o.subject}`,
    due: `срок ${dayOf(o.dueOn)} · ${STATE[o.state]}${o.metOn ? ` на ${dayOf(o.metOn)}` : ""}`,
    owner: ROLE[o.owner] ?? o.owner,
    evidence: o.evidenceDocumentId,
    overdue: o.state === "OVERDUE",
  };
}

/** A new owner, an evidence document, or both, as chosen. A record naming neither is the API's to refuse. */
// Rule: PM-MNT-006
export function obligationRecordOf(input: Input): Schemas["RecordObligation"] {
  return { owner: (text(input, "owner") || undefined) as Owner | undefined, documentId: text(input, "document") || undefined };
}

/** A founding step as typed: which, the day it happened and the document in evidence. The order and the days are the API's. */
// Rule: PM-GOV-012
export function foundingStepOf(input: Input): Schemas["RecordFoundingStep"] {
  const step = text(input, "step");
  return {
    step: Object.hasOwn(STEP, step) ? (step as keyof typeof STEP) : undefined,
    happenedOn: text(input, "happenedOn") || undefined,
    documentId: text(input, "document") || undefined,
  };
}

/** What is said of the agreement's document once the API answered: stored now, or already stored unchanged. */
// Rule: PM-GOV-013, PM-SYS-003
export const generatedLine = (stored: boolean) =>
  stored ? "Документът на споразумението е съставен на български език и е съхранен." : "Този документ вече е съхранен; нищо ново не е записано.";

/**
 * The filing's recorded steps and the next one with its due day, as the API answers them (WEB-153). The day is never
 * computed here; where the API names none, none is shown.
 */
// Rule: PM-GOV-012
export function foundingShown(f: Schemas["FoundingFilingsOnDay"]) {
  return {
    steps: f.steps.map((s) => ({
      id: s.id, document: s.documentId, by: s.recordedBy,
      line: `${STEP[s.step]} на ${dayOf(s.happenedOn)}`,
    })),
    next: f.nextStep
      ? `Следваща стъпка: ${STEP[f.nextStep]} · ${f.nextDueOn ? `срок ${dayOf(f.nextDueOn)}` : "системата не посочва срок"}${f.nextDueBasis ? ` · основание: ${f.nextDueBasis}` : ""}`
      : "Системата не посочва следваща стъпка.",
  };
}

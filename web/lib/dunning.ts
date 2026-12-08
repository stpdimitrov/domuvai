/**
 * A dunning step as the person chose it, made the API's body, and a recorded one shown (WEB-89). Pure: no import, so it
 * is tested on Node's own runner. Whether the step before it is on record, whether the unit owes on its day, whether
 * the decision passed and the document is stored are all the API's (DEBT-09); the web only refuses what is plainly
 * missing before any call.
 */

/** The stages, in the order the rule names them (Rule: PM-DEBT-009), as the API names them. */
export const STEPS = ["REMINDER", "FORMAL_NOTICE", "DECISION", "ART_410"] as const;
export type Step = (typeof STEPS)[number];

/** Each stage in words — the rule's own: reminder → formal notice → decision → чл. 410. */
export const STEP_LABEL: Record<Step, string> = {
  REMINDER: "Напомняне",
  FORMAL_NOTICE: "Официална покана",
  DECISION: "Решение на ОС",
  ART_410: "Заявление по чл. 410 ГПК",
};

export type DunningInput = { unit: string; step: string; stepDate: string; decision: string; document: string };
export type DunningBody = { unitId: string; step: Step; stepDate: string; decisionId?: string; documentId?: string };
export type DunningLine = { step: Step; stepDate: string; decisionId?: string; documentId?: string; recordedAt?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const isStep = (s: string): s is Step => (STEPS as readonly string[]).includes(s);

/**
 * Rule: PM-DEBT-009 — the step the running escalation comes to next: a reminder where none is on record, the stage
 * after the one reached otherwise, and none after чл. 410. The form offers every stage (one may be repeated); this is
 * only the one it opens on — whether a step may come is the API's.
 */
// Rule: PM-DEBT-009
export const nextStep = (reached?: string | null): Step | null => {
  if (!reached) return "REMINDER";
  const at = STEPS.indexOf(reached as Step);
  return at < 0 ? "REMINDER" : (STEPS[at + 1] ?? null);
};

/**
 * Rule: PM-DEBT-009 — each step evidenced and dated: a DECISION cites the assembly's decision, every other step a
 * document the evidence module stores, by its id. A step with no date or no evidence is refused before any call; the
 * decision goes only with a DECISION, as the API takes it.
 */
// Rule: PM-DEBT-009
export function dunningStepOf(input: DunningInput): DunningBody | { refused: string } {
  if (!input.unit) return { refused: "Изберете обекта, чийто дълг се събира." };
  if (!isStep(input.step)) return { refused: "Изберете стъпката: напомняне, официална покана, решение на ОС или чл. 410 ГПК." };
  if (!input.stepDate) return { refused: "Посочете датата на стъпката (PM-DEBT-009)." };
  const document = input.document.trim();
  if (document && !UUID.test(document)) return { refused: `„${document}“ не е идентификатор на съхранен документ.` };
  const body: DunningBody = { unitId: input.unit, step: input.step, stepDate: input.stepDate };
  if (document) body.documentId = document;
  if (input.step === "DECISION") {
    const decision = input.decision.trim();
    if (!decision) return { refused: "Стъпката „Решение на ОС“ се доказва с решението на общото събрание — изберете го (PM-DEBT-009)." };
    return { ...body, decisionId: decision };
  }
  if (!document) return { refused: `Стъпката „${STEP_LABEL[input.step]}“ се доказва със съхранен документ — посочете идентификатора му (PM-DEBT-009).` };
  return body;
}

const day = (iso: string) => iso.split("-").reverse().join(".");

/** Rule: PM-DEBT-009 — a recorded step in words: its day, its stage, its evidence, and when it was recorded — the API's own. */
// Rule: PM-DEBT-009
export const dunningText = (s: DunningLine) =>
  [
    day(s.stepDate),
    STEP_LABEL[s.step] ?? s.step,
    s.decisionId ? `по решение ${s.decisionId}` : null,
    s.documentId ? `документ ${s.documentId}` : null,
    s.recordedAt ? `записано ${s.recordedAt.slice(0, 16).replace("T", " ")} UTC` : null,
  ].filter(Boolean).join(" · ");

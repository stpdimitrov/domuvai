/**
 * The assistant's escalations and the entrance's processing mode (Rules: PM-AI-011, PM-AI-013), as the agent module's
 * endpoints serve them. The web only words the answers: which mode is in force, and what may be recorded, is the API's.
 * Pure, so it is tested on Node's own runner.
 */
import type { components } from "./api/schema";
import { dayOf } from "./registers.ts";
import { sofiaTime } from "./sofia.ts";

type Escalation = components["schemas"]["Escalation"];
type View = components["schemas"]["ProcessingModeView"];
type Mode = View["inForce"];
type Body = components["schemas"]["SetProcessingMode"];
type Notice = components["schemas"]["DemotionNotice"];
type EscalationNotice = components["schemas"]["EscalationNotice"];
type Evidence = components["schemas"]["InteractionEvidence"];

export const MODE: Record<Mode, string> = {
  OFF: "Изключен",
  LOCAL_ONLY: "Само локален модел",
  EXTERNAL_EU: "Външен доставчик в ЕС",
};

export const MODE_MEANS: Record<Mode, string> = {
  OFF: "Асистентът не отговаря на нищо. Това е режимът по подразбиране, докато не се запише друг.",
  LOCAL_ONLY: "Въпросите се обработват само от модел на собствени сървъри; лични данни не отиват при външен доставчик.",
  EXTERNAL_EU: "Въпросите отиват при външен доставчик в ЕС, с минимизирани лични данни и действащо споразумение за обработване.",
};

const CAPABILITY: Record<string, string> = {
  ANSWER_GROUNDED_QUESTION: "Отговор на въпрос",
  EXPLAIN_COMPUTED_FIGURE: "Обяснение на изчислена сума",
  DISPLAY_TALLY: "Показване на преброяване",
  DRAFT_NOTICE: "Проект на покана",
  DRAFT_MINUTES: "Проект на протокол",
  DRAFT_DEBTOR_LETTER: "Проект на писмо до длъжник",
  DRAFT_POSTING: "Проект на счетоводна операция",
  DRAFT_TASK_TEXT: "Проект на задача",
  DRAFT_RULE_AMENDMENT: "Проект за изменение на правило",
};

const ROLE: Record<string, string> = { BM: "Управител", MB: "Управителен съвет", PMC_STAFF: "Служител на фирмата" };

export type EscalationRow = {
  id: string; interactionId: string; at: string; capability: string; question: string;
  readAt?: string; closed?: { at: string; reason: string };
};

/** The hand-offs, open and closed, in the API's order (oldest first). The question is shown as returned; no answer text exists here. */
// Rule: PM-AI-011
export function escalationRows(list: Escalation[]): EscalationRow[] {
  return list.map((e) => ({
    id: e.escalationId,
    interactionId: e.interactionId,
    at: sofiaTime(e.escalatedAt),
    capability: CAPABILITY[e.capability] ?? e.capability,
    question: e.question ?? "Въпросът не е запазен.",
    readAt: e.readAt ? sofiaTime(e.readAt) : undefined,
    closed: e.closedAt ? { at: sofiaTime(e.closedAt), reason: e.closeReason ?? "" } : undefined,
  }));
}

/** The escalation notices in the API's order (oldest first): which escalation and when, never what was asked. */
// Rule: PM-AI-011
export function escalationNoticeRows(list: EscalationNotice[]) {
  return list.map((n) => ({ id: n.id, escalationId: n.escalationId, at: sofiaTime(n.escalatedAt) }));
}

const EVIDENCE = [
  ["question", "Въпрос"],
  ["prompt", "Подадено към модела"],
  ["reply", "Отговор на модела"],
  ["output", "Резултат от обработката"],
  ["released", "Предадено на лицето"],
] as const;

/** One interaction's evidence, each part as the API serves it; a part it does not serve is said to be absent. */
// Rule: PM-AI-007
export function evidenceParts(evidence: Evidence) {
  return EVIDENCE.map(([key, title]) => ({ title, text: evidence[key] }));
}

const CLASS: Record<string, string> = { AUTONOMOUS: "самостоятелно", HUMAN_RELEASE: "след одобрение от човек" };

/** The demotion notices in the API's order (oldest first). Counts, threshold and window are shown as returned. */
// Rule: PM-AI-014
export function noticeRows(list: Notice[]) {
  return list.map((n) => ({
    id: n.id,
    capability: CAPABILITY[n.capability] ?? n.capability,
    change: `от „${CLASS[n.previousClass] ?? n.previousClass}“ на „${CLASS[n.newClass] ?? n.newClass}“`,
    on: dayOf(n.demotedOn),
    rates: `${n.corrected} поправени от ${n.released} одобрени; праг: ${n.correctionThreshold}; период: ${n.window}`,
    model: `${n.modelProvider}/${n.modelId}/${n.modelVersion}`,
    seen: n.seenAt ? sofiaTime(n.seenAt) : undefined,
  }));
}

/** The mode in force, what it means, and the dated records, newest last as the API lists them. */
// Rule: PM-AI-013
export function modeState(view: View) {
  return {
    on: dayOf(view.on),
    inForce: MODE[view.inForce],
    means: MODE_MEANS[view.inForce],
    // recorded and in force differ only when the external mode lacks its agreement that day
    lapsed: view.recorded && view.recorded !== view.inForce
      ? `Записан е режим „${MODE[view.recorded]}“, но днес той не действа — липсва действащо споразумение за обработване.`
      : undefined,
    history: view.history.map((r) => ({
      id: r.id,
      mode: MODE[r.mode],
      from: dayOf(r.inForceFrom),
      by: ROLE[r.role] ?? r.role,
      at: sofiaTime(r.recordedAt),
      reason: r.reason,
    })),
  };
}

/** The form as the API takes it. The day is the API's: today in Sofia. */
// Rule: PM-AI-013
export function modeOf(input: Record<string, string>): Body | { refused: string } {
  const mode = input.mode as Mode;
  const reason = (input.reason ?? "").trim();
  if (!(mode in MODE)) return { refused: "Изберете режим." };
  if (!reason || reason.length > 500) return { refused: "Напишете основание до 500 знака." };
  return { mode, reason };
}

/** What the words were made from: the retrieved records, the model, the grounding and the versions, as served. */
// Rule: PM-AI-007
export function evidenceSources(evidence: Evidence) {
  return [
    { title: "Извлечени записи", text: evidence.retrieved.join("\n") || "Няма извлечени записи." },
    { title: "Модел", text: `${evidence.modelProvider}/${evidence.modelId}/${evidence.modelVersion}` },
    { title: "Основа", text: evidence.basis },
    { title: "Хеш на основата", text: evidence.basisHash },
    { title: "Версия на закона", text: evidence.lawVersion },
    { title: "Версия на двигателя", text: evidence.engineVersion },
  ];
}

/** Who released the output and when, one per release, in the API's order; none where no human released anything. */
// Rule: PM-AI-007
export function releaseRows(evidence: Evidence) {
  return evidence.releases.map((r) => ({
    ref: r.releaseRef,
    by: `${r.releasedByIssuer} · ${r.releasedBySubject}`,
    at: sofiaTime(r.releasedAt),
    hash: r.contentHash,
    keyed: r.contentHashKeyed ? "да" : "не",
    corrected: r.corrected ? "да" : "не",
  }));
}

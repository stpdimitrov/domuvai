/**
 * The entrance's municipal filing tasks on the filing page (WEB-106, чл. 23 ал. 1 т. 7, чл. 47е ал. 1 ЗУЕС): each task as the API lists it, open
 * first — its kind, the election it follows, its stored due day, its status and whether its packet is complete — and a
 * link to its packet. Pure, tested on Node's own runner. The due day and the status are the API's: the web counts no day.
 */

const KIND: Record<string, string> = { FIRST_FILING: "първоначално вписване", CHANGE_NOTICE: "уведомление за промяна" };
const STATUS: Record<string, string> = { DUE: "предстои", OVERDUE: "просрочена", FILED: "подадена" };
const date = (iso: string) => iso.split("-").reverse().join(".");

/**
 * What the filing page says of the terms (WEB-124, Rule: PM-REG-001, PM-REG-002): which term is in force and which is
 * coming, by their sources. No length of a term is typed here — each task's due day is the API's, and the API serves
 * no term.
 */
// Rule: PM-REG-001, PM-REG-002
export const FILING_TERMS = [
  "Срокът на всяка задача е записаният от системата, когато задачата е създадена.",
  "В сила: досегашните срокове по чл. 46б ЗУЕС (отменен от 31.12.2024; непотвърдено), докато ЕИСЕС не заработи.",
  "Предстоят: сроковете по Наредба РД-02-20-1/2026 — чл. 21 ал. 1 за първоначално вписване и чл. 21 ал. 2–3 за промяна — от деня, в който ЕИСЕС заработи. Този ден още не е известен (непотвърдено).",
];

type Task = { taskId: string; kind: string; electedOn: string; dueOn: string; status: string; packetComplete?: boolean; ruleId: string };

/**
 * A task as the page shows it. Rule: PM-REG-001 — the hard due day is the stored one, said as stored; an overdue task is
 * marked so. The packet's completeness is the API's judgement; where it gives none (a filed task), none is said.
 */
// Rule: PM-REG-001
export function filingRow(t: Task, entrance: string) {
  return {
    key: t.taskId,
    what: `${KIND[t.kind] ?? t.kind} · след избора на ${date(t.electedOn)}`,
    due: `срок ${date(t.dueOn)} · ${STATUS[t.status] ?? t.status}`,
    overdue: t.status === "OVERDUE",
    packet: t.packetComplete === undefined ? "" : t.packetComplete ? "пакетът е пълен" : "пакетът не е пълен",
    href: `/compliance/filing?entrance=${encodeURIComponent(entrance)}&task=${encodeURIComponent(t.taskId)}`,
    rule: t.ruleId,
  };
}

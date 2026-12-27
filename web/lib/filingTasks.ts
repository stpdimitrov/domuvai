/**
 * The entrance's municipal filing tasks on the filing page (WEB-106, чл. 23 ал. 1 т. 7, чл. 47е ал. 1 ЗУЕС): each task as the API lists it, open
 * first — its kind, the election it follows, its stored due day, its status and whether its packet is complete — and a
 * link to its packet. Pure, tested on Node's own runner. The days, the terms and the status are the API's: the web counts no day.
 */

import { comingLine, termLine } from "./terms.ts";
import type { components } from "./api/schema.d.ts";

const KIND: Record<string, string> = { FIRST_FILING: "първоначално вписване", CHANGE_NOTICE: "уведомление за промяна" };
const STATUS: Record<string, string> = { DUE: "предстои", OVERDUE: "просрочена", FILED_ACK_PENDING: "подадена, очаква се потвърждение", FILED: "подадена" };
const date = (iso: string) => iso.split("-").reverse().join(".");

/** What the filing page says over the tasks. Each task's days and terms are the API's, on its own row (WEB-126). */
export const FILING_TERMS = "Срокът на всяка задача е записаният от системата, когато задачата е създадена.";

type Task = components["schemas"]["FilingTaskEntry"];

/**
 * A task as the page shows it. Rule: PM-REG-001 — the hard due day is the stored one, said as stored; an overdue task is
 * marked so. The last day to act, the term it was counted
 * from (in force on the election day) and the ordinance's coming one are said as the API serves them (WEB-126). The packet's completeness is the API's judgement; where it gives none (a filed task), none is said.
 */
// Rule: PM-REG-001, PM-REG-002
export function filingRow(t: Task, entrance: string) {
  return {
    key: t.taskId,
    what: `${KIND[t.kind] ?? t.kind} · след избора на ${date(t.electedOn)}`,
    due: `срок ${date(t.dueOn)} · ${STATUS[t.status] ?? t.status}` + (t.lodgedOn && t.status === "OVERDUE" ? ` · подадена на ${date(t.lodgedOn)}, потвърждението предстои` : ""),
    overdue: t.status === "OVERDUE",
    terms: [
      `последен ден за подаване ${date(t.lastDay)}`,
      ...(t.term ? [`Срок към деня на избора: ${termLine(t.term)}`] : []),
      ...(t.coming ? [comingLine(t.coming)] : []),
    ],
    packet: t.packetComplete === undefined ? "" : t.packetComplete ? "пакетът е пълен" : "пакетът не е пълен",
    href: `/compliance/filing?entrance=${encodeURIComponent(entrance)}&task=${encodeURIComponent(t.taskId)}`,
    rule: t.ruleId,
  };
}

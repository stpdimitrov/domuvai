/**
 * The entrance's municipal filing tasks on the filing page (WEB-106, чл. 46б ЗУЕС): each task as the API lists it, open
 * first — its kind, the election it follows, its stored due day, its status and whether its packet is complete — and a
 * link to its packet. Pure, tested on Node's own runner. The due day and the status are the API's: the web counts no day.
 */

const KIND: Record<string, string> = { FIRST_FILING: "първоначално вписване", CHANGE_NOTICE: "уведомление за промяна" };
const STATUS: Record<string, string> = { DUE: "предстои", OVERDUE: "просрочена", FILED: "подадена" };
const date = (iso: string) => iso.split("-").reverse().join(".");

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

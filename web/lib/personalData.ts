/**
 * Data subjects' requests and personal-data breaches (Rules: PM-SEC-007, PM-SEC-008), as the policy module's endpoints
 * serve them. The web only words the answers: the day or moment something is due by, and whether it is late, is the
 * API's (PM-SYS-004). Pure, so it is tested on Node's own runner.
 */
import type { components } from "./api/schema";
import { dayOf } from "./registers.ts";
import { sofiaInstant, sofiaTime } from "./sofia.ts";

type Request = components["schemas"]["SubjectRequest"];
type Breach = components["schemas"]["BreachIncident"];
type RequestBody = components["schemas"]["RecordSubjectRequest"];

export const RIGHT: Record<Request["kind"], string> = {
  ACCESS: "Достъп до данните",
  RECTIFICATION: "Поправка",
  ERASURE: "Изтриване",
  OBJECTION: "Възражение срещу обработването",
};

/** The requests in the API's order, each with the API's due day and whether it says it is late. */
// Rule: PM-SEC-007
export function requestRows(list: Request[]) {
  return list.map((r) => ({
    id: r.requestId,
    kind: RIGHT[r.kind] ?? r.kind,
    reference: r.reference,
    received: dayOf(r.receivedOn),
    due: dayOf(r.dueOn),
    answered: r.answeredOn ? dayOf(r.answeredOn) : undefined,
    late: r.late,
    status: r.answeredOn
      ? r.late ? "Отговорено след срока" : "Отговорено в срок"
      : r.late ? "Срокът е изтекъл, няма отговор" : "Чака отговор",
  }));
}

/** The breaches in the API's order, each with the moment the API says it is reportable by, in Sofia's time. */
// Rule: PM-SEC-008
export function breachRows(list: Breach[]) {
  return list.map((b) => ({
    id: b.incidentId,
    description: b.description,
    detected: sofiaTime(b.detectedAt),
    reportableBy: sofiaTime(b.reportableBy),
    reported: b.reportedAt ? sofiaTime(b.reportedAt) : undefined,
    late: b.late,
    status: b.reportedAt
      ? b.late ? "Докладвано след срока" : "Докладвано в срок"
      : b.late ? "Срокът е изтекъл, не е докладвано" : "Не е докладвано",
  }));
}

const said = (input: Record<string, string>, name: string) => (input[name] ?? "").trim();

/** The forms as the API takes them. What the values may be is the API's to judge; only an empty field is stopped here. */
// Rule: PM-SEC-007
export function requestOf(input: Record<string, string>): RequestBody | { refused: string } {
  const [kind, receivedOn, reference] = [said(input, "kind") as Request["kind"], said(input, "receivedOn"), said(input, "reference")];
  if (!(kind in RIGHT)) return { refused: "Изберете какво иска лицето." };
  if (!receivedOn) return { refused: "Изберете деня, в който е получено искането." };
  if (!reference) return { refused: "Напишете номер или описание на искането." };
  return { kind, receivedOn, reference };
}

// Rule: PM-SEC-007
export function answerOf(input: Record<string, string>): { answeredOn: string } | { refused: string } {
  const answeredOn = said(input, "answeredOn");
  return answeredOn ? { answeredOn } : { refused: "Изберете деня на отговора." };
}

/** The moment is typed as Sofia's clock reads it (PM-SYS-004). */
// Rule: PM-SEC-008
export function breachOf(input: Record<string, string>): { detectedAt: string; description: string } | { refused: string } {
  const detectedAt = sofiaInstant(said(input, "detectedAt"));
  const description = said(input, "description");
  if (!detectedAt) return { refused: "Въведете кога е открито нарушението (дата и час)." };
  if (!description) return { refused: "Опишете нарушението." };
  return { detectedAt, description };
}

// Rule: PM-SEC-008
export function reportOf(input: Record<string, string>): { reportedAt: string } | { refused: string } {
  const reportedAt = sofiaInstant(said(input, "reportedAt"));
  return reportedAt ? { reportedAt } : { refused: "Въведете кога е докладвано на надзорния орган (дата и час)." };
}

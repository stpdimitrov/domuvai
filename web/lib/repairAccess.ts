/**
 * What the console says of the repair plan and of access to units (WEB-118), and what its forms send. Pure: types only,
 * so it is tested on Node's own runner. Which version is in force, each year's totals and a request's status are the
 * API's; the web decides none of them.
 */
import type { components } from "./api/schema.d.ts";
import { STATUS } from "./maintenance.ts";
import { eur, minorOf } from "./money.ts";
import { dayOf } from "./registers.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

const DAY = /^\d{4}-\d{2}-\d{2}$/;
const YEAR = /^\d{4}$/;

export const WORKS = { REPAIR: "ремонт", RECONSTRUCTION: "реконструкция", CONVERSION: "преустройство" };
export const WORKS_CLASS = { NECESSARY: "необходим", URGENT: "неотложен", USEFUL: "полезен", LUXURY: "луксозен" };
/** An open work and an item of the plan in force, as the narrow summary gives them (WEB-149). */
// Rule: PM-ORG-012
export const openWorkLine = (w: Schemas["OpenWork"]) => `${w.description} — ${WORKS_CLASS[w.workClass]}, ${STATUS[w.status]}, вдигната на ${dayOf(w.raisedOn)}`;
// Rule: PM-ORG-012
export const summaryItemLine = (i: Schemas["SummaryPlanItem"]) =>
  `${i.plannedYear} г.: ${i.commonPart} — ${WORKS[i.works]}, ${WORKS_CLASS[i.worksClass]}, ${eur(i.estimateMinor)}`;

export const PURPOSE = { SURVEY: "обследване", DESIGN: "проектиране", MEASUREMENT: "измерване", CONSTRUCTION: "строителство", INSTALLATION: "монтаж" };
export const ANSWER = { GRANTED: "осигурява достъп", REFUSED: "отказва" };
export const ACCESS = {
  AWAITING_ANSWER: "чака отговор", GRANTED: "осигурен достъп", REFUSED: "отказан достъп", UNANSWERED: "без отговор в срока", ESCALATED: "ескалирано",
  MAYOR_ORDER_DUE: "искане до кмета", MAYOR_ORDER_OVERDUE: "заповедта на кмета закъснява", MAYOR_ORDERED: "заповед на кмета",
};

const text = (input: Input, name: string) => (input[name] ?? "").trim();
/** The value among a map's labels, or its key. */
const keyOf = <T extends string>(labels: Record<T, string>, said: string) =>
  (Object.keys(labels) as T[]).find((k) => k === said || labels[k] === said.toLowerCase()) ?? null;

/** The plan's works as typed, one a line: „година; вид; клас; сума в евро; обща част“. */
// Rule: PM-MNT-015, PM-FEE-016
export function planItemsOf(typed: string): Schemas["PlanItem"][] | Refused {
  const items: Schemas["PlanItem"][] = [];
  for (const [i, line] of typed.split("\n").map((l) => l.trim()).filter(Boolean).entries()) {
    const [year = "", kind = "", grade = "", amount = "", ...rest] = line.split(";").map((p) => p.trim());
    const [works, worksClass, estimateMinor, commonPart] = [keyOf(WORKS, kind), keyOf(WORKS_CLASS, grade), minorOf(amount), rest.join("; ")];
    if (!YEAR.test(year) || !works || !worksClass || estimateMinor === null || !commonPart) {
      return { refused: `Ред ${i + 1}: напишете „година; вид; клас; сума; обща част“.` };
    }
    items.push({ plannedYear: Number(year), works, worksClass, estimateMinor, commonPart });
  }
  return items.length ? items : { refused: "Впишете поне една работа от плана." };
}

// Rule: PM-MNT-015
export function planOf(input: Input): Schemas["AdoptPlan"] | Refused {
  const decisionId = text(input, "other") || text(input, "decision");
  if (!decisionId) return { refused: "Изберете решението на общото събрание, с което планът е приет." };
  const [adoptedOn, from, to] = [text(input, "adoptedOn"), text(input, "fromYear"), text(input, "toYear")];
  if (!DAY.test(adoptedOn) || !YEAR.test(from) || !YEAR.test(to)) return { refused: "Посочете деня на приемане и годините, които планът обхваща." };
  const items = planItemsOf(input.items ?? "");
  if ("refused" in items) return items;
  return { decisionId, adoptedOn, fromYear: Number(from), toYear: Number(to), items };
}

/** A request for access as asked; the day the answer is due is sent only as typed — the web computes none (⚠ PM-MNT-004). */
// Rule: PM-MNT-004
export function accessOf(input: Input): Schemas["RequestAccess"] | Refused {
  const purpose = keyOf(PURPOSE, text(input, "purpose"));
  const [unitId, noticeGivenOn, accessOn] = [text(input, "unit"), text(input, "noticeGivenOn"), text(input, "accessOn")];
  if (!unitId || !purpose || !DAY.test(noticeGivenOn) || !DAY.test(accessOn)) {
    return { refused: "Изберете обект и цел и посочете кога е уведомен собственикът и кога е нужен достъпът." };
  }
  return { workOrderId: text(input, "order"), unitId, purpose, noticeGivenOn, accessOn, answerDueOn: text(input, "answerDueOn") || undefined, noticeDocumentId: text(input, "noticeDocument") || undefined };
}

// Rule: PM-MNT-004
export function answerOf(input: Input): Schemas["RecordAccessAnswer"] | Refused {
  const answer = keyOf(ANSWER, text(input, "answer"));
  if (!answer || !DAY.test(text(input, "answeredOn"))) return { refused: "Посочете отговора и деня му." };
  const refusalReason = text(input, "refusalReason") || undefined;
  if ((answer === "REFUSED") !== !!refusalReason) return { refused: "Причина се вписва при отказ, и само при отказ." };
  return { answer, answeredOn: text(input, "answeredOn"), refusalReason };
}

/** The input slots for the owners who sign a refusal record: how many must sign is the law's, and the API refuses any other count. */
export const SIGNERS = ["signer1", "signer2", "signer3"];

// Rule: PM-MNT-004
export function mayorRequestOf(input: Input): Schemas["RequestMayorOrder"] | Refused {
  const [refusalRecordDocumentId, refusalRecordedOn, requestedOn] = [text(input, "document"), text(input, "refusalRecordedOn"), text(input, "requestedOn")];
  const signingOwners = SIGNERS.map((n) => text(input, n)).filter(Boolean);
  if (!refusalRecordDocumentId || !DAY.test(refusalRecordedOn) || !DAY.test(requestedOn) || !signingOwners.length) {
    return { refused: "Приложете протокола за отказа, посочете деня му, собствениците, подписали го, и деня на искането." };
  }
  return { refusalRecordDocumentId, refusalRecordedOn, signingOwners, requestedOn, requestDocumentId: text(input, "requestDocument") || undefined };
}

// Rule: PM-MNT-004
export function mayorOrderOf(input: Input): Schemas["RecordMayorOrder"] | Refused {
  const documentId = text(input, "document");
  if (!documentId || !DAY.test(text(input, "orderedOn"))) return { refused: "Посочете деня на заповедта и я приложете." };
  return { orderedOn: text(input, "orderedOn"), documentId };
}

// Rule: PM-MNT-004
export function escalationOf(input: Input): Schemas["RecordEscalation"] | Refused {
  if (!text(input, "note")) return { refused: "Опишете как е ескалирано." };
  return { note: text(input, "note"), documentId: text(input, "evidence") || undefined };
}

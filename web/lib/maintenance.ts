/**
 * What the console says of work orders, their tenders and defect reports (WEB-116), and what its forms send. Pure: types
 * only, so it is tested on Node's own runner. The route, the quotes short, the due day and whether a report is overdue are
 * the API's; the web decides none of them.
 */
import type { components } from "./api/schema.d.ts";
import { minorOf } from "./money.ts";

type Schemas = components["schemas"];
type Order = Schemas["WorkOrder"];
type Input = Record<string, string>;
type Refused = { refused: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

export const CLASS = { NECESSARY: "необходим", URGENT: "неотложен", USEFUL: "полезен", LUXURY: "луксозен" };
export const APPROVAL = {
  ASSEMBLY_CANNOT_REFUSE: "изпълнява се и при отказ на общото събрание",
  STANDING_AUTHORISATION: "управителят възлага по постоянно решение; утвърждава се от следващото събрание",
  ASSEMBLY_MAJORITY: "с мнозинство на общото събрание",
  CONTRACTOR_WARRANTY: "гаранционен ремонт за сметка на изпълнителя",
};
export const STATUS = { RAISED: "заявена", TAKEN: "възложена", APPROVED: "одобрена", ESCALATED: "ескалирана", COMPLETED: "изпълнена", CONTRACTOR_WARRANTY: "в гаранция" };
export const URGENCY = { EMERGENCY: "авария", URGENT: "спешен", ROUTINE: "обикновен" };
export const DEFECT = { REPORTED: "подаден", TRIAGED: "класифициран", CONVERTED: "с ремонтна поръчка", RESOLVED: "отстранен" };
export const BODY = { GENERAL_ASSEMBLY: "Общо събрание", BOARD: "Управителен съвет" };

/** The choices of a select, from a label map. */
export const options = (labels: Record<string, string>) => Object.entries(labels).map(([value, label]) => ({ value, label }));

/** Which steps of an order are open to ask for; whether the API takes one is the API's. */
// Rule: PM-MNT-002, PM-MNT-003
export function stepsOf(o: Order) {
  return {
    urgent: o.route.approval === "STANDING_AUTHORISATION" && o.status === "RAISED",
    decision: o.status !== "COMPLETED" && o.status !== "CONTRACTOR_WARRANTY",
    completion: !o.completion && o.history.some((h) => ["APPROVED", "TAKEN", "CONTRACTOR_WARRANTY"].includes(h.status)),
  };
}

const chosenIn = <T extends string>(labels: Record<T, string>, value: string | undefined): T | null =>
  value && Object.hasOwn(labels, value) ? (value as T) : null;
const text = (input: Input, name: string) => (input[name] ?? "").trim();
const idOf = (value: string) => (UUID.test(value) ? value : null);
const wholeOf = (value: string) => (/^\d{1,4}$/.test(value) ? Number(value) : null);
const DOCUMENT = "Посочете идентификатора на съхранения документ.";

/** A work order as raised. Rule: PM-MNT-001 — the class is mandatory. */
// Rule: PM-MNT-001
export function orderOf(input: Input): Schemas["RaiseWorkOrder"] | Refused {
  const workClass = chosenIn(CLASS, input.workClass);
  if (!workClass) return { refused: "Изберете класа на ремонта: той определя мнозинството и източника на средства." };
  if (!text(input, "description")) return { refused: "Опишете работата." };
  return { workClass, description: text(input, "description") };
}

/** The assembly's decision: one of the list, or one named by its id — a voted-down one is what escalates necessary works. */
// Rule: PM-MNT-002, PM-MNT-003
export function decisionOf(input: Input): { decisionId: string } | Refused {
  const decisionId = text(input, "other") || text(input, "decision");
  return decisionId ? { decisionId } : { refused: "Изберете решението на общото събрание или въведете идентификатора му." };
}

export function completionOf(input: Input): Schemas["RecordCompletion"] | Refused {
  const warrantyMonths = wholeOf(text(input, "warrantyMonths"));
  if (!text(input, "contractor") || !DAY.test(text(input, "completedOn")) || warrantyMonths === null) {
    return { refused: "Посочете изпълнителя, деня на изпълнение и гаранцията в месеци." };
  }
  return { contractor: text(input, "contractor"), completedOn: text(input, "completedOn"), warrantyMonths };
}

/** A quote: the amount typed in euros, sent in minor units. */
// Rule: PM-MNT-013, PM-FEE-016
export function quoteOf(input: Input): Schemas["AttachQuote"] | Refused {
  const amountMinor = minorOf(text(input, "amount"));
  const documentId = idOf(text(input, "document"));
  if (!text(input, "contractor") || amountMinor === null) return { refused: "Посочете изпълнителя и сумата в евро." };
  if (!documentId) return { refused: DOCUMENT };
  return { contractor: text(input, "contractor"), amountMinor, documentId };
}

// Rule: PM-MNT-013
export function approvalOf(input: Input): Schemas["ApproveTender"] | Refused {
  const body = chosenIn(BODY, input.body);
  const quoteId = idOf(text(input, "quote"));
  const decisionRef = body === "BOARD" ? text(input, "reference") : text(input, "decision");
  if (!body || !quoteId || !decisionRef) return { refused: "Изберете органа, офертата и решението (за УС — номера на протокола)." };
  if (body === "GENERAL_ASSEMBLY") return { body, quoteId, decisionRef };
  const decisionDocumentId = idOf(text(input, "document"));
  return decisionDocumentId ? { body, quoteId, decisionRef, decisionDocumentId } : { refused: DOCUMENT };
}

// Rule: PM-MNT-013
export function tenderSettingOf(input: Input): Schemas["RecordTenderSetting"] | Refused {
  const thresholdMinor = minorOf(text(input, "threshold"));
  const quotesRequired = wholeOf(text(input, "quotes"));
  if (thresholdMinor === null || quotesRequired === null || !DAY.test(text(input, "from"))) return { refused: "Посочете прага в евро, броя оферти и от кой ден." };
  return { thresholdMinor, quotesRequired, effectiveFrom: text(input, "from") };
}

// Rule: PM-MNT-014
export function slaOf(input: Input): Schemas["RecordDefectSla"] | Refused {
  const urgency = chosenIn(URGENCY, input.urgency);
  const days = wholeOf(text(input, "days"));
  if (!urgency || days === null || !DAY.test(text(input, "from"))) return { refused: "Изберете класа, дните и от кой ден важи." };
  return { urgency, days, effectiveFrom: text(input, "from") };
}

// Rule: PM-MNT-014
export function triageOf(input: Input): Schemas["TriageDefect"] | Refused {
  const urgency = chosenIn(URGENCY, input.urgency);
  return urgency ? { urgency } : { refused: "Изберете класа на спешност." };
}

// Rule: PM-MNT-001, PM-MNT-014
export function conversionOf(input: Input): Schemas["ConvertDefect"] | Refused {
  const workClass = chosenIn(CLASS, input.workClass);
  return workClass ? { workClass } : { refused: "Изберете класа на ремонта." };
}

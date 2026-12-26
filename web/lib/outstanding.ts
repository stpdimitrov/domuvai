/**
 * What is still ahead of a new owner beside the decisions that bind them (WEB-130): the repair plan in force and the
 * works not yet completed, as lines. Pure: tested on Node's own runner. The version in force and each order's state are
 * the API's. The API does not say which of the plan's items are done, so every item of that version is kept, past
 * years too. No payee, party or actor is carried over.
 */
import { CLASS, STATUS } from "./maintenance.ts";
import { eur } from "./money.ts";
import { WORKS, WORKS_CLASS } from "./repairAccess.ts";
import { dayOf } from "./registers.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];

/** The plan version the API says is in force, its items by year; null when it names none. */
// Rule: PM-ORG-012
export function planLines(standing: S["RepairPlanStanding"]) {
  const version = standing.versions.find((v) => v.version === standing.inForce);
  if (!version) return null;
  return {
    title: `Редакция ${version.version}, ${version.fromYear}–${version.toYear} г., приета на ${dayOf(version.adoptedOn)}`,
    items: [...version.items].sort((a, b) => a.plannedYear - b.plannedYear || a.seq - b.seq).map((i) => ({
      key: i.seq, text: `${i.plannedYear} г. · ${i.commonPart} — ${WORKS[i.works]}, ${WORKS_CLASS[i.worksClass]}, ${eur(i.estimateMinor)}`,
    })),
  };
}

/** Every work order not yet completed — one escalated or under warranty is still open. */
// Rule: PM-ORG-012
export const openWorks = (orders: S["WorkOrder"][]) =>
  orders.filter((o) => o.status !== "COMPLETED").map((o) => ({
    id: o.workOrderId, text: o.description, state: `${CLASS[o.workClass]} · ${STATUS[o.status]} · заявена на ${dayOf(o.raisedOn)}`,
  }));

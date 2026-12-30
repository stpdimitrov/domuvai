/**
 * What the console says of the entrance's ЗМДТ statement of users, its container applications and its arrears notice
 * (WEB-114), and what its two forms send. Pure: types only, so it is tested on Node's own runner. The due day, the
 * decisions in force, the figures and what may be posted are the API's; the web decides none of them.
 */
import type { components } from "./api/schema.d.ts";

type Schemas = components["schemas"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

export const dayOf = (iso: string) => iso.split("-").reverse().join(".");

/** The decisions a form may offer: those the API says are in force, in its order, each with its day and its words. */
// Rule: PM-REG-006, PM-REG-007
export function offersOf(decisions: Schemas["BindingDecision"][]) {
  return decisions.filter((d) => d.inForce).map((d) => ({ id: d.id, label: `${dayOf(d.decidedOn)} — ${d.text}` }));
}

/** The decision a record cites, in its words — or its id where the history does not list it. */
export function citedOf(decisions: Schemas["BindingDecision"][], id: string) {
  const found = decisions.find((d) => d.id === id);
  return found ? `${dayOf(found.decidedOn)} — ${found.text}` : id;
}

const chosen = (input: Record<string, string>) => {
  const id = (input.decision ?? "").trim();
  return UUID.test(id) ? id : null;
};

/** The statement as adopted: the year, the day the book is read as of and the decision. Whether they agree is the API's. */
// Rule: PM-REG-006
export function adoptionOf(input: Record<string, string>): Schemas["AdoptZmdtStatementRequest"] | { refused: string } {
  const decisionId = chosen(input);
  if (!decisionId) return { refused: "Изберете решението на общото събрание, с което е приета справката." };
  if (!/^[1-9]\d{3}$/.test(input.year ?? "")) return { refused: "Годината е с четири цифри." };
  if (!DAY.test(input.asOf ?? "")) return { refused: "Посочете деня, към който е съставена справката." };
  return { decisionId, year: Number(input.year), asOf: input.asOf };
}

/** A container application as filed: the decision that resolved it, how many containers and the day. */
// Rule: PM-REG-007
export function applicationOf(input: Record<string, string>): Schemas["FileContainerApplicationRequest"] | { refused: string } {
  const decisionId = chosen(input);
  if (!decisionId) return { refused: "Изберете решението на общото събрание за заявлението." };
  const containers = (input.containers ?? "").trim();
  if (!/^[1-9]\d{0,3}$/.test(containers)) return { refused: "Броят на контейнерите е цяло число, поне 1." };
  if (!DAY.test(input.submittedOn ?? "")) return { refused: "Посочете деня на подаване в общината." };
  return { decisionId, containers: Number(containers), submittedOn: input.submittedOn };
}

/** The municipality's acknowledgement: its reference and its day. */
// Rule: PM-REG-007
export function acknowledgementOf(input: Record<string, string>): Schemas["AcknowledgeContainerApplicationRequest"] | { refused: string } {
  const reference = (input.reference ?? "").trim();
  if (!reference) return { refused: "Въведете входящия номер от общината." };
  if (!DAY.test(input.acknowledgedOn ?? "")) return { refused: "Посочете деня на потвърждението от общината." };
  return { reference, acknowledgedOn: input.acknowledgedOn };
}

/** What may be posted: the units' designations, or why none is — never a name, never an amount (the answer has neither). */
// Rule: PM-DEBT-011
export function noticeOf(n: Schemas["ArrearsNotice"]) {
  const basis = n.houseRulesVersion == null
    ? "Няма действащ правилник за вътрешния ред"
    : `Правилник за вътрешния ред, версия ${n.houseRulesVersion}`;
  if (!n.unitsPermitted) return { permitted: false as const, basis, text: "Правилникът за вътрешния ред не позволява обявяване на обекти. Нищо не се поставя на входа." };
  return {
    permitted: true as const,
    basis,
    text: n.units.length === 0 ? "Няма обекти с неплатени задължения." : "Обекти с неплатени задължения",
    units: n.units,
  };
}

/**
 * Rule: PM-REG-006 — the year's due day as the screen says it: the day, or that none is held; the basis and the note as
 * served; and a hint to record the entrance's municipality, or null when the answer shows one is recorded. No read names
 * the code: it is known missing only when there is neither a day nor a code (the API's note), and unknown when the day
 * is the national one.
 */
// Rule: PM-REG-006
export function zmdtDueOf(task: { dueOn?: string | null; dueBasis?: string | null; dueNote?: string | null }) {
  const recorded = task.dueBasis?.startsWith("municipality ") || task.dueNote?.includes("no municipal deadline recorded for");
  const hint = recorded ? null : task.dueBasis
    ? "Срокът не е от наредба на общината на входа. Ако кодът на общината не е вписан, впишете го в книгата."
    : "Кодът на общината на входа не е вписан: впишете го в книгата.";
  return {
    day: task.dueOn ? dayOf(task.dueOn) : null,
    basis: task.dueBasis ?? null,
    note: task.dueNote ?? null,
    hint,
  };
}

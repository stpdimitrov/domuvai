/**
 * The compliance module's four reports on one entrance, as the console shows them (WEB-105): the documented deviations
 * (SYS-06), the penalty risk register (SYS-09), the records-of-processing register (SEC-05) and a filing task's packet
 * (REG-03). The web decides nothing: every state, sum, reason and basis is the API's, put into words. What the API
 * leaves open is said to be open — never filled in. Pure but for two pure helpers, so it is tested on Node's own runner.
 */
import { eur } from "./money.ts";
import { sofiaTime } from "./sofia.ts";

/** The fields read of the schema's `DeviationView`. */
export type Deviation = { id: string; module: string; precondition: string; act: string; actId: string; reason: string; recordedAt: string; recordedBy: string };

/**
 * Rule: PM-SYS-006 — every deviation the API lists, in its order (oldest first): the precondition passed over, the act it
 * let through, the reason as written, who recorded it and when, on Sofia's clock. Nothing is dropped and nothing summed:
 * an override is evidence, shown as such.
 */
// Rule: PM-SYS-006
export const deviationRows = (all: Deviation[]) =>
  all.map((d) => ({ key: d.id, precondition: d.precondition, act: `${d.act} · ${d.module}`, reason: d.reason, when: sofiaTime(d.recordedAt), by: d.recordedBy }));

/** The fields read of the schema's `ObligationRisk`. */
export type Risk = {
  ruleId: string; overdue: boolean; overdueSubjects: string[]; provisions: string[]; source: string;
  exposure: string; minMinor?: number; maxMinor?: number; rangeSources: string[]; note: string;
};

/** The page's own statement of PM-SYS-009's acceptance, beside the API's note on every row. */
export const RANGES_UNVERIFIED = "Размерите на глобите са конфигурация, а не потвърдена стойност: трябва да бъдат проверени преди употреба.";

/**
 * Rule: PM-SYS-009 — one row per obligation, in the API's order: whether it is overdue (and for what), the provisions it
 * maps to, and its exposure in words. A range is the law module's, in euros, with its sources (an unconfirmed one says
 * so); a range not yet sourced is awaiting its value — never a number the web picks; an obligation with no provision
 * mapped says that. The API's note rides on every row.
 */
// Rule: PM-SYS-009
export function riskRows(all: Risk[]) {
  return all.map((r) => {
    const exposure =
      r.exposure === "NOT_OVERDUE" ? "няма — задължението не е просрочено"
      : r.exposure === "UNMAPPED" ? "няма съпоставена санкционна разпоредба"
      : r.exposure === "AWAITING_VALUE" ? "размерът на глобата не е потвърден — чака източник"
      : r.exposure === "RANGE" && r.minMinor !== undefined && r.maxMinor !== undefined ? `от ${eur(r.minMinor)} до ${eur(r.maxMinor)}`
      : `неизвестна (${r.exposure})`;
    return {
      key: r.ruleId, rule: r.ruleId, overdue: r.overdue ? `просрочено: ${r.overdueSubjects.join("; ")}` : "не е просрочено",
      provisions: r.provisions.length ? r.provisions.join(", ") : "—", exposure, tone: r.exposure === "RANGE" || r.exposure === "AWAITING_VALUE" ? "crit" : "calm",
      sources: [r.source, ...r.rangeSources].filter(Boolean).join(" · "), note: r.note,
    };
  });
}

/** The fields read of the schema's `ProcessingRegister`. */
export type Register = { rule: string; basisQuestion: string; entries: { category: string; holds: string; purposes: { text: string; rules: string[]; legalBasis: string }[] }[] };

export const CATEGORY: Record<string, string> = {
  BOOK_ENTRIES: "Вписвания в книгата", OCCUPANTS: "Обитатели", LOGINS: "Входове в системата", MANAGEMENT_BODIES: "Органи на управление",
  VOTES_AND_PROXIES: "Гласове и пълномощни", PAYMENTS: "Плащания", DOCUMENTS: "Документи", ACCESS_AUDIT: "Дневник на достъпа",
};

/**
 * Rule: PM-SEC-005 — category ↔ purpose ↔ legal basis, one line per purpose, each purpose under its category. A basis the
 * API holds as PENDING_COUNSEL is said to await counsel on the question the API names — never filled in by the web.
 * A category with no purpose is shown, and said to have none.
 */
// Rule: PM-SEC-005
export function registerRows(r: Register) {
  return r.entries.flatMap((e) => {
    const category = CATEGORY[e.category] ?? e.category;
    if (e.purposes.length === 0) return [{ key: e.category, category, holds: e.holds, purpose: "няма записана цел", rules: "—", basis: "—", pending: true }];
    return e.purposes.map((p, i) => ({
      key: `${e.category}-${i}`, category, holds: e.holds, purpose: p.text, rules: p.rules.join(", "),
      basis: p.legalBasis === "PENDING_COUNSEL" ? `очаква становище на юрист (${r.basisQuestion})` : p.legalBasis,
      pending: p.legalBasis === "PENDING_COUNSEL",
    }));
  });
}

/** The fields read of the schema's `FilingPacket`. */
export type Packet = { complete: boolean; legalDate: string; items: { element: string; present: boolean; missing?: string; notCheckable?: string }[] };

/** The five elements of the municipal filing (чл. 47е ал. 1 ЗУЕС), in the order the rule lists them. */
export const ELEMENT: Record<string, string> = {
  BUILDING_IDENTIFIER: "Идентификатор на сградата",
  FORM_OF_MANAGEMENT: "Форма на управление",
  BODY_MEMBERS_AND_CONTACTS: "Членове на органа и контакти",
  REPAIR_FUND_CONTRIBUTION: "Вноска във фонд „Ремонт и обновяване“",
  CERTIFIED_PROTOCOL: "Заверено копие от протокола",
};

/**
 * Rule: PM-REG-003 — each of the five elements, present or missing with the API's reason, and what the API cannot check.
 * An element the API did not return is missing, said so; the packet is complete only when the API says it is and no
 * element is missing — the strictest reading.
 */
// Rule: PM-REG-003
export function packetRows(p: Packet) {
  const rows = Object.keys(ELEMENT).map((element) => {
    const item = p.items.find((i) => i.element === element);
    return {
      key: element, label: ELEMENT[element], present: item?.present === true,
      state: !item ? "липсва — API не го върна" : item.present ? "налице" : `липсва: ${item.missing ?? "без посочена причина"}`,
      notCheckable: item?.notCheckable,
    };
  });
  const extra = p.items.filter((i) => !(i.element in ELEMENT)).map((i) => ({
    key: i.element, label: i.element, present: i.present, state: i.present ? "налице" : `липсва: ${i.missing ?? "без посочена причина"}`, notCheckable: i.notCheckable,
  }));
  const all = [...rows, ...extra];
  return { rows: all, complete: p.complete && all.every((r) => r.present) };
}

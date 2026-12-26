/**
 * The association's BULSTAT, the firm's contract and the professional manager's liability insurance on the mandates page
 * (WEB-106). Pure, so it is tested on Node's own runner. Whether a code is a BULSTAT,
 * the contract's cap, whether a term runs past it and whether cover has a gap are the API's: the web holds no number,
 * counts no day — it sends what was typed and shows what the API answers, in its words.
 */
import { refused, undoneBy } from "./refusal.ts";
import { comingLine, lengthIn, termLine } from "./terms.ts";
import type { components } from "./api/schema.d.ts";

type PmStanding = components["schemas"]["PmRegistrationStanding"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const typed = <T extends Record<string, string>>(t: T) => Object.fromEntries(Object.entries(t).map(([k, v]) => [k, v.trim()]).filter(([, v]) => v !== "")) as Partial<T>;
const date = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The request's `RecordAssociationBulstat`, as typed: the code, the day of registration and the registering authority's
 * reference. A field left empty is not sent, so the API refuses it in its words; the code's check digit is the API's.
 */
// Rule: PM-REG-005
export const bulstatOf = (t: { code: string; registeredOn: string; authorityRef: string }) => typed(t);

/** A 409 naming PM-REG-005 is an entrance with no agreement yet; anything else is said as every write is. */
// Rule: PM-REG-005
export function bulstatRefused(answer: Parameters<typeof undoneBy>[0]): string {
  const rule = (answer.error as { rule?: unknown } | undefined)?.rule;
  if (answer.response.status === 409 && rule === "PM-REG-005")
    return `Първо се вписва споразумението на сдружението, после неговият БУЛСТАТ — нищо не е записано. (${refused(answer).message})`;
  return undoneBy(answer, "впишете БУЛСТАТ на сдружението");
}

/** What the page says of the association's BULSTAT: as stored, and whether it can apply for a grant — the API's verdict. */
// Rule: PM-REG-005
export function bulstatLine(a: { bulstat?: { code: string; registeredOn: string; authorityRef: string }; applicantEligible: boolean; applicantIneligibleReason?: string }): string {
  const held = a.bulstat ? `БУЛСТАТ ${a.bulstat.code} · вписан на ${date(a.bulstat.registeredOn)} · ${a.bulstat.authorityRef}` : "Няма вписан БУЛСТАТ";
  const grant = a.applicantEligible ? "може да кандидатства за финансиране" : `не може да кандидатства за финансиране${a.applicantIneligibleReason ? `: ${a.applicantIneligibleReason}` : ""}`;
  return `${held} · ${grant}`;
}

type Warning = { rule: string; message: string };
type Contract = { on: string; mandateId?: string; validFrom?: string; validTo?: string; maxTermMonths?: number; warnings: Warning[]; renewal?: string };

/**
 * The firm's contract as the API reads it: none in force that day, or its first and last day, the cap in force on its
 * first day as the API gives it, the API's warnings in its words, and its note that nothing renews automatically.
 */
// Rule: PM-PMC-006
export function contractShown(c: Contract): { none: string } | { term: string; cap?: string; warnings: string[]; renewal: string } {
  if (!c.mandateId || !c.validFrom || !c.validTo) return { none: `Към ${date(c.on)} няма договор на фирма в сила.` };
  return {
    term: `Договор от ${date(c.validFrom)} до ${date(c.validTo)} · мандат ${c.mandateId}`,
    ...(c.maxTermMonths !== undefined && { cap: `Най-дълъг срок към началото му: ${c.maxTermMonths} месеца — по-дълъг се брои само дотам (чл. 19 ал. 8 ЗУЕС, непотвърдено)` }),
    warnings: c.warnings.map((w) => `${w.rule}: ${w.message}`),
    renewal: `Автоматично подновяване: клаузата е нищожна и не се прилага${c.renewal ? ` (${c.renewal})` : ""}`,
  };
}

/**
 * The renewal of the firm's valid register entry (WEB-124, WEB-126, Rule: PM-PMC-002), as the API serves it: the last
 * day the entry is valid, the last day to apply, the reminder stage the renewal is in, the term in force and the
 * ordinance's coming one. No day is counted here. No valid entry is no lines — the dashboard's banner says that
 * (PM-PMC-001).
 */
// Rule: PM-PMC-002
export function renewalNote(s: Pick<PmStanding, "pmRegistration" | "entry" | "renewal">): string[] | null {
  if (s.pmRegistration !== "VALID" || !s.entry) return null;
  const r = s.renewal;
  return [
    `Вписване № ${s.entry.registerNo}, валидно до ${date(s.entry.validUntil)}.`,
    ...(r?.lastDay ? [`Подновяването се заявява най-късно на ${date(r.lastDay)}${!r.term && r.coming ? " — денят е броен по предстоящия срок (по-строгият прочит)" : ""}.`] : []),
    ...(r?.reminderDays != null ? [`Напомняне за подновяване: етап ${lengthIn(r.reminderDays, "DAYS")} преди ${r.lastDay ? "последния ден за заявяване" : "изтичането"}.`] : []),
    ...(r?.term ? [`Срок за заявяване преди изтичането: ${termLine(r.term)}`] : []),
    ...(r?.coming ? [comingLine(r.coming)] : []),
  ];
}

/** The request's `RecordPmInsurance`, as typed, and the firm's mandate it goes on. */
export type NewPolicy = { mandateId: string; body: { insurer?: string; policyNo?: string; coverFrom?: string; coverTo?: string; concludedOn?: string; submittedOn?: string; supersedes?: string } };

/**
 * A policy as typed: the firm's mandate by its id; insurer, number, cover from and to, the day concluded and the day
 * submitted (optional). Only the ids are checked here; the days' order and the deadlines are the API's.
 */
// Rule: PM-PMC-003
export function policyOf(t: { mandate: string; insurer: string; policyNo: string; coverFrom: string; coverTo: string; concludedOn: string; submittedOn: string; supersedes: string }): NewPolicy | { refused: string } {
  const mandateId = t.mandate.trim();
  if (!UUID.test(mandateId)) return { refused: "Посочете номера на мандата на управителя, във вида, в който го дава системата." };
  const { mandate: _, ...rest } = t;
  const body = typed(rest);
  if (body.supersedes && !UUID.test(body.supersedes)) return { refused: "„Заменя полица“ е номер на запис, във вида, в който го дава системата." };
  return { mandateId, body };
}

// Rule: PM-PMC-003
export const policyRefused = (answer: Parameters<typeof undoneBy>[0]): string => undoneBy(answer, "впишете застраховката на управителя");

const BREACH: Record<string, string> = { GAP: "прекъсване на покритието", LATE_CONCLUSION: "сключена след срока", LATE_SUBMISSION: "представена след срока" };
type Standing = { on: string; status: string; breaches: string[]; policies: { policyId: string; insurer: string; policyNo: string; coverFrom: string; coverTo: string; concludedOn: string; submittedOn?: string }[] };

/** The insurance standing as the API judges it: COMPLIANT or NON_COMPLIANT, each breach named, each policy as stored. */
// Rule: PM-PMC-003
export function insuranceShown(s: Standing): { status: string; compliant: boolean; policies: string[] } {
  const compliant = s.status === "COMPLIANT";
  const why = s.breaches.map((b) => BREACH[b] ?? b).join(", ");
  return {
    compliant,
    status: compliant ? `Застраховката е редовна към ${date(s.on)}` : `Фирмата е в нарушение (NON_COMPLIANT) към ${date(s.on)}${why ? `: ${why}` : ""}`,
    policies: s.policies.map((p) => `${p.insurer} · полица ${p.policyNo} · покритие ${date(p.coverFrom)} – ${date(p.coverTo)} · сключена ${date(p.concludedOn)}${p.submittedOn ? ` · представена ${date(p.submittedOn)}` : " · непредставена"} · запис ${p.policyId}`),
  };
}

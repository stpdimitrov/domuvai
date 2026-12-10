/**
 * Mandates recorded and ended (WEB-49), and logins tied to a party and untied (WEB-49b). Pure: no import but `refusal`, so it is
 * tested on Node's own runner. How long a mandate may run (PM-GOV-004), when an election is due (PM-GOV-005) and who may
 * administer any of it (PM-SEC-001) are the API's: the web types no term, does no date arithmetic and gates nothing —
 * it sends the form as typed and shows the API's answer in its words.
 */
import { undoneBy } from "./refusal.ts";

/**
 * The offices a mandate may be recorded for — the closed list `RECORDED` (`OFFICES` + `FIRM`) in `MandateAdministration.kt`
 * (the spec gives `RecordMandate.body` as a bare string, so the list is read from the code, not invented here). Anything
 * else is the API's 400. `PMC` is the professional manager's own mandate (WEB-96, Rule: PM-GOV-010).
 */
export const OFFICE: Record<string, string> = { BM: "управител", MB: "член на управителния съвет", CTL: "контрольор", CSH: "касиер", PMC: "професионален управител" };

/** The professional manager's office: its mandate alone rests on a delegation decision (Rule: PM-PMC-004). */
export const FIRM = "PMC";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

/** The request's `RecordMandate`, as typed. */
export type NewMandate = { body: string; partyId: string; protocolRef: string; validFrom: string; validTo: string; chair?: boolean; delegationDecisionId?: string };

/**
 * Rule: PM-GOV-004 — a mandate as typed: the office, the person, the protocol that gave it, and its first day and the day
 * it runs up to. Whether it exceeds the statutory term, and what it succeeds, are the API's (its 400 in its words); the web
 * checks that what was typed is an id and two days.
 * Rule: PM-FUND-004 — the chair mark goes only with a board member's mandate; for any other office it is left off, and
 * the API's 400 stays the guard. One chair in force at a time is the API's 409.
 * Rule: PM-GOV-010, PM-PMC-004 — the professional manager's mandate rests on the general assembly's decision delegating the
 * executive powers to it: its id is required for that office and sent with it alone. Whether it is a passed decision of the
 * delegation item in this entrance — and the majority it needed — is the API's (its 409, see [recordRefused]); the web holds no number.
 */
// Rule: PM-GOV-004, PM-FUND-004, PM-GOV-010, PM-PMC-004
export function mandateOf(t: { body: string; party: string; protocolRef: string; validFrom: string; validTo: string; chair?: boolean; delegation?: string }): NewMandate | { refused: string } {
  const [body, partyId, protocolRef, validFrom, validTo] = [t.body.trim(), t.party.trim(), t.protocolRef.trim(), t.validFrom.trim(), t.validTo.trim()];
  if (!Object.hasOwn(OFFICE, body)) return { refused: body ? `„${body}“ не е длъжност, за която се вписва мандат.` : "Изберете длъжността." };
  if (!UUID.test(partyId)) return { refused: "Посочете номера на лицето, във вида, в който го дава системата." };
  if (!protocolRef) return { refused: "Посочете протокола, с който е даден мандатът." };
  if (!DAY.test(validFrom) || !DAY.test(validTo)) return { refused: "Посочете първия ден на мандата и деня, до който важи, като дати." };
  const delegationDecisionId = (t.delegation ?? "").trim();
  if (body === FIRM && !delegationDecisionId) return { refused: "Посочете номера на решението на общото събрание, с което управлението е възложено на професионалния управител." };
  return { body, partyId, protocolRef, validFrom, validTo, ...(body === "MB" && t.chair && { chair: true }), ...(body === FIRM && { delegationDecisionId }) };
}

/** The request's `ElectBoard`, as typed. */
export type NewBoard = { members: string[]; chair?: string; protocolRef: string; validFrom: string; validTo: string };

/**
 * Rule: PM-GOV-003 — a management board elected as one act, as typed: the members' ids (apart by lines, spaces, commas or
 * semicolons), at most one chair's id, the term and the protocol. How many a board may have is the API's alone (its 400 in
 * its words): the web counts no member and holds no number — whatever was named is sent, none and the same one twice too.
 * Rule: PM-FUND-004 — one chair field, so one chair at most; whether the chair is among the members is the API's to say.
 */
// Rule: PM-GOV-003, PM-FUND-004
export function boardOf(t: { members: string; chair: string; protocolRef: string; validFrom: string; validTo: string }): NewBoard | { refused: string } {
  const members = t.members.split(/[\s,;]+/).filter(Boolean);
  const [chair, protocolRef, validFrom, validTo] = [t.chair.trim(), t.protocolRef.trim(), t.validFrom.trim(), t.validTo.trim()];
  const bad = members.find((m) => !UUID.test(m));
  if (bad) return { refused: `„${bad}“ не е номер на лице във вида, в който го дава системата.` };
  if (chair && !UUID.test(chair)) return { refused: "За председател посочете номера на едно лице, във вида, в който го дава системата." };
  if (!protocolRef) return { refused: "Посочете протокола, с който е избран управителният съвет." };
  if (!DAY.test(validFrom) || !DAY.test(validTo)) return { refused: "Посочете първия ден на мандата и деня, до който важи, като дати." };
  return { members, ...(chair && { chair }), protocolRef, validFrom, validTo };
}

/** Rule: PM-FUND-004 — the words beside a standing mandate: said only where the API marks the board's chair, inferred from nothing else. */
// Rule: PM-FUND-004
export const chairWords = (m: { chair?: boolean }): string => (m.chair === true ? "председател на УС" : "");

/** Rule: PM-GOV-004 — the day a mandate ended, once, and the protocol or act that ended it; the mandate is found by its id. */
// Rule: PM-GOV-004
export function endingOf(t: { mandate: string; on: string; protocolRef: string }): { mandateId: string; on: string; protocolRef: string } | { refused: string } {
  const [mandateId, on, protocolRef] = [t.mandate.trim(), t.on.trim(), t.protocolRef.trim()];
  if (!UUID.test(mandateId)) return { refused: "Посочете номера на мандата, във вида, в който го дава системата." };
  if (!DAY.test(on)) return { refused: on ? `„${on}“ не е дата.` : "Посочете деня, в който мандатът е приключил." };
  if (!protocolRef) return { refused: "Посочете протокола или акта, с който мандатът е приключил." };
  return { mandateId, on, protocolRef };
}

/** The request's `TieLogin`, as typed. */
export type NewTie = { partyId: string; subject: string };

/**
 * Rule: PM-SEC-001 — a login tied to a party, as typed: the party's id and the login's subject. Whether the login or the party
 * is already tied, and whether the login is the administrator's own, are the API's (its 409 and 400 in its words).
 */
// Rule: PM-SEC-001
export function tieOf(t: { party: string; subject: string }): NewTie | { refused: string } {
  const [partyId, subject] = [t.party.trim(), t.subject.trim()];
  if (!UUID.test(partyId)) return { refused: "Посочете номера на лицето, във вида, в който го дава системата." };
  if (!subject) return { refused: "Посочете входа (субекта), който се свързва." };
  return { partyId, subject };
}

/** Rule: PM-SEC-001 — a login untied: its subject, and its issuer only when one was typed (a changed issuer URL leaves logins under the old one). */
// Rule: PM-SEC-001
export function untieOf(t: { issuer: string; subject: string }): { subject: string; issuer?: string } | { refused: string } {
  const [issuer, subject] = [t.issuer.trim(), t.subject.trim()];
  if (!subject) return { refused: "Посочете входа (субекта), който се развързва." };
  return issuer ? { subject, issuer } : { subject };
}

type Answer = { error?: unknown; response: { status: number } };

/** Rule: PM-SEC-001 — only the deployment's administrator records or ends a mandate, ties or unties a login: anybody else is the API's 403, in its words, nothing said to be done. */
/**
 * Rule: PM-PMC-004 — the professional manager's mandate refused for its decision (the API's 409 naming the rule) is said in
 * plain words, then in the API's: nothing is recorded until it cites a passed decision of this entrance's assembly.
 */
// Rule: PM-SEC-001, PM-PMC-004
export const recordRefused = (answer: Answer): string => {
  const rule = typeof answer.error === "object" && answer.error !== null ? (answer.error as { rule?: unknown }).rule : undefined;
  const said = undoneBy(answer, "впишете мандат");
  return answer.response.status === 409 && rule === "PM-PMC-004"
    ? `Мандатът на професионалния управител не е вписан: посоченото решение не е прието решение на общото събрание на този вход за възлагане на управлението. ${said}`
    : said;
};
// Rule: PM-SEC-001
export const boardRefused = (answer: Answer): string => undoneBy(answer, "впишете управителен съвет");
// Rule: PM-SEC-001
export const endRefused = (answer: Answer): string => undoneBy(answer, "приключите мандат");
// Rule: PM-SEC-001
export const tieRefused = (answer: Answer): string => undoneBy(answer, "свържете вход с лице");
// Rule: PM-SEC-001
export const untieRefused = (answer: Answer): string => undoneBy(answer, "развържете вход");

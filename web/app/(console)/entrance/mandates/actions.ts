"use server";

import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { reach } from "@/lib/console";
import { boardOf, boardRefused, endingOf, endRefused, mandateOf, recordRefused, tieOf, tieRefused, untieOf, untieRefused } from "@/lib/mandate";
import { unknownOutcome } from "@/lib/refusal";
import { refusalOf, refusalRefused } from "@/lib/serviceRefusal";
import { entryOf, entryRefused } from "@/lib/pmRegistration";
import { associationOf, associationRefused } from "@/lib/association";
import { contractOf, contractRefused } from "@/lib/managementContract";
import { bulstatOf, bulstatRefused, policyOf, policyRefused } from "@/lib/firmRecords";

/** What a form here holds after a submission: the API's refusal in its words, the form as typed, and what the API did. */
export type MandateState<T = never> = { refused?: string; values?: Record<string, string>; done?: T };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
const fields = (form: FormData, names: string[]) => Object.fromEntries(names.map((n) => [n, text(form, n)]));

/**
 * A mandate recorded from its protocol (WEB-49). Rule: PM-GOV-004 — its term, and the mandates it succeeds, are the API's;
 * only the deployment's administrator may (Rule: PM-SEC-001): anybody else is shown the API's refusal, the form kept.
 * Rule: PM-FUND-004 — the chair mark is sent with a board member's mandate; a second chair is the API's 409, in its words.
 * Rule: PM-GOV-010, PM-PMC-004 — the professional manager's mandate is sent with the delegation decision it rests on; a
 * decision that is not a passed one of this entrance is the API's 409, said in plain words.
 */
// Rule: PM-GOV-004, PM-FUND-004, PM-SEC-001, PM-GOV-010, PM-PMC-004
export async function record(_: MandateState<{ mandateId: string; succeeded: string[] }>, form: FormData): Promise<MandateState<{ mandateId: string; succeeded: string[] }>> {
  const values = fields(form, ["entrance", "body", "party", "protocolRef", "validFrom", "validTo", "chair", "delegation"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = mandateOf({ body: values.body, party: values.party, protocolRef: values.protocolRef, validFrom: values.validFrom, validTo: values.validTo, chair: values.chair === "on", delegation: values.delegation });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordMandate"] = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates", { params: { path: { entranceId: values.entrance } }, body }));
  // no answer: the mandate may be recorded — sent again it would be recorded twice
  if (!answer) return { values, refused: unknownOutcome("вписването на мандата") };
  if (!answer.data) return { values, refused: recordRefused(answer) };
  return { done: { mandateId: answer.data.mandateId, succeeded: answer.data.succeeded } };
}

/**
 * A management board elected as one act (WEB-71). Rule: PM-GOV-003 — the board's size is the API's: its 400 is shown in its
 * words, led by the rule, and nothing is said to be recorded; so are an untitled member (PM-GOV-006), a second chair
 * (PM-FUND-004) and anybody but the administrator (PM-SEC-001).
 */
// Rule: PM-GOV-003, PM-GOV-006, PM-FUND-004, PM-SEC-001
export async function elect(_: MandateState<{ mandateIds: string[]; succeeded: string[] }>, form: FormData): Promise<MandateState<{ mandateIds: string[]; succeeded: string[] }>> {
  const values = fields(form, ["entrance", "members", "chair", "protocolRef", "validFrom", "validTo"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = boardOf({ members: values.members, chair: values.chair, protocolRef: values.protocolRef, validFrom: values.validFrom, validTo: values.validTo });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["ElectBoard"] = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/board", { params: { path: { entranceId: values.entrance } }, body }));
  if (!answer) return { values, refused: unknownOutcome("вписването на управителния съвет") };
  if (!answer.data) return { values, refused: boardRefused(answer) };
  return { done: { mandateIds: answer.data.mandateIds, succeeded: answer.data.succeeded } };
}

/** A mandate's end recorded (WEB-49): the day it ended, once, and the protocol — the API's rules (Rule: PM-GOV-004, PM-SEC-001) in its words. */
// Rule: PM-GOV-004, PM-SEC-001
export async function end(_: MandateState<{ mandateId: string; on: string }>, form: FormData): Promise<MandateState<{ mandateId: string; on: string }>> {
  const values = fields(form, ["entrance", "mandate", "on", "protocolRef"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const ending = endingOf({ mandate: values.mandate, on: values.on, protocolRef: values.protocolRef });
  if ("refused" in ending) return { values, refused: ending.refused };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/end", {
    params: { path: { entranceId: values.entrance, mandateId: ending.mandateId } }, body: { on: ending.on, protocolRef: ending.protocolRef },
  }));
  if (!answer) return { values, refused: unknownOutcome("приключването на мандата") };
  if (!answer.data) return { values, refused: endRefused(answer) };
  return { done: { mandateId: answer.data.mandateId, on: answer.data.on } };
}

/**
 * A login tied to a party (WEB-49b). Rule: PM-SEC-001 — only the deployment's administrator may; a login or a party already
 * tied, and the administrator's own login, are the API's refusals (409, 400) in its words, the form kept.
 */
// Rule: PM-SEC-001
export async function tie(_: MandateState<{ partyId: string; subject: string }>, form: FormData): Promise<MandateState<{ partyId: string; subject: string }>> {
  const values = fields(form, ["party", "subject"]);
  const body = tieOf({ party: values.party, subject: values.subject });
  if ("refused" in body) return { values, refused: body.refused };
  const answer = await reach(() => api.POST("/api/identity/logins", { body }));
  // no answer: the login may be tied — sent again it would be refused as already tied
  if (!answer) return { values, refused: unknownOutcome("свързването на входа") };
  if (!answer.data) return { values, refused: tieRefused(answer) };
  return { done: { partyId: answer.data.partyId, subject: answer.data.subject } };
}

/** A login untied (WEB-49b): one tied to none answers "nothing done" (200, `untied: false`) — said so, not said to be undone. Rule: PM-SEC-001. */
// Rule: PM-SEC-001
export async function untie(_: MandateState<{ untied: boolean; subject: string }>, form: FormData): Promise<MandateState<{ untied: boolean; subject: string }>> {
  const values = fields(form, ["issuer", "subject"]);
  const body = untieOf({ issuer: values.issuer, subject: values.subject });
  if ("refused" in body) return { values, refused: body.refused };
  const answer = await reach(() => api.POST("/api/identity/logins/untie", { body }));
  if (!answer) return { values, refused: unknownOutcome("развързването на входа") };
  if (!answer.data) return { values, refused: untieRefused(answer) };
  return { done: { untied: answer.data.untied, subject: body.subject } };
}

/**
 * A refusal to serve on the board recorded from its protocol (WEB-85). Rule: PM-GOV-009 — only on a statutory ground: the
 * ground is required and one of the two codes, or nothing is sent; the API's 400 stays the guard. Only the deployment's
 * administrator may (Rule: PM-SEC-001): anybody else is shown the API's refusal, the form kept.
 */
// Rule: PM-GOV-009, PM-SEC-001
export async function refuse(_: MandateState<{ refusalId: string; on: string }>, form: FormData): Promise<MandateState<{ refusalId: string; on: string }>> {
  const values = fields(form, ["entrance", "party", "on", "protocolRef", "reason"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = refusalOf({ party: values.party, on: values.on, protocolRef: values.protocolRef, reason: values.reason });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordRefusal"] = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/refusals", { params: { path: { entranceId: values.entrance } }, body }));
  // no answer: the refusal may be recorded — sent again it would be recorded twice
  if (!answer) return { values, refused: unknownOutcome("вписването на отказа") };
  if (!answer.data) return { values, refused: refusalRefused(answer) };
  return { done: { refusalId: answer.data.refusalId, on: answer.data.on } };
}

/**
 * The professional manager's entry in the register kept in the ЕИСЕС, recorded on the firm's own mandate (WEB-95).
 * Rule: PM-PMC-001 — the trader's ЕИК, the registration number and its last valid day; another office's mandate is the
 * API's 400 naming the rule, in its words. Only the deployment's administrator may (Rule: PM-SEC-001).
 */
// Rule: PM-PMC-001, PM-SEC-001
export async function register(_: MandateState<{ entryId: string; registerNo: string; validUntil: string }>, form: FormData): Promise<MandateState<{ entryId: string; registerNo: string; validUntil: string }>> {
  const values = fields(form, ["entrance", "mandate", "traderEik", "registerNo", "validUntil"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = entryOf({ mandate: values.mandate, traderEik: values.traderEik, registerNo: values.registerNo, validUntil: values.validUntil });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordPmRegistration"] = typed.body;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/pm-registration", {
    params: { path: { entranceId: values.entrance, mandateId: typed.mandateId } }, body,
  }));
  // no answer: the entry may be recorded — sent again it would be a second entry
  if (!answer) return { values, refused: unknownOutcome("вписването в регистъра") };
  if (!answer.data) return { values, refused: entryRefused(answer) };
  return { done: { entryId: answer.data.entryId, registerNo: answer.data.registerNo, validUntil: answer.data.validUntil } };
}

/**
 * The owners' association's founding agreement (WEB-100). Rule: PM-GOV-013 — its name, seat, purpose, decision-making order
 * and bodies; Rule: PM-GOV-011 — its founders, whose share against the threshold is the API's (422, said plainly). An
 * agreement already recorded, or an entrance no association manages, is its 409. Only the administrator may (PM-SEC-001).
 */
// Rule: PM-GOV-011, PM-GOV-013, PM-SEC-001
export async function found(_: MandateState<{ agreementId: string; foundersPct: number }>, form: FormData): Promise<MandateState<{ agreementId: string; foundersPct: number }>> {
  const values = fields(form, ["entrance", "name", "seat", "purpose", "decisionOrder", "agreedOn", "bodies", "founders"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = associationOf({ name: values.name, seat: values.seat, purpose: values.purpose, decisionOrder: values.decisionOrder, agreedOn: values.agreedOn, bodies: values.bodies, founders: values.founders });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordAssociation"] = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/association", { params: { path: { entranceId: values.entrance } }, body }));
  // no answer: the agreement may be recorded — the API refuses a second, so look before sending again
  if (!answer) return { values, refused: unknownOutcome("вписването на споразумението") };
  if (!answer.data) return { values, refused: associationRefused(answer) };
  return { done: { agreementId: answer.data.agreementId, foundersPct: answer.data.foundersPct } };
}

/**
 * A closed complex's management contract (WEB-100). Rule: PM-ORG-006 — the notary deed, its day and the stored document,
 * superseding the latest record; Rule: PM-ORG-007 — the Registry Agency's entry reference and day. Not a closed complex,
 * or a stale supersede, is the API's 409, said plainly. Only the administrator may (PM-SEC-001).
 */
// Rule: PM-ORG-006, PM-ORG-007, PM-SEC-001
export async function contract(_: MandateState<{ id: string; registered: boolean }>, form: FormData): Promise<MandateState<{ id: string; registered: boolean }>> {
  const values = fields(form, ["entrance", "notaryDeed", "deedDate", "entryReference", "entryDate", "document", "supersedes"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = contractOf({ notaryDeed: values.notaryDeed, deedDate: values.deedDate, entryReference: values.entryReference, entryDate: values.entryDate, document: values.document, supersedes: values.supersedes });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordManagementContractRequest"] = typed;
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/management-contracts", { params: { path: { entranceId: values.entrance } }, body }));
  // no answer: the record may be stored — a second would name a stale supersede, so look before sending again
  if (!answer) return { values, refused: unknownOutcome("вписването на договора") };
  if (!answer.data) return { values, refused: contractRefused(answer) };
  return { done: { id: answer.data.id, registered: Boolean(answer.data.entryReference) } };
}

/**
 * The association's BULSTAT registration (WEB-106). Rule: PM-REG-005 — the code, the day of registration and the registering
 * authority's reference, kept with the association; a code that is not a BULSTAT is the API's 400, an entrance with no
 * agreement its 409, both in its words. Only the administrator may (PM-SEC-001).
 */
// Rule: PM-REG-005, PM-SEC-001
export async function bulstat(_: MandateState<{ code: string; registeredOn: string }>, form: FormData): Promise<MandateState<{ code: string; registeredOn: string }>> {
  const values = fields(form, ["entrance", "code", "registeredOn", "authorityRef"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const body: components["schemas"]["RecordAssociationBulstat"] = bulstatOf({ code: values.code, registeredOn: values.registeredOn, authorityRef: values.authorityRef });
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/association/bulstat", { params: { path: { entranceId: values.entrance } }, body }));
  // no answer: the registration may be recorded — look before sending again
  if (!answer) return { values, refused: unknownOutcome("вписването на БУЛСТАТ") };
  if (!answer.data) return { values, refused: bulstatRefused(answer) };
  return { done: { code: answer.data.code, registeredOn: answer.data.registeredOn } };
}

/**
 * The professional manager's liability insurance on the firm's own mandate (WEB-106). Rule: PM-PMC-003 — insurer, policy
 * number, cover from and to, the days concluded and submitted; the deadlines and any gap are the API's. Another office's
 * mandate is its 400 naming the rule. Only the administrator may (PM-SEC-001).
 */
// Rule: PM-PMC-003, PM-SEC-001
export async function insure(_: MandateState<{ policyId: string; policyNo: string }>, form: FormData): Promise<MandateState<{ policyId: string; policyNo: string }>> {
  const values = fields(form, ["entrance", "mandate", "insurer", "policyNo", "coverFrom", "coverTo", "concludedOn", "submittedOn", "supersedes"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = policyOf({ mandate: values.mandate, insurer: values.insurer, policyNo: values.policyNo, coverFrom: values.coverFrom, coverTo: values.coverTo, concludedOn: values.concludedOn, submittedOn: values.submittedOn, supersedes: values.supersedes });
  if ("refused" in typed) return { values, refused: typed.refused };
  const body: components["schemas"]["RecordPmInsurance"] = typed.body;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/pm-insurance", {
    params: { path: { entranceId: values.entrance, mandateId: typed.mandateId } }, body,
  }));
  // no answer: the policy may be recorded — sent again it would be a second record
  if (!answer) return { values, refused: unknownOutcome("вписването на застраховката") };
  if (!answer.data) return { values, refused: policyRefused(answer) };
  return { done: { policyId: answer.data.policyId, policyNo: answer.data.policyNo } };
}

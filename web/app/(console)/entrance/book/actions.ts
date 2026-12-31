"use server";

import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { bookRefused, purposeOf } from "@/lib/book";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { disclosureOf } from "@/lib/bookRecords";
import { occupantOf, occupantRefused, type OccupantInput } from "@/lib/temporaryOccupants";
import { rightsOf, rightsRefused, type RightsInput } from "@/lib/ownerUserRights";
import { contactEntered, contactOf, identifiersEntered, identifiersOf, particularsRefused } from "@/lib/filingParticulars";

/** What the form holds after a read: the form as typed, and the book, the log, or why neither is shown. */
export type BookState = {
  input?: { on: string; purpose: string };
  book?: Schemas["CondominiumBook"];
  log?: Schemas["BookAccessView"][];
  refused?: string;
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;

/**
 * The book read as of a date, or its access log (WEB-44). Rule: PM-BOOK-007 — each read carries the purpose the person
 * typed, and none is made without one; the API enters every read, served or refused. Rule: PM-BOOK-006, PM-SEC-001 —
 * who may read is the API's, its refusal shown in its words. A POST from the browser, so the purpose is in no page URL
 * nor the browser's history, and a reload is not a read made silently; the API takes it as a query parameter. Rule: PM-BOOK-001, PM-BOOK-002 — the book is returned as the API built it.
 */
// Rule: PM-BOOK-001, PM-BOOK-002, PM-BOOK-006, PM-BOOK-007, PM-SEC-001
export async function read(_: BookState, form: FormData): Promise<BookState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, what] = [text("entrance"), text("what")];
  const input = { on: text("on"), purpose: text("purpose") };
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  const given = purposeOf(input.purpose);
  if ("refused" in given) return { input, refused: given.refused };
  const { purpose } = given;
  if (what === "log") {
    const answer = await reach(() =>
      api.GET("/api/registry/entrances/{entranceId}/book/access-log", { params: { path: { entranceId }, query: { purpose } } }));
    return answer?.data ? { input, log: answer.data } : { input, refused: answer ? bookRefused(answer, "дневника на книгата") : "Бекендът не отговаря." };
  }
  if (input.on && !DAY.test(input.on)) return { input, refused: `„${input.on}“ не е дата.` };
  const answer = await reach(() =>
    api.GET("/api/registry/entrances/{entranceId}/book", { params: { path: { entranceId }, query: { purpose, ...(input.on && { on: input.on }) } } }));
  return answer?.data ? { input, book: answer.data } : { input, refused: answer ? bookRefused(answer, "книгата на етажната собственост") : "Бекендът не отговаря." };
}

/** What the temporary-occupant form holds after a submission: the form as typed, and the entry the API made, or why not. */
export type OccupantState = { input?: OccupantInput; entered?: string; refused?: string };

/**
 * A unit's temporary occupant entered in the book (WEB-77). Rule: PM-BOOK-002 — the name and the stay's days as typed;
 * a correction names the entry it replaces, never edits it. Whether the stay's days hold, and whether the corrected
 * entry is the unit's, are the API's. Rule: PM-BOOK-005, PM-SEC-001 — who may enter the book is the API's: a refusal is
 * shown in its words, the form kept, nothing said to be entered. The entry is read back through the book's own read.
 */
// Rule: PM-BOOK-002, PM-BOOK-005, PM-SEC-001
export async function occupy(_: OccupantState, form: FormData): Promise<OccupantState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, unitId] = [text("entrance"), text("unit")];
  const input = { unit: unitId, displayName: text("displayName"), from: text("from"), to: text("to"), corrects: text("corrects") };
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  if (!UUID.test(unitId)) return { input, refused: "Изберете обект." };
  const entry = occupantOf(input);
  if ("refused" in entry) return { input, refused: entry.refused };

  const answer = await reach(() =>
    api.POST("/api/registry/entrances/{entranceId}/units/{unitId}/temporary-occupants", { params: { path: { entranceId, unitId } }, body: entry.body }));
  // no answer: the entry may be made — the book says; sent again it would be entered twice
  if (!answer) return { input, refused: unknownOutcome("вписването на временния обитател") };
  // entered: the form is emptied, so the same entry is not sent twice by a second press
  return answer.data ? { entered: answer.data.entryId } : { input, refused: occupantRefused(answer) };
}

/** What the owner–user rights form holds after a submission: the form as typed, and the entry the API made, or why not. */
export type RightsState = { input?: RightsInput; entered?: string; refused?: string };

/**
 * Agreed owner–user rights entered in the book (WEB-79). Rule: PM-BOOK-002 — the two parties, the day and the terms as
 * chosen and typed; a correction names the entry it replaces, never edits it. Whether the parties are two and the
 * entrance's, and whether the corrected entry is the unit's, are the API's. Rule: PM-BOOK-005, PM-SEC-001 — who may
 * enter the book is the API's: a refusal is shown in its words, the form kept, nothing said to be entered.
 */
// Rule: PM-BOOK-002, PM-BOOK-005, PM-SEC-001
export async function agree(_: RightsState, form: FormData): Promise<RightsState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, unitId] = [text("entrance"), text("unit")];
  const input = { unit: unitId, owner: text("owner"), user: text("user"), agreedOn: text("agreedOn"), terms: text("terms"), documentRef: text("documentRef"), corrects: text("corrects") };
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  if (!UUID.test(unitId)) return { input, refused: "Изберете обект." };
  const entry = rightsOf(input);
  if ("refused" in entry) return { input, refused: entry.refused };

  const answer = await reach(() =>
    api.POST("/api/registry/entrances/{entranceId}/units/{unitId}/owner-user-rights", { params: { path: { entranceId, unitId } }, body: entry.body }));
  // no answer: the entry may be made — the book says; sent again it would be entered twice
  if (!answer) return { input, refused: unknownOutcome("вписването на правата") };
  // entered: the form is emptied, so the same entry is not sent twice by a second press
  return answer.data ? { entered: answer.data.entryId } : { input, refused: rightsRefused(answer) };
}

export type DisclosureState = { refused?: string; values?: Record<string, string>; done?: Schemas["BookDisclosed"] };

/**
 * The book disclosed to the Ministry of Interior on its lawful request (WEB-108). Rule: PM-SEC-003 — only through this
 * logged workflow: the API records the legal basis and the requesting officer and answers with the extract, which it
 * produces nowhere else. Who may (the manager and the board) is the API's, its refusal shown in its words, the form kept.
 * A disclosure is recorded for good: a lost answer is said to be unknown, never sent again unasked.
 */
// Rule: PM-SEC-003, PM-SEC-004
export async function disclose(_: DisclosureState, form: FormData): Promise<DisclosureState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const names = ["entrance", "requestingBody", "officerName", "officerPosition", "legalBasis", "requestReference", "requestDate", "unitIds"] as const;
  const values = Object.fromEntries(names.map((n) => [n, text(n)])) as Record<(typeof names)[number], string>;
  if (!UUID.test(values.entrance)) return { refused: "Входът не е посочен.", values };
  const request = disclosureOf({ ...values, allUnits: form.get("allUnits") === "on" });
  if ("refused" in request) return { refused: request.refused, values };
  const answer = await reach(() =>
    api.POST("/api/registry/entrances/{entranceId}/book/disclosures", { params: { path: { entranceId: values.entrance } }, body: request.body }),
  );
  if (!answer) return { refused: unknownOutcome("предоставянето на данните"), values };
  if (!answer.data) return { refused: undoneBy(answer, "предоставите данни от книгата"), values };
  return { done: answer.data };
}

/** What a filing-particulars form holds after a submission: the form as typed on a refusal, what the API now keeps on success. */
export type ParticularsState = { refused?: string; values?: Record<string, string>; done?: string };

/**
 * The building's identifiers entered for the municipal filing (WEB-109). Rule: PM-REG-003 — the cadastral identifier
 * and the construction register's code; Rule: PM-REG-006 — the municipality code. A blank one keeps what stands.
 * Rule: PM-SEC-001 — who may (the manager or the board, as the book is entered) is the API's, its refusal in its words.
 */
// Rule: PM-REG-003, PM-REG-006, PM-SEC-001
export async function enterIdentifiers(_: ParticularsState, form: FormData): Promise<ParticularsState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, values] = [text("entrance"), { cadastralId: text("cadastralId"), eisCode: text("eisCode"), municipalityCode: text("municipalityCode") }];
  if (!UUID.test(entranceId)) return { values, refused: "Входът не е посочен." };
  const entry = identifiersOf(values);
  if ("refused" in entry) return { values, refused: entry.refused };
  const answer = await reach(() => api.PUT("/api/registry/entrances/{entranceId}/identifiers", { params: { path: { entranceId } }, body: entry.body }));
  if (!answer) return { values, refused: unknownOutcome("вписването на идентификаторите") };
  return answer.data ? { done: identifiersEntered(answer.data) } : { values, refused: particularsRefused(answer) };
}

/**
 * A party's contacts entered for the municipal filing (WEB-109). Rule: PM-REG-003 — the phone and e-mail of a member
 * of the management body, the party chosen from the book just read. Rule: PM-BOOK-011 — the contacts are sent and not
 * kept: they are left out of what the form holds after any answer, and the page names neither. Rule: PM-SEC-001 — the API's call.
 */
// Rule: PM-REG-003, PM-BOOK-011, PM-SEC-001
export async function enterContact(_: ParticularsState, form: FormData): Promise<ParticularsState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, party] = [text("entrance"), text("party")];
  const values = { party };                                                // Rule: PM-BOOK-011 — the phone and e-mail are not held back
  if (!UUID.test(entranceId)) return { values, refused: "Входът не е посочен." };
  const entry = contactOf({ party, phone: text("phone"), email: text("email") });
  if ("refused" in entry) return { values, refused: entry.refused };
  const answer = await reach(() =>
    api.PUT("/api/registry/entrances/{entranceId}/parties/{partyId}/contact", { params: { path: { entranceId, partyId: entry.party } }, body: entry.body }));
  if (!answer) return { values, refused: unknownOutcome("вписването на контактите") };
  return answer.data ? { done: contactEntered(answer.data) } : { values, refused: particularsRefused(answer) };
}

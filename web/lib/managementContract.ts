/**
 * A closed complex's management contract on the administrator's entrance page (WEB-100). Pure: no import but the refusal's
 * words, so it is tested on Node's own runner. Whether the entrance is a closed complex, whether the document is stored and
 * whether the record supersedes the latest are the API's: the web sends the record as typed and says the answer plainly.
 */
import { refused, undoneBy } from "./refusal.ts";

/** The management form a contract is recorded for — `ManagementContractsOnRecord.CLOSED_COMPLEX`. */
export const CLOSED_COMPLEX = "CLOSED_COMPLEX";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The request's `RecordManagementContractRequest`, as typed. */
export type NewContract = { notaryDeed?: string; deedDate?: string; entryReference?: string; entryDate?: string; documentId?: string; supersedes?: string };

/**
 * Rule: PM-ORG-006 — the contract by its notary deed and its day, evidenced by a stored document (named by its id), and
 * the record it supersedes, if any. Rule: PM-ORG-007 — the Registry Agency's entry reference and day, both or neither:
 * one without the other is refused here, as the API does. Ids not of the system's form are refused; a field left empty is
 * not sent, so the API refuses it in its words.
 */
// Rule: PM-ORG-006, PM-ORG-007
export function contractOf(t: { notaryDeed: string; deedDate: string; entryReference: string; entryDate: string; document: string; supersedes: string }): NewContract | { refused: string } {
  const typed = { notaryDeed: t.notaryDeed.trim(), deedDate: t.deedDate.trim(), entryReference: t.entryReference.trim(), entryDate: t.entryDate.trim(), documentId: t.document.trim(), supersedes: t.supersedes.trim() };
  if (!typed.documentId) return { refused: "Посочете номера на сканирания договор, във вида, в който го дава системата." };
  if (!UUID.test(typed.documentId)) return { refused: `„${typed.documentId}“ не е номер на документ, във вида, в който го дава системата.` };
  if (typed.supersedes && !UUID.test(typed.supersedes)) return { refused: `„${typed.supersedes}“ не е номер на записан договор.` };
  if (!typed.entryReference !== !typed.entryDate) return { refused: "Вписването в Агенцията по вписванията е номер и дата — и двете или нито едно." };
  return Object.fromEntries(Object.entries(typed).filter(([, v]) => v !== ""));
}

type Answer = Parameters<typeof undoneBy>[0];

/**
 * The API's refusal in plain words, nothing said to be recorded. Rule: PM-ORG-006 — a 409 is an entrance that is not a
 * closed complex, or a record that does not supersede the latest one (another was recorded meanwhile).
 */
// Rule: PM-ORG-006
export function contractRefused(answer: Answer): string {
  if (answer.response.status !== 409) return undoneBy(answer, "впишете договора за управление");
  const said = refused(answer).message;
  return said.includes("supersedes")
    ? `Междувременно е вписан друг договор — новият запис трябва да замени последния. Опреснете страницата. (${said})`
    : `Входът не е затворен комплекс — договор за управление не се вписва. (${said})`;
}

export type Contract = { id: string; notaryDeed: string; deedDate: string; entryReference?: string; entryDate?: string; documentId: string; documentHash: string; supersedes?: string };

const day = (iso: string) => iso.split("-").reverse().join(".");

/**
 * One record, as stored. Rule: PM-ORG-007 — a contract with no entry reference is said to be not entered in the Registry
 * Agency, so not opposable to later buyers; never left blank.
 */
// Rule: PM-ORG-006, PM-ORG-007
export function contractLine(c: Contract): string {
  const entry = c.entryReference && c.entryDate
    ? `вписан в Агенцията по вписванията под № ${c.entryReference} на ${day(c.entryDate)}`
    : "НЕ е вписан в Агенцията по вписванията — не може да се противопостави на нови купувачи";
  return `нотариален акт ${c.notaryDeed} от ${day(c.deedDate)} · ${entry} · документ ${c.documentId} · SHA-256 ${c.documentHash}`;
}

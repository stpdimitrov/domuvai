/**
 * A resident files their own declaration for the book (WEB-110), from Начало. Pure: no import but the pure helpers,
 * so it is tested on Node's own runner. The page is server-rendered with no client script (PM-SYS-015): the form posts
 * as a browser with no script posts it, and the API's answer comes back to the page in a short-lived cookie, never in
 * the address — a link someone sends cannot make the page say a declaration was filed, or refused. The 15-day term,
 * the filing date and the template are the API's (PM-BOOK-003, PM-BOOK-004): the web types no date and no number.
 */
import { declarationOf, KIND, stateText, type DeclarationRow, type NewDeclaration } from "./declaration.ts";

export { KIND };

/** The cookie the answer rides back in: scoped to the declaration pages, httpOnly, and gone within the minute. */
export const ANSWER_COOKIE = "domuvai-my-declaration";
export const ANSWER_SECONDS = 60;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

/**
 * Rule: PM-BOOK-003 — owners and users file a declaration: a block held as owner (OWN) or as user (USR) links to the
 * unit's declaration page; a title the web does not know links nowhere. Whether this person may file for this unit
 * is the API's to say.
 */
// Rule: PM-BOOK-003
export const declarationHref = (titleRole: string, unitId: string): string | null =>
  titleRole === "OWN" || titleRole === "USR" ? `/my/declaration/${encodeURIComponent(unitId)}` : null;

/**
 * Rule: PM-BOOK-009, PM-BOOK-003 — what a resident sends: the unit and what the declaration is for, and no declarant —
 * the signed-in person files for themself. Naming someone else is the manager's recording (PM-BOOK-005), not this form's.
 */
// Rule: PM-BOOK-009, PM-BOOK-003
export const ownDeclaration = (unit: string, kind: string): NewDeclaration | { refused: string } => declarationOf({ unit, kind, declarant: "" });

/** The API's answer, as the page shows it: the declaration as filed, or why not. */
export type Answer = { unit: string; filed?: { id: string; filedOn: string; templateVersion: string; state: string }; refused?: string };

/** The answer as the cookie carries it. */
export const encodeAnswer = (a: Answer): string => encodeURIComponent(JSON.stringify(a));

/**
 * The answer read back for [unit]: an answer for another unit, or one that is not what this page wrote, is no answer.
 * A filing is shown only when its id and date are in the API's form.
 */
export function decodeAnswer(raw: string | undefined, unit: string): Answer | null {
  if (!raw) return null;
  let a: unknown;
  try { a = JSON.parse(decodeURIComponent(raw)); } catch { return null; }
  if (typeof a !== "object" || a === null || (a as Answer).unit !== unit) return null;
  const { filed, refused } = a as Answer;
  if (filed && typeof filed === "object" && UUID.test(String(filed.id)) && DATE.test(String(filed.filedOn)) && typeof filed.templateVersion === "string" && typeof filed.state === "string") {
    return { unit, filed: { id: filed.id, filedOn: filed.filedOn, templateVersion: filed.templateVersion, state: filed.state } };
  }
  return typeof refused === "string" && refused.trim() ? { unit, refused: refused.trim() } : null;
}

/** A date of the API's (yyyy-mm-dd) as a Bulgarian reads it: 05.09.2026. */
const bg = (iso: string) => iso.split("-").reverse().join(".");

/**
 * Rule: PM-BOOK-009, PM-BOOK-004 — a filed declaration, in the API's figures: the day the system dated it, the
 * template it is on, its number, and where it stands as the API answered — waiting for the manager's approval when a
 * resident files it, never called entered before it is.
 */
// Rule: PM-BOOK-009, PM-BOOK-004
export const filedText = (f: NonNullable<Answer["filed"]>): string =>
  `Декларацията е подадена на ${bg(f.filedOn)} по образец ${f.templateVersion}. Номер: ${f.id}. Състояние: ${stateText(f)}.`;

/**
 * Rule: PM-BOOK-009 — the unit's declarations as the API lists them, each with where it stands: "чака одобрение",
 * "вписана", or "отказана" with the manager's reason. Newest first; the state and the reason are the API's words.
 */
// Rule: PM-BOOK-009
export const standingLines = (rows: DeclarationRow[]): string[] =>
  [...rows].sort((a, b) => b.filedOn.localeCompare(a.filedOn) || a.id.localeCompare(b.id))
    .map((d) => `${bg(d.filedOn)} · ${KIND[d.kind] ?? d.kind} · ${stateText(d)}${d.decidedOn ? ` (${bg(d.decidedOn)})` : ""}`);

/** Rule: PM-BOOK-003 — what the page says the declaration is for, and when it is due — the law's words, no number of days typed. */
export const WHY = "Собствениците и ползвателите подават декларация за вписване в книгата при придобиване на собственост или ползване и при всяка промяна на декларираните данни (чл. 7, ал. 3 ЗУЕС). Датата на подаване и образецът са на системата.";

/** A unit the API does not list for this person: nothing about it is shown, and no form. */
export const NOT_YOURS = "Обектът не е сред вашите. Подайте декларацията от Начало.";

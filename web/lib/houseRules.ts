/**
 * An entrance's internal rules (правилник за вътрешния ред), kept in versions (WEB-68): shown as the API lists them,
 * the one in force on a day as the API answers it, and recorded from the protocol that adopted them; and what the
 * entrance's dashboard says while the API answers that none is in force (WEB-69). Pure: no import
 * but the refusal's words, so it is tested on Node's own runner. The web resolves no version and no date of its own,
 * and decides nothing: what a record must hold, and who may read or record, are the API's (PM-SEC-001, enforced there).
 */
import { unknownOutcome, unansweredBy, undoneBy } from "./refusal.ts";

/** The fields of a record, as the form names them and the API takes them. */
export const FIELDS = ["text", "protocolRef", "adoptedOn", "inForceFrom"] as const;
export type HouseRulesInput = Record<(typeof FIELDS)[number], string>;

/** The read named as a refusal names it, in the accusative, definite. */
const HOUSE_RULES = "правилника за вътрешния ред";

export const NOT_KNOWN = unknownOutcome("записването на редакцията");

/**
 * The form as posted, as typed. The text is kept exactly — the API hashes these characters — save that a form posts
 * each line break as CR LF, which is put back to the one the person typed. The other fields lose their outer spaces.
 */
// Rule: PM-GOV-017
export const typedOf = (value: (name: string) => unknown): HouseRulesInput =>
  Object.fromEntries(
    FIELDS.map((name) => {
      const given = value(name);
      const typed = typeof given === "string" ? given : "";
      return [name, name === "text" ? typed.replace(/\r\n/g, "\n") : typed.trim()];
    }),
  ) as HouseRulesInput;

/** The body the API takes: only what was typed, so what is missing is the API's to refuse in its words. */
// Rule: PM-GOV-017
export const recordOf = (input: HouseRulesInput): Partial<HouseRulesInput> =>
  Object.fromEntries(Object.entries(input).filter(([, value]) => value !== ""));

/**
 * The day asked about, as given — whether it is one is the API's to say. None given or left empty: every version. Given
 * twice, both are sent as one, so the API refuses the question rather than the web answering another one.
 */
// Rule: PM-GOV-017
export const dayAsked = (on: string | string[] | undefined): string | undefined => (Array.isArray(on) ? on.join(",") : on || undefined);

export const dayShown = (iso: string) => iso.split("-").reverse().join(".");

type Read = { data?: unknown; error?: unknown; response: { status: number } };

/** What the page says in place of versions: a day with no version in force is a plain statement; anything else unread is a failure. */
export type Instead = { plain: string } | { failed: string };

/**
 * [read] is the API's answer (`null`: none), [on] the day asked, if one was. The API answers 404 to a day on which no
 * version was in force; the entrance itself the page has already found in the API's list before it asks.
 */
// Rule: PM-GOV-017, PM-SEC-001
export function inPlaceOfVersions(read: Read | null, on: string | undefined, count: number): Instead | null {
  if (on && read?.response.status === 404) return { plain: `На ${dayShown(on)} не е действала редакция на правилника.` };
  if (!read?.data) return { failed: unansweredBy(read, HOUSE_RULES) };
  return count === 0 ? { plain: "Няма записана редакция на правилника." } : null;
}

/** What the dashboard says of the rules in force: "missing", with the rule the API names for it, or that it was not read. */
export type Notice = { missing: string } | { failed: string };

/**
 * [read] is the API's standing today (`null`: none). Missing and not missing are said only where the API says so — the
 * web resolves no day and no breach of its own; any other answer, a refusal among them, is a failure and neither.
 */
// Rule: PM-GOV-016, PM-SEC-001
export function standingNotice(read: Read | null): Notice | null {
  const said = read?.data as { missing?: unknown; rule?: unknown } | undefined;
  if (said?.missing === false) return null;
  if (said?.missing === true && typeof said.rule === "string") return { missing: said.rule };
  return { failed: unansweredBy(read, HOUSE_RULES) };
}

// Rule: PM-GOV-017, PM-SEC-001
export const recordRefused =(answer: Parameters<typeof undoneBy>[0]): string => undoneBy(answer, "запишете редакция на правилника");

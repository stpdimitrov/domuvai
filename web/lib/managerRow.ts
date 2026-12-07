/**
 * The dashboard's rows "Управител" and "Мандат до" (WEB-81). Pure: no import, so it is tested on Node's own runner. They
 * are filled from the mandates read WEB-78 already makes — no call of their own. Whose mandate stands, until when, and
 * whether it is past its term are the API's (`standing.kind`, PM-GOV-004): the web compares no date and counts no member.
 */

/** A standing mandate as the mandates read gives it — the fields these rows read of the schema's `StandingMandate`. */
export type Held = { mandateId: string; role: string; chair?: boolean; partyName?: string; validTo: string; standing: { kind: string } };

/** What the two rows say: who manages, and — where one mandate is the manager's — the day it runs to and whether it is past it. */
export type ManagerRow = { who: string; until?: string; acting?: string };

/** The words for a mandate the API says is past its term: the incumbent stays in office until a successor is elected. */
export const ACTING = "изтекъл, действа до избор";

/** A board with no chair marked by the API: the board manages, and no one mandate's day is the board's. */
export const BOARD = "управителен съвет, без вписан председател";

const NO_NAME = "името не е дадено";

/**
 * Rule: PM-GOV-004 — who manages the entrance and until when: the first standing manager's mandate the API gave (BM), or
 * else the board's chair (an MB the API marks `chair`), by name, with the mandate's validTo; a mandate standing as
 * `EXPIRED_ACTING` adds that it is past its term and held until an election. A board with no chair is said as such and
 * gives no day; no manager and no board gives nothing, and the rows stay "—".
 */
// Rule: PM-GOV-004
export function managerRow(mandates: Held[]): ManagerRow | null {
  const held = mandates.find((m) => m.role === "BM") ?? mandates.find((m) => m.role === "MB" && m.chair === true);
  if (held) {
    const who = held.partyName ?? NO_NAME;
    return { who: held.role === "MB" ? `${who}, председател на УС` : who, until: held.validTo,
             ...(held.standing.kind === "EXPIRED_ACTING" && { acting: ACTING }) };
  }
  return mandates.some((m) => m.role === "MB") ? { who: BOARD } : null;
}

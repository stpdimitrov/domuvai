/**
 * The resident's assistant (WEB-138): what an answer, a refusal and a hand-off to the manager put on the screen.
 * The answer, its grounding, the refusal and the disclosure are the API's words; the web writes no disclosure text of
 * its own, but for the notice on opening the screen. Pure, so it is tested on Node's own runner.
 */
import { refused, unknownOutcome } from "./refusal.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];
type Disclosure = S["AgentDisclosure"];
type Result<T> = { data?: T; error?: unknown; response: { status: number } } | null;

export type Asked = {
  question?: string;
  answer?: { text: string; grounded: boolean; ruleIds: string[]; sourceIds: string[] };
  refused?: string;
  disclosure?: Disclosure;
};

export type Handed = { interactionId?: string; said?: string; refused?: string };

/** The entrances this person holds a unit in, once each, in the API's order. */
export function myEntrances(units: S["MyUnit"][]): { id: string; label: string }[] {
  return [...new Map(units.map((u) => [u.entranceId, { id: u.entranceId, label: u.entranceLabel ?? "Моят вход" }])).values()];
}

/** The entrance asked about: the one named in the address if it is theirs, else their first. */
export const chosenEntrance = <T extends { id: string }>(mine: T[], wanted?: string | string[]): T | undefined =>
  mine.find((e) => e.id === wanted) ?? mine[0];

/**
 * An answer as returned, or the refusal or failure in the API's words. A 403 or a 500 the API kept as an interaction
 * carries its disclosure too, so the route to the manager stands there as well (PM-AI-011).
 */
// Rule: PM-AI-011
export function asked(question: string, r: Result<S["AgentAnswer"]>): Asked {
  if (!r) return { question, refused: "Асистентът не отговори. Опитайте отново." };
  if (r.data) {
    const { answer, grounded, ruleIds, sourceIds, disclosure } = r.data;
    return { question, answer: { text: answer, grounded, ruleIds, sourceIds }, disclosure };
  }
  const kept = (typeof r.error === "object" && r.error !== null ? r.error : {}) as { disclosure?: Disclosure };
  return { question, refused: refused(r).message, disclosure: kept.disclosure };
}

/** The API's confirmation of a hand-off: recorded now, or already recorded before (`created` false). */
// Rule: PM-AI-011
export function handed(interactionId: string, r: Result<S["EscalationRecorded"]>): Handed {
  if (!r) return { interactionId, refused: unknownOutcome("предаването на въпроса") };
  if (!r.data) return { interactionId, refused: refused(r).message };
  return { interactionId, said: r.data.created ? "Въпросът е предаден на управителя." : "Въпросът вече е предаден на управителя." };
}

/**
 * What a resident is told on opening the screen, before there is an answer to carry the API's disclosure.
 * TODO(legal): PM-AI-011 — the form of the disclosure is unconfirmed.
 */
// Rule: PM-AI-011
export const ENTRY_NOTICE = "Отговаря автоматизиран асистент, не човек. Можете по всяко време да се обърнете към управителя.";

/** True the first time in a browser session that the screen is opened; [store] is the session storage. */
// Rule: PM-AI-011
export function firstContact(store: Pick<Storage, "getItem" | "setItem">): boolean {
  const key = "assistant-disclosed";
  if (store.getItem(key)) return false;
  store.setItem(key, "1");
  return true;
}

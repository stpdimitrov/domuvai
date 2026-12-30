/**
 * A resident takes part (WEB-112): starts or signs a petition to convene, appoints their own proxy, and reads where an
 * item takes an absentee ballot. Pure: no import but the pure helpers, so it is tested on Node's own runner. The pages
 * are server-rendered with no client script (PM-SYS-015): a form posts as a browser with no script posts it, and the
 * API's answer rides back in a short-lived httpOnly cookie, never in the address — a link someone sends cannot make a
 * page say something was done. The threshold, the share held, whether a petition is unlocked, who may appoint whom and
 * the absentee window are the API's: the web types no percentage, no limit and no day.
 */
import { AGENT_KIND, FORM, proxyOf, SCOPE, type NewProxy } from "./proxy.ts";
import { petitionIdOf } from "./petition.ts";
import { day } from "./statement.ts";
import { sofiaTime } from "./sofia.ts";
import { unansweredBy } from "./refusal.ts";
import type { components } from "./api/schema.d.ts";

type S = components["schemas"];
type Answer = Parameters<typeof unansweredBy>[0];

export { AGENT_KIND, FORM, SCOPE };

/** The cookie the answer rides back in: scoped to the building pages, httpOnly, and gone within the minute. */
export const ANSWER_COOKIE = "domuvai-my-building";
export const ANSWER_SECONDS = 60;

/** The API's answer to one act, for the one page it was asked on: what was done, or why not. */
export type Said = { page: string; done?: string; refused?: string };

export const encodeSaid = (s: Said): string => encodeURIComponent(JSON.stringify(s));

/** The answer read back on [page]: one written for another page, or not in this shape, is no answer. */
export function decodeSaid(raw: string | undefined, page: string): { done: string } | { refused: string } | null {
  if (!raw) return null;
  let s: unknown;
  try { s = JSON.parse(decodeURIComponent(raw)); } catch { return null; }
  if (typeof s !== "object" || s === null || (s as Said).page !== page) return null;
  const { done, refused } = s as Said;
  if (typeof refused === "string" && refused.trim()) return { refused: refused.trim() };
  return typeof done === "string" && done.trim() ? { done: done.trim() } : null;
}

/** Rule: PM-GA-003 — a petition's page under its entrance; an id not in the API's form has none. */
// Rule: PM-GA-003
export const petitionHref = (entranceId: string, typed: string | undefined): string | null => {
  const id = petitionIdOf(typed);
  return id ? `/my/building/${encodeURIComponent(entranceId)}/petition?id=${id}` : null;
};

/**
 * Rule: PM-GA-003 — a petition's standing, as the API weighed it today: how many signed, the share they own against the
 * threshold with its source, and whether the threshold is confirmed — the API's figures, as they came; whether it is
 * unlocked for the owners to convene themselves; why it cannot be weighed. Rule: PM-BOOK-011 — who signed is not shown.
 */
// Rule: PM-GA-003, PM-BOOK-011
export function petitionStanding(p: S["PetitionView"]): { facts: [string, string][]; unlocked: string; cannotWeigh: string[] } {
  return {
    facts: [
      ["Открита на", sofiaTime(p.openedAt)],
      ["Подписали", String(p.signatories.length)],
      ["Събрани идеални части", `${p.heldPct}%`],
      ["Праг", `${p.thresholdPct}% (${p.thresholdSource}${p.thresholdVerified ? "" : "; прагът не е потвърден"})`],
      ["Претеглена към", day(p.weighedOn)],
    ],
    unlocked: p.assemblyId ? "По петицията вече е свикано общо събрание."
      : p.unlocked ? "Прагът е достигнат: ако искането не бъде уважено, подписалите могат сами да свикат събранието."
      : "Прагът още не е достигнат.",
    cannotWeigh: p.cannotWeigh,
  };
}

/**
 * Rule: PM-GA-003 — the convening form is offered only while the API says the petition is unlocked and no assembly is
 * convened on it. Whether the term on the demand has run, and whether this person signed, the API answers when asked.
 */
// Rule: PM-GA-003
export const mayConvene = (p: S["PetitionView"]): boolean => p.unlocked && !p.assemblyId;

/** Rule: PM-GA-003 — the API's 201 in words: convened by the owners, with the share and the threshold it weighed. */
// Rule: PM-GA-003
export const convenedSaid = (c: { heldPct: string; thresholdPct: string }): string =>
  `Общото събрание е свикано по петицията: събрани ${c.heldPct}% при праг ${c.thresholdPct}%.`;

/**
 * Rule: PM-GA-009 — the resident appoints their own proxy: who the agent is (a household member, another owner, a third
 * party), the agent, the form and the scope. No principal is sent — the signed-in person is the principal — and no
 * written authorisation's hash: recording one handed over is the manager's. Whether the agent is who the kind says, and
 * how many one person may represent, are the API's.
 */
// Rule: PM-GA-009
export const myProxy = (t: { agentKind: string; agent: string; form: string; scope: string; items: string; bar: string }): NewProxy | { refused: string } =>
  proxyOf({ ...t, principal: "" });

/** What the proxy form says it is, under the law's words. */
export const PROXY_WHY = "Ако не можете да присъствате, можете да упълномощите пълнолетен член на домакинството си, друг собственик или трето лице с писмено пълномощно (чл. 14 ЗУЕС). Колко души може да представлява един човек и дали формата стига, решава системата.";

/** The agenda items the API tagged for absentee ballots, in order. */
// Rule: PM-GA-017
export const absenteeItems = (a: S["AssemblyView"]) =>
  [...a.agenda].filter((i) => i.absenteeEligible).sort((x, y) => x.ordinal - y.ordinal).map((i) => ({ id: i.id, ordinal: i.ordinal, text: i.text }));

/**
 * Rule: PM-GA-017 — where an item tagged for absentee ballots stands, in the API's figures: not yet decided (a 404 — the
 * window opens after the sitting), open until the last day the API names, or merged into the tally. The window's last
 * day is the API's (`absenteeCloses`); the web counts no day.
 */
// Rule: PM-GA-017
export function absenteeStanding(read: { data?: S["DecisionView"] } & Answer | null): string {
  const d = read?.data;
  if (d?.mergedAt) return `Неприсъствените гласове са отчетени на ${sofiaTime(d.mergedAt)}.`;
  if (d && !d.absenteeHeld) return "Общото събрание не е решило по точката да се проведе неприсъствено гласуване.";
  if (d) return `Неприсъствен глас се приема до ${day(d.absenteeCloses)}.`;
  if (read?.response.status === 404) return "Неприсъственото гласуване започва след заседанието; срокът ще се покаже, когато точката бъде решена.";
  return unansweredBy(read, "решението по точката");
}

/**
 * Rule: PM-GA-017, PM-GA-018 — how an absentee ballot is cast: a declaration signed by hand, handed to whoever runs the
 * assembly, who enters it. A click here is no ballot — the law asks for a handwritten or a qualified electronic
 * signature, and the API takes the ballot from whoever runs the assembly only.
 */
// Rule: PM-GA-017, PM-GA-018
export const ABSENTEE_HOW = "Неприсъственият глас е писмена декларация със собственоръчен подпис, която предавате на управителя в срока; той я вписва (чл. 17а ЗУЕС). Глас с натискане на бутон тук не се приема, а квалифициран електронен подпис още не се поддържа.";

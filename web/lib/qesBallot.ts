/**
 * What the console says of a ballot signed with a qualified electronic signature before it is recorded (WEB-164).
 * Pure: types only, so it is tested on Node's own runner. Every verdict, the signer's name and the refusal are the
 * API's: the web reads no certificate and matches no name.
 */
import type { components } from "./api/schema.d.ts";

type Check = components["schemas"]["QesCheck"];

const CHECK: Record<Check["check"], string> = {
  BALLOT_HASH: "подписана е тази бюлетина",
  QUALIFIED_SIGNATURE: "подписът е квалифициран",
  SIGNING_TIME: "подписана е в срока",
  SIGNER_NAME: "името в удостоверението е на собственика",
};

/** Rule: PM-GA-018 — one check as the API answers it: passed, or not with the API's own reason. A check not here is shown by its code. */
// Rule: PM-GA-018
export const checkLine = (c: Check): string =>
  `${CHECK[c.check] ?? c.check}: ${c.passed ? "да" : `не${c.reason ? ` — ${c.reason}` : ""}`}`;

/**
 * Rule: PM-GA-018 — the words of a 503, exactly as the API sent them (no validator is configured): nothing put
 * before or after. Any other answer is not this one: undefined.
 */
// Rule: PM-GA-018
export function unavailable(answer: { error?: unknown; response: { status: number } }): string | undefined {
  if (answer.response.status !== 503) return undefined;
  const said = (answer.error as { error?: unknown } | undefined)?.error;
  return typeof said === "string" && said ? said : undefined;
}

/**
 * The largest signed file taken: it goes to the server as base64, a third larger, and a server action's body is capped
 * at 15 MB (next.config). A transport bound, not a legal number.
 */
export const MAX_SIGNED_BYTES = 10 * 1024 * 1024;

export const tooBig = (bytes: number): string | undefined =>
  bytes > MAX_SIGNED_BYTES ? "Подписаният файл е над 10 MB — не може да бъде проверен оттук." : undefined;

type Typed = { ownerPartyId: string; choice: string; documentRef: string; receivedOn: string; documentSha256: string; signature: string };

/**
 * Rule: PM-GA-018 — what is sent to record a QES ballot, or the refusal in its place: nothing is built unless whoever
 * enters it ticked that the certificate names the owner, on this very check (`ticked` carries the check's id).
 */
// Rule: PM-GA-018
export function recordBody(typed: Typed, checkId: string, ticked: string | undefined):
  { body: components["schemas"]["BallotRequest"] } | { refused: string } {
  if (!checkId || ticked !== checkId) return { refused: "Отбележете, че името в удостоверението е на собственика — без това бюлетината не се вписва." };
  const { ownerPartyId, choice, documentRef, receivedOn, documentSha256, signature } = typed;
  return { body: { ownerPartyId, choice, signature: "QES", documentRef, documentSha256, receivedOn, qes: { signature, nameMatchConfirmed: true } } };
}

/**
 * Rule: PM-GA-018 — whether a check offers to record: only one the API calls acceptable, not one the form was changed
 * after (`stale`), and not one already recorded.
 */
// Rule: PM-GA-018
export const offersRecord = (check: { acceptable: boolean; checkId: string } | undefined, stale: string | undefined, entered: boolean): boolean =>
  check !== undefined && check.acceptable && check.checkId !== stale && !entered;

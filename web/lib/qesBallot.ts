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

/** Rule: PM-GA-018 — the ballot is not recorded until whoever enters it has ticked that the certificate names the owner. */
// Rule: PM-GA-018
export const unconfirmed = (ticked: boolean): string | undefined =>
  ticked ? undefined : "Отбележете, че името в удостоверението е на собственика — без това бюлетината не се вписва.";

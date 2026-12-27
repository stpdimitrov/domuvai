/**
 * A signatory's own view of a constative protocol (WEB-152, Rule: PM-DOC-003): the page under the resident's own pages,
 * reached by a link that carries the protocol's id. Who may read and sign it is the API's. Pure, so it is tested on
 * Node's own runner.
 */
import { CAPACITY } from "./constativeProtocol.ts";
import { sofiaTime } from "./sofia.ts";
import { dayOf } from "./registers.ts";
import type { components } from "./api/schema.d.ts";

type Protocol = components["schemas"]["ConstativeProtocol"];

/** The cookie the answer to a signature rides back in: httpOnly, scoped to these pages, gone within the minute. */
export const ANSWER_COOKIE = "domuvai-my-protocol";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The signatory's page of one protocol; ids not in the API's form have none. */
// Rule: PM-DOC-003
export const myProtocolHref = (entranceId: string, documentId: string): string | null =>
  UUID.test(entranceId) && UUID.test(documentId) ? `/my/protocols/${entranceId}/${documentId}` : null;

/**
 * Rule: PM-DOC-003, PM-SEC-002 — the protocol as its reader sees it: day, state and signatures as the API returned
 * them, another signatory by capacity alone, the reader's own marked. A signature is offered only to a known person
 * who has not signed, on a protocol the API does not call complete; whether they may is still the API's.
 */
// Rule: PM-DOC-003
// Rule: PM-SEC-002
export function myProtocolView(p: Protocol, me: string | null | undefined) {
  const mine = !!me && p.signatures.some((s) => s.partyId === me);
  return {
    drawnOn: dayOf(p.drawnOn),
    state: p.complete ? "Подписан от всички изискуеми лица." : "Очаква подписи.",
    signatures: p.signatures.map((s) => `${CAPACITY[s.capacity]}${s.partyId === me ? " (вие)" : ""} · ${sofiaTime(s.signedAt)}`),
    mine,
    offersSigning: !!me && !mine && !p.complete,
  };
}

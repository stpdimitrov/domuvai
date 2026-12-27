/**
 * The constative protocol of a breach (WEB-146, Rule: PM-DOC-003), as the evidence module serves it. Who must sign, who
 * may, and whether it is complete are the API's: the web shows them as returned and computes no deadline or effect. Pure,
 * so it is tested on Node's own runner.
 */
import type { components } from "./api/schema.d.ts";

type Draw = components["schemas"]["DrawProtocol"];
type Protocol = components["schemas"]["ConstativeProtocol"];
type Signature = components["schemas"]["ProtocolSignature"];

export const CAPACITY: Record<Signature["capacity"], string> = {
  BOARD_MEMBER: "член на управителния съвет", MANAGER: "управител", OWNER_OR_USER: "собственик или ползвател",
};

/** Rule: PM-DOC-003, PM-SYS-003 — the breach as picked; the text is statutory, so it is asked for in Bulgarian. What is empty is not sent. */
// Rule: PM-DOC-003
// Rule: PM-SYS-003
export function drawOf(input: Record<string, string>): Draw {
  const sent = (name: string) => (input[name] ?? "").trim() || undefined;
  return { violationId: sent("violation"), breachingPartyId: sent("party"), location: sent("location"), language: "BG" };
}

/** Rule: PM-DOC-003 — who must sign, in the API's numbers: a board's members by id, or the manager and so many owners or users. */
// Rule: PM-DOC-003
export function requiredRows(required: Protocol["required"]): string[] {
  return required.executive === "BOARD"
    ? required.boardMembers.map((id) => `${CAPACITY.BOARD_MEMBER}: ${id}`)
    : [`${CAPACITY.MANAGER}: ${required.manager ?? ""}`, `${CAPACITY.OWNER_OR_USER}: ${required.ownersOrUsers} души`];
}

/**
 * Rule: PM-DOC-003 — the protocol as shown: its day, hash and signatures exactly as returned. A protocol the API calls
 * complete offers nothing more to do; nothing drawn or signed is ever edited.
 */
// Rule: PM-DOC-003
export const protocolView = (p: Protocol) => ({
  drawnOn: p.drawnOn,
  hash: p.contentHash,
  violation: p.violationId,
  required: requiredRows(p.required),
  signatures: p.signatures.map((s) => ({ party: s.partyId, capacity: CAPACITY[s.capacity], signedAt: s.signedAt, signedHash: s.signedHash })),
  state: p.complete ? "подписан от всички изискуеми лица" : "очаква подписи",
  offersSigning: !p.complete,
});

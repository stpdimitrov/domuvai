/**
 * The notice draft and its release, an agenda item's removal, the protocol's archive and the posted notices (WEB-147), as
 * the assembly module serves them. Which office may act, whether a draft is offered, what is removed and where a
 * decision stands are all the API's: the web shows them as returned and computes no deadline (Rule: PM-SYS-004).
 * Pure, so it is tested on Node's own runner.
 */
import type { components } from "./api/schema.d.ts";
import { sofiaTime } from "./sofia.ts";

type Release = components["schemas"]["ReleaseNoticeRequest"];
type Removal = components["schemas"]["RemoveAgendaItemRequest"];
type Archive = components["schemas"]["RecordProtocolArchive"];
type Entry = components["schemas"]["ProtocolArchiveEntry"];
type Protocol = components["schemas"]["PostedProtocol"];

const said = (input: Record<string, string>, name: string) => (input[name] ?? "").trim();

/** Rule: PM-AI-002 — the person releases the draft as the agent wrote it: no content goes, so none can be changed on the way. */
// Rule: PM-AI-002
export const releaseOf = (input: Record<string, string>): Release => ({ proposalId: said(input, "proposal") });

/** Rule: PM-GOV-007 — the reason as typed; an empty one is the API's to refuse. */
// Rule: PM-GOV-007
export const removalOf = (input: Record<string, string>): Removal => ({ reason: said(input, "reason") });

/** Rule: PM-GA-022, PM-DOC-007 — where the paper original is kept and who keeps it; what is empty is left for the API to name. */
// Rule: PM-GA-022
// Rule: PM-DOC-007
export const archiveOf = (input: Record<string, string>): Archive => ({ location: said(input, "location") || undefined, custodian: said(input, "custodian") || undefined });

/** Rule: PM-SEC-002 — the custodian is a name the API leaves out for some readers; the web says so and fills nothing in. */
// Rule: PM-SEC-002
export const custodianOf = (e: Entry): string => e.custodian ?? "не се показва за вашата роля";

export const ANNOUNCED: Record<Protocol["decisions"][number]["status"], string> = {
  PROVISIONAL: "предварително", ADOPTED: "прието", REJECTED: "отхвърлено", ANNULLED: "отменено от съда",
};

/** Rule: PM-GA-020 — what a posted protocol is: an assembly's, or a paper decision's under its number. */
// Rule: PM-GA-020
export const protocolTitle = (p: Protocol): string => (p.paperDecisionId ? `Протокол на неприсъствено решение ${p.protocolRef ?? ""}`.trim() : "Протокол от общо събрание");

/** One draft as the list gives it: its validation, and its release where there is one. Nothing is judged or filled in here. */
// Rule: PM-AI-002
export function draftRow(d: components["schemas"]["ListedNoticeDraft"]) {
  const r = d.release;
  return {
    id: d.proposalId,
    proposed: `предложена на ${sofiaTime(d.proposedAt)}`,
    validation: d.passedValidation ? "минава проверката" : `не минава проверката: ${d.missing.join("; ")}`,
    release: r ? { by: r.releasedBy, role: r.roleHeld, at: sofiaTime(r.releasedAt), hash: r.contentHash, proposedHash: r.proposedHash } : null,
  };
}

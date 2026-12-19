/**
 * A fund handover statement's signatures as the API records them (WEB-107). Pure: no import but `refusal`, so it is
 * tested on Node's own runner. The API keeps each side's signature of the statement's basis hash through its signing
 * port; no qualified provider is integrated yet (#57), so the web says signatures are recorded, never that they are
 * qualified. Whether a statement carries both sides is the API's `status`, read here, never worked out from the list.
 */
import { refused, undone } from "./refusal.ts";

export type Side = "OUTGOING" | "INCOMING";
type Signature = { side: Side; signedHash: string; provider: string; signedAt: string; signerPartyId?: string };
type Signing = { basisHash: string; status: "ISSUED" | "SIGNED"; signatures: Signature[] };

/** The two sides of a handover, in the API's codes (PM-FUND-010: "signed by both parties"). */
export const SIDE: Record<Side, string> = { OUTGOING: "предаваща страна", INCOMING: "приемаща страна" };

/** The one line saying what a recorded signature is, until the provider of #57 is live. */
export const NOT_QUALIFIED = "Подписите се записват, но не са квалифицирани електронни подписи, докато доставчикът по #57 не бъде избран и включен.";

/** Rule: PM-FUND-010 — both sides recorded, as the API's status says: only then is the statement's acceptance met. */
// Rule: PM-FUND-010
export const bothSides = (signing: Pick<Signing, "status">): boolean => signing.status === "SIGNED";

/**
 * Rule: PM-FUND-010 — one line per side: who signed it (when the API names them), when, through which provider, and
 * whether the hash signed is the statement's own. A side with nothing recorded says so.
 */
// Rule: PM-FUND-010
export function sideLines(signing: Signing): { side: Side; line: string; mismatch: boolean }[] {
  return (Object.keys(SIDE) as Side[]).map((side) => {
    const s = signing.signatures.find((x) => x.side === side);
    if (!s) return { side, line: `${SIDE[side]}: няма записан подпис`, mismatch: false };
    const mismatch = s.signedHash !== signing.basisHash;
    const who = s.signerPartyId ? ` · лице ${s.signerPartyId}` : "";
    return { side, line: `${SIDE[side]}: записан ${s.signedAt.slice(0, 10).split("-").reverse().join(".")} · ${s.provider}${who}${mismatch ? " · хешът НЕ е на отчета" : ""}`, mismatch };
  });
}

/** The side as the form sent it, or null — the API's enum only. */
export const sideOf = (typed: string): Side | null => (typed === "OUTGOING" || typed === "INCOMING" ? typed : null);

/** Rule: PM-SEC-001 — only the party the statement names on a side signs it: the API's 403, 409 and 503 in its words. */
// Rule: PM-SEC-001, PM-FUND-010
export const signRefused = (answer: { error?: unknown; response: { status: number } }): string =>
  undone(refused(answer), "подпишете отчета от тази страна");

/**
 * Rule: PM-FUND-010 — a statement's signing in one line, for the lists (WEB-109): read from the API's status and the
 * sides it records, never a fixed "not signed". Both sides only on the API's SIGNED; one side names which; a signature
 * over another hash than the statement's is said so. Recorded, not qualified, until #57 — the opened statement says so.
 */
// Rule: PM-FUND-010
export function signingLine(signing: Signing): string {
  const off = signing.signatures.some((s) => s.signedHash !== signing.basisHash) ? " Подпис върху друг хеш — НЕ е на отчета." : "";
  if (bothSides(signing)) return `Подписан от двете страни (записани подписи).${off}`;
  const signed = (Object.keys(SIDE) as Side[]).filter((side) => signing.signatures.some((s) => s.side === side));
  if (signed.length === 0) return `Не е подписан от страните — няма записан подпис.${off}`;
  const waiting = (Object.keys(SIDE) as Side[]).filter((side) => !signed.includes(side));
  if (waiting.length === 0) return `Записани са подписи на страните, но системата не води отчета за подписан — отворете го.${off}`;
  return `Подписан само от едната страна (${signed.map((s) => SIDE[s]).join(", ")}) — чака подписа на ${waiting.map((s) => SIDE[s]).join(", ")}.${off}`;
}

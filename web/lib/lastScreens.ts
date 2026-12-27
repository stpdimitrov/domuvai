/**
 * The forms of the last screens (WEB-150): a handover's paper act and a household member's month of birth. Pure: no
 * import, so it is tested on Node's own runner. The web only checks that a field is filled; every rule is the API's.
 */
type Typed = Record<string, string | undefined>;
const typed = (input: Typed, name: string) => (input[name] ?? "").trim();

/** Rule: PM-GOV-018 — the act as typed: the hash it covers, the document that evidences it and the day it was signed. */
// Rule: PM-GOV-018
export function paperActOf(input: Typed): { signedHash: string; evidenceRef: string; signedOn: string } | { refused: string } {
  const [signedHash, evidenceRef, signedOn] = [typed(input, "signedHash"), typed(input, "evidenceRef"), typed(input, "signedOn")];
  if (!signedHash) return { refused: "Посочете хеша на отчета, за който е актът." };
  if (!evidenceRef) return { refused: "Посочете документа, който доказва подписването." };
  return signedOn ? { signedHash, evidenceRef, signedOn } : { refused: "Посочете деня на подписване." };
}

/** Rule: PM-FEE-005, PM-BOOK-005 — only the month of birth (`YYYY-MM`) is asked and sent; no day and no other personal data. */
// Rule: PM-FEE-005, PM-BOOK-005
export function birthMonthOf(input: Typed): { bornIn: string } | { refused: string } {
  const bornIn = typed(input, "bornIn");
  return /^\d{4}-(0[1-9]|1[0-2])$/.test(bornIn) ? { bornIn } : { refused: "Посочете месеца на раждане (година и месец)." };
}

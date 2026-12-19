/**
 * The owners' association's founding agreement on the administrator's entrance page (WEB-100). Pure: no import but the
 * refusal's words, so it is tested on Node's own runner. Whether the founders hold enough of the ideal parts (PM-GOV-011),
 * whether the entrance is one an association manages, and whether its agreement is already recorded are the API's: the
 * web holds no threshold and counts no part — it sends the agreement as typed and says the API's answer in plain words.
 */
import { refused, unansweredBy, undoneBy } from "./refusal.ts";

/** The management forms an association's agreement is recorded for — `ASSOCIATION_FORMS` in `Association.kt`. */
export const ASSOCIATION_FORMS = ["ASSOCIATION", "GA+ASSOCIATION"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

type Body = { name: string; composition: string; mandate: string };
/** The request's `RecordAssociation`, as typed. */
export type NewAssociation = { name?: string; seat?: string; purpose?: string; decisionOrder?: string; agreedOn?: string; bodies?: Body[]; founders?: string[] };

/**
 * Rule: PM-GOV-013 — the agreement as typed: its name, seat, purpose and decision-making order, and its bodies, one a line,
 * as „име | състав | мандат“. Rule: PM-GOV-011 — the founding owners by their party ids, separated by spaces, commas or
 * lines. A body line that is not three parts, or a founder that is not an id, is refused here; a field left empty is not
 * sent, so the API refuses it in its words (400) — as it refuses founders short of the threshold (422).
 */
// Rule: PM-GOV-011, PM-GOV-013
export function associationOf(t: { name: string; seat: string; purpose: string; decisionOrder: string; agreedOn: string; bodies: string; founders: string }): NewAssociation | { refused: string } {
  const bodies: Body[] = [];
  for (const line of t.bodies.split("\n").map((l) => l.trim()).filter(Boolean)) {
    const parts = line.split("|").map((p) => p.trim());
    if (parts.length !== 3 || parts.some((p) => !p)) return { refused: `Органът „${line}“ не е във вида „име | състав | мандат“.` };
    bodies.push({ name: parts[0], composition: parts[1], mandate: parts[2] });
  }
  const founders = t.founders.split(/[\s,;]+/).filter(Boolean);
  const wrong = founders.find((f) => !UUID.test(f));
  if (wrong) return { refused: `„${wrong}“ не е номер на лице, във вида, в който го дава системата.` };
  const typed = { name: t.name.trim(), seat: t.seat.trim(), purpose: t.purpose.trim(), decisionOrder: t.decisionOrder.trim(), agreedOn: t.agreedOn.trim() };
  return {
    ...Object.fromEntries(Object.entries(typed).filter(([, v]) => v !== "")),
    ...(bodies.length > 0 && { bodies }),
    ...(founders.length > 0 && { founders }),
  };
}

type Answer = Parameters<typeof undoneBy>[0];

/**
 * The API's refusal in plain words, nothing said to be recorded. Rule: PM-GOV-011 — a 422 is the founders short of the
 * threshold, the API's own figures after it. Rule: PM-GOV-013 — a 409 is an agreement already recorded, or an entrance
 * no association manages. Anything else, a 403 for anybody but the administrator included, is said as every write is.
 */
// Rule: PM-GOV-011, PM-GOV-013
export function associationRefused(answer: Answer): string {
  const said = refused(answer).message;
  if (answer.response.status === 422) return `Учредителите не притежават нужния дял от идеалните части — споразумението не е записано. (${said})`;
  if (answer.response.status === 409) {
    const rule = (answer.error as { rule?: unknown } | undefined)?.rule;
    return rule === "PM-GOV-013"
      ? `Споразумението на сдружението вече е вписано — второ не се записва. (${said})`
      : `Входът не се управлява от сдружение — споразумение не се вписва. (${said})`;
  }
  return undoneBy(answer, "впишете споразумението на сдружението");
}

type Read = { data?: unknown; error?: unknown; response: { status: number } };
export type Agreement = { name: string; seat: string; purpose: string; decisionOrder: string; agreedOn: string; bodies: Body[]; founders: { partyId: string; idealPartsPct: number }[]; foundersPct: number; thresholdPct: number;
  bulstat?: { code: string; registeredOn: string; authorityRef: string }; applicantEligible: boolean; applicantIneligibleReason?: string };   // PM-REG-005 (WEB-106)

/** What the page shows: the agreement as stored, none recorded (the API's 204), or that it was not read. */
// Rule: PM-GOV-013
export function associationRead(read: Read | null): { agreement: Agreement } | { none: true } | { failed: string } {
  if (read?.response.status === 204) return { none: true };
  const said = read?.data as Agreement | undefined;
  if (said && typeof said.name === "string" && Array.isArray(said.bodies) && Array.isArray(said.founders)) return { agreement: said };
  return { failed: unansweredBy(read, "споразумението на сдружението") };
}

/**
 * Every notice's delivery record (WEB-102), as the API reads it back (PMC-18a): each posting act — the delivery — first,
 * and the electronic sends recorded beside it. And the send the console records, as typed. Pure: no import but `sofia`
 * and `statement`, themselves pure, so it is tested on Node's own runner. It decides no delivery: whether a send may go
 * beside a posting, and from when, is the API's — a send before the posting is the API's refusal, in its words.
 */
import { sofiaInstant, sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";

export type Send = { id: string; channel: string; sentAt: string; recipientCount: number; recordedBy: string };
/** One notice's delivery record as the API answers it (NoticeDeliveryRecord). */
export type Delivery = {
  notice: string; postingId: string; postedOn: string; postedAt?: string; place?: string; postedBy: string; inForce: boolean; electronicSends: Send[];
};

/** The notices the API records a delivery for. A code not here is shown as it came, never guessed. */
export const NOTICE: Record<string, string> = { NOTICE: "Покана за събранието", PROTOCOL: "Протокол на събранието", PAPER_PROTOCOL: "Протокол на решението" };
/** The convenience channels the API takes (EMAIL, PORTAL, SMS) — none of them is the delivery. */
export const CHANNEL: Record<string, string> = { EMAIL: "имейл", PORTAL: "портал", SMS: "SMS" };

export type Line = { postingId: string; what: string; act: string; postedBy: string; voided: boolean; sends: { id: string; line: string; recordedBy: string }[] };

/**
 * The history, one line per notice in the API's order: what the notice is, its posting act — when (the instant where
 * the API records one, else its day) and where — who posted it, whether a later change voided it (its record stays),
 * and each electronic send beside it: the channel, when in Sofia, to how many.
 */
// Rule: PM-PMC-018
// Rule: PM-SYS-007
export function historyOf(records: Delivery[]): Line[] {
  return records.map((r) => ({
    postingId: r.postingId,
    what: NOTICE[r.notice] ?? r.notice,
    act: `обявено ${r.postedAt ? `на ${sofiaTime(r.postedAt)}` : `на ${day(r.postedOn)}`}${r.place ? ` · ${r.place}` : ""}`,
    postedBy: r.postedBy,
    voided: !r.inForce,
    sends: r.electronicSends.map((s) => ({
      id: s.id, recordedBy: s.recordedBy,
      line: `${CHANNEL[s.channel] ?? s.channel} · ${sofiaTime(s.sentAt)} · до ${s.recipientCount} ${s.recipientCount === 1 ? "получател" : "получатели"}`,
    })),
  }));
}

export type SendBody = { notice: string; channel: string; sentAt: string; recipientCount: number };

/**
 * A send as typed into the form: which notice, the channel, when Sofia's clock showed it went, to how many — or what
 * is missing. Whether it may be recorded (after the posting, by whom, how many at least) is the API's.
 */
// Rule: PM-SYS-007
export function sendOf(typed: { notice: string; channel: string; sentAt: string; recipientCount: string }): SendBody | { refused: string } {
  if (!NOTICE[typed.notice]) return { refused: "Посочете коя покана е изпратена." };
  if (!CHANNEL[typed.channel]) return { refused: "Посочете канала — имейл, портал или SMS." };
  const sentAt = sofiaInstant(typed.sentAt.trim());
  if (!sentAt) return { refused: "Посочете кога е изпратено, както го показва часовникът в София — този час не съществува или не е попълнен." };
  if (!/^\d{1,9}$/.test(typed.recipientCount.trim())) return { refused: "Посочете до колко получатели е изпратено — цяло число." };
  return { notice: typed.notice, channel: typed.channel, sentAt, recipientCount: Number(typed.recipientCount.trim()) };
}

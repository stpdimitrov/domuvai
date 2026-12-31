"use server";

import { createHash, randomUUID } from "node:crypto";
import { revalidatePath } from "next/cache";
import { headers } from "next/headers";
import { redirect } from "next/navigation";
import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { postingOf } from "@/lib/protocol";
import { proxyOf, proxyRefused } from "@/lib/proxy";
import { refused, undoneBy, unknownOutcome } from "@/lib/refusal";
import { notHeld } from "@/lib/assemblyRecords";
import { expulsionRefused, filingOf, warningOf } from "@/lib/expulsion";
import { sofiaInstant } from "@/lib/sofia";
import { remissionMarkOf, remitRowsOf } from "@/lib/remission";
import { necessaryOf, respondentOf, spendingOf } from "@/lib/spending";
import { outcomeOf, type Outcome, type QueuedVote } from "@/lib/voteQueue";
import { sendOf } from "@/lib/noticeHistory";

export type ConveneState = { refused?: string; values?: Record<string, string> };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The screen an act returns to: the guided assembly (PM-PMC-015) when it was sent from there, else the assembly's. */
// Rule: PM-PMC-015
async function screen(): Promise<string> {
  const from = (await headers()).get("referer");
  return from && URL.canParse(from) && new URL(from).pathname === "/entrance/assembly/wizard" ? "/entrance/assembly/wizard" : "/entrance/assembly";
}

/**
 * Convening an assembly (Rule: PM-GA-002, PM-GA-005) — the api's act, asked with the signed-in person's bearer. The
 * page decides nothing of the law: whether this person holds the office they convene as today, whether the urgency
 * is justified, whether the time leaves room for the notice — all the api's, and a refusal is shown in its words,
 * the form kept as filled. The one thing read here is the time typed, as Sofia's clock shows it.
 */
export async function convene(_: ConveneState, form: FormData): Promise<ConveneState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "convenedAs", "scheduledAt", "place", "mode", "urgencyReason"].map((n) => [n, text(n)]));
  const urgent = form.get("urgent") === "on";
  if (urgent) values.urgent = "on";
  if (!UUID.test(values.entrance)) return { refused: "Входът не е посочен.", values };
  const scheduledAt = sofiaInstant(values.scheduledAt);
  if (!scheduledAt) {
    return { refused: "Посочете дата и час, каквито ги показва часовникът в София — този час не съществува или не е попълнен.", values };
  }

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies", {
      params: { path: { entranceId: values.entrance } },
      body: {
        convenedAs: values.convenedAs,
        scheduledAt,
        place: values.place,
        mode: values.mode,
        urgent,
        // sent whenever typed: a reason without urgency is the api's to refuse (PM-GA-005), not the page's to drop
        ...(values.urgencyReason && { urgencyReason: values.urgencyReason }),
      },
    }),
  );
  if (!answer?.data) {
    // no answer at all (the backend down, or the call given up after its time): the api may have convened it already
    return { refused: answer ? undoneBy(answer, "свикате общо събрание") : unknownOutcome("свикването"), values };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${answer.data.id}`);
}

export type AgendaState = { refused?: string; values?: Record<string, string> };

/**
 * Putting an item on the agenda (Rule: PM-GA-006, PM-VOTE-004) — the api's act, asked with the signed-in person's
 * bearer. Whether this person runs the assembly, whether its agenda is still open and which majority the item's type
 * is bound to are all the api's; a refusal is shown in its words, the form kept as filled. An item added after the
 * notice was posted voids it (PM-GA-006): the api says so, and the page says it on the assembly it returns to.
 * Rule: PM-VOTE-006 — an expulsion names its respondent, a party of the book; the id goes only when typed, so that an
 * expulsion without one, or another item with one, is the api's to refuse in its words.
 * Rule: PM-VOTE-008 — a major repair or renewal may be marked necessary and urgent, with why in words; the reason goes
 * only when typed, so that one on another item type is the api's to refuse in its words.
 */
// Rule: PM-VOTE-006
export async function addAgendaItem(_: AgendaState, form: FormData): Promise<AgendaState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "text", "itemType", "absenteeEligible", "respondent", "necessaryReason"].map((n) => [n, text(n)]));
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly)) return { refused: "Събранието не е посочено.", values };
  const respondent = respondentOf(values.respondent);
  if ("refused" in respondent) return { refused: respondent.refused, values };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly } },
      body: { text: values.text, itemType: values.itemType, absenteeEligible: values.absenteeEligible === "on", ...respondent, ...necessaryOf(values.necessaryReason) },   // Rule: PM-GA-017 — the drafter's tag
    }),
  );
  if (!answer?.data) {
    return { refused: answer ? undoneBy(answer, "добавите точка в дневния ред") : unknownOutcome("добавянето на точката"), values };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}${answer.data.noticeVoided ? "&voided=1" : ""}`);
}

export type NoticeState = { refused?: string; values?: Record<string, string> };

/**
 * The posting act (Rule: PM-GA-004, PM-GA-007, PM-SYS-013) — the api's, asked with the signed-in person's bearer: the
 * only way an assembly becomes NOTICED. The photograph of the posted notice goes as its SHA-256, taken here from the
 * file uploaded (the file itself is the evidence store's, not this page's). Whether this person may sign the act,
 * whether the co-signatory is an owner that day and whether the meeting is far enough away are all the api's; a
 * refusal is shown in its words, the fields kept — the photograph is chosen again, as no browser keeps a file.
 */
// Rule: PM-GA-004
// Rule: PM-GA-007
// Rule: PM-SYS-013
export async function postNotice(_: NoticeState, form: FormData): Promise<NoticeState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "postedAt", "coSignatoryPartyId", "releaseId"].map((n) => [n, text(n)]));
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly)) return { refused: "Събранието не е посочено.", values };
  if (!UUID.test(values.coSignatoryPartyId)) return { refused: "Посочете идентификатора на собственика, който подписва протокола с вас.", values };
  const postedAt = sofiaInstant(values.postedAt);
  if (!postedAt) {
    return { refused: "Посочете кога е обявена поканата, както го показва часовникът в София — този час не съществува или не е попълнен.", values };
  }
  const photo = form.get("photo");
  if (!(photo instanceof File) || photo.size === 0) return { refused: "Приложете снимка на обявената покана.", values };
  const photoHash = createHash("sha256").update(Buffer.from(await photo.arrayBuffer())).digest("hex");

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-posting", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly } },
      body: { postedAt, coSignatoryPartyId: values.coSignatoryPartyId, photoHash, ...(UUID.test(values.releaseId) && { releaseId: values.releaseId }) },   // Rule: PM-AI-002
    }),
  );
  if (!answer?.data) {
    return { refused: answer ? undoneBy(answer, "впишете обявяването на поканата") : unknownOutcome("вписването на обявяването"), values };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}`);
}

export type ScheduleState = { refused?: string; values?: Record<string, string> };

/**
 * Moving the meeting (Rule: PM-GA-004, PM-GA-006) — the api's act. Whether the new time leaves room for a notice is
 * the api's; so is what becomes of a posted notice: when the api answers with the assembly a draft again, the notice
 * it had stated another date, hour or place and is void, and the page says so on the assembly it returns to.
 */
// Rule: PM-GA-004
// Rule: PM-GA-006
export async function reschedule(_: ScheduleState, form: FormData): Promise<ScheduleState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "wasNoticed", "scheduledAt", "place"].map((n) => [n, text(n)]));
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly)) return { refused: "Събранието не е посочено.", values };
  const scheduledAt = sofiaInstant(values.scheduledAt);
  if (!scheduledAt) {
    return { refused: "Посочете дата и час, каквито ги показва часовникът в София — този час не съществува или не е попълнен.", values };
  }

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/schedule", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly } },
      body: { scheduledAt, place: values.place },
    }),
  );
  if (!answer?.data) {
    return { refused: answer ? undoneBy(answer, "преместите събранието") : unknownOutcome("преместването"), values };
  }
  // the api's answer (its view carries no noticeVoided), against the status the form was shown on: a stale form on an
  // assembly already a draft says nothing more than the draft itself
  const voided = values.wasNoticed === "1" && answer.data.status === "DRAFT";
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}${voided ? "&moved=1" : ""}`);
}

export type SittingState = { refused?: string };

/**
 * Weighing the quorum of the sitting the assembly is at, and opening it if met (Rule: PM-GA-012, PM-GA-013, PM-GA-014)
 * — the api's act, once per sitting. Which sitting is at hand, whether its hour has come, the threshold in force and
 * the share the register makes present are all the api's; so is who may weigh it (PM-SEC-001). A refusal is shown in
 * its words; a sitting weighed short is the api's answer too, shown among the sittings on the page it returns to.
 */
// Rule: PM-GA-012
// Rule: PM-GA-013
// Rule: PM-GA-014
// Rule: PM-SEC-001
export async function openSitting(_: SittingState, form: FormData): Promise<SittingState> {
  const entrance = String(form.get("entrance") ?? ""), assembly = String(form.get("assembly") ?? "");
  if (!UUID.test(entrance) || !UUID.test(assembly)) return { refused: "Събранието не е посочено." };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/sittings", {
      params: { path: { entranceId: entrance, assemblyId: assembly } },
    }),
  );
  if (!answer?.data) {
    return { refused: answer ? undoneBy(answer, "претеглите кворума") : unknownOutcome("претеглянето на кворума") };
  }
  redirect(`${await screen()}?entrance=${entrance}&assembly=${assembly}`);
}

export type AttendanceState = { refused?: string; values?: Record<string, string>; key?: string };

/**
 * Entering a person in the register of the sitting (Rule: PM-GA-012, PM-GA-016) — the api's act. Whether this
 * person keeps the register (PM-SEC-001), whether it is the day, which sitting the line is for, whether the person is
 * an owner or a registered proxy's representative, whether they may be present that way and whom the line brings are
 * all the api's; a refusal is shown in its words, the form kept as filled. The person is a party id until #300.
 * Rule: PM-SYS-014 — the line carries an Idempotency-Key minted once per form, as a proxy does: a refusal entered nobody, so
 * the form comes back under a new key; an answer lost, or a 5xx, keeps the key, so the same form sent again is the same
 * line, never a second. A page reloaded mints a new key.
 */
// Rule: PM-GA-012
// Rule: PM-GA-016
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function recordAttendance(_: AttendanceState, form: FormData): Promise<AttendanceState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "attendeePartyId", "channel"].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly)) return { refused: "Събранието не е посочено.", values, key: UUID.test(key) ? key : randomUUID() };
  if (!UUID.test(key)) return { refused: "Формата е изтекла — опитайте отново.", values, key: randomUUID() };
  if (!UUID.test(values.attendeePartyId)) return { refused: "Посочете идентификатора на лицето, което вписвате.", values, key };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly }, header: { "Idempotency-Key": key } },
      body: { attendeePartyId: values.attendeePartyId, channel: values.channel },
    }),
  );
  // no answer: the person may be entered — and a person is on the register once; the same form, sent again, carries the same key
  if (!answer?.data) {
    return answer
      ? { refused: undoneBy(answer, "впишете лицето в присъствения списък"), values, key: answer.response.status < 500 ? randomUUID() : key }
      : { refused: unknownOutcome("вписването"), values, key };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}`);
}

export type VerifyState = { refused?: string; how?: string };

/**
 * Recording that a remote participant was reliably identified, and how (Rule: PM-GA-016) — the api's act; from then
 * on the api counts their presence. Who may record it, and that nobody verifies their own identity, are the api's.
 */
// Rule: PM-GA-016
// Rule: PM-SEC-001
export async function verifyIdentity(_: VerifyState, form: FormData): Promise<VerifyState> {
  const entrance = String(form.get("entrance") ?? ""), assembly = String(form.get("assembly") ?? ""), line = String(form.get("attendance") ?? "");
  const how = String(form.get("how") ?? "").trim();
  if (!UUID.test(entrance) || !UUID.test(assembly) || !UUID.test(line)) return { refused: "Редът от списъка не е посочен.", how };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance/{attendanceId}/identity-verification", {
      params: { path: { entranceId: entrance, assemblyId: assembly, attendanceId: line } },
      body: { how },
    }),
  );
  if (!answer?.data) {
    return { refused: answer ? undoneBy(answer, "отбележите самоличността като проверена") : unknownOutcome("проверката на самоличността"), how };
  }
  redirect(`${await screen()}?entrance=${entrance}&assembly=${assembly}`);
}

export type VoteState = { refused?: string; values?: Record<string, string>; key?: string; unsettled?: boolean };

/**
 * Recording how an owner present at the sitting voted on an item, or correcting it (Rule: PM-VOTE-001, PM-VOTE-014,
 * PM-ORG-005) — the api's act. Whether this person runs the assembly (PM-SEC-001), whether the sitting is open and it
 * is its day, whether the owner is present, which units they vote for and with what weight, and whether the item is
 * closed are all the api's. A second vote for the same owner is a correction: it carries the why the form asks for,
 * and the api records it as a reversal — the web edits nothing. A refusal is shown in its words, the form kept.
 * Rule: PM-SYS-014 — the vote carries an Idempotency-Key minted once per form: a refusal recorded nothing, so the form
 * comes back under a new key; an answer lost keeps the key, so the same form sent again is the same vote, never a second.
 * A page reloaded mints a new key: a vote sent again from it is a new request, and a second first vote for the owner is
 * refused by the api as a correction with no why. With a script, the form keeps such a vote on the device under its key
 * (`unsettled`: a 5xx or no answer) and resends it through `resendVote` — `lib/voteQueue.ts` (WEB-55).
 */
// Rule: PM-VOTE-001
// Rule: PM-VOTE-014
// Rule: PM-ORG-005
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function castVote(_: VoteState, form: FormData): Promise<VoteState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "item", "ownerPartyId", "choice", "correction"].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly) || !UUID.test(values.item) || !UUID.test(key)) return { refused: "Точката от дневния ред не е посочена.", values, key: randomUUID() };
  if (!UUID.test(values.ownerPartyId)) return { refused: "Посочете идентификатора на собственика, чийто глас записвате.", values, key: randomUUID() };

  const answer = await postVote(values, key);
  if (!answer?.data) {
    // the vote may be recorded before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: undoneBy(answer, "запишете гласа"), values, key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "запишете гласа") : unknownOutcome("записването на гласа"), values, key, unsettled: true };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}`);
}

// Rule: PM-SYS-014
const postVote = (v: Record<string, string>, key: string) =>
  reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/votes", {
      params: { path: { entranceId: v.entrance, assemblyId: v.assembly, itemId: v.item }, header: { "Idempotency-Key": key } },
      body: { ownerPartyId: v.ownerPartyId, choice: v.choice, correction: v.correction || undefined },
    }),
  );

/**
 * A vote the device kept (Rule: PM-SYS-014), sent again under the key it was queued with — the same call as `castVote`,
 * answered as an outcome instead of a page: recorded (the api's 2xx, a replay included), refused in the api's words, or
 * unknown (a 5xx, no answer), which leaves it queued.
 */
// Rule: PM-SYS-014
export async function resendVote(vote: QueuedVote): Promise<Outcome> {
  const v = Object.fromEntries(["entrance", "assembly", "item", "ownerPartyId", "choice", "correction"].map((n) => [n, String(vote?.[n as keyof QueuedVote] ?? "").trim()]));
  if (![v.entrance, v.assembly, v.item, v.ownerPartyId, vote?.key].every((id) => UUID.test(String(id)))) return { kind: "refused", message: "Точката от дневния ред не е посочена." };
  const answer = await postVote(v, vote.key);
  const kind = outcomeOf(answer ? answer.response.status : null);
  return kind === "refused" && answer ? { kind, message: undoneBy(answer, "запишете гласа") } : kind === "recorded" ? { kind } : { kind: "unknown" };
}

export type CloseState = { refused?: string; values?: Record<string, string>; key?: string };

/**
 * Closing an item of the agenda and storing its decision (Rule: PM-VOTE-011, PM-VOTE-014, PM-VOTE-016, PM-SEC-001) —
 * the api's act, with no body: it tallies the votes in effect on ideal parts against the majority the item was bound
 * to, on its own denominator, and stores the decision PROVISIONAL. Whether this person runs the assembly, whether the
 * sitting is open and it is its day, and whether the item is already closed are all the api's. Rule: PM-SYS-014 — the
 * close carries an Idempotency-Key minted once per form: a refusal closed nothing, so the form comes back under a new key;
 * an answer lost, or a 5xx, keeps the key, so the same form sent again is the same close. The one thing asked
 * here is that the person confirms it: once closed, no vote on the item is taken. A refusal is shown in its words.
 * Rule: PM-FUND-006 — the decision may carry a fund spending mark, its ceiling typed in euros and sent as minor units;
 * with none the close sends no body. A mark the web cannot send is refused before the call, the key and form kept.
 * Rule: PM-DEBT-010 — it may carry a remission mark too: the units picked, each with a ceiling only where one was voted.
 * Rule: PM-GA-017 — `absenteeHeld` is sent only when the person answered that the sitting decided to hold absentee voting.
 */
// Rule: PM-VOTE-011
// Rule: PM-VOTE-014
// Rule: PM-VOTE-016
// Rule: PM-SEC-001
// Rule: PM-SYS-014
// Rule: PM-FUND-006
// Rule: PM-DEBT-010
// Rule: PM-GA-017
export async function closeItem(_: CloseState, form: FormData): Promise<CloseState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const remit = [...form.keys()].filter((n) => n.startsWith("remit"));
  const values = Object.fromEntries(["entrance", "assembly", "item", "spendingPurpose", "spendingCeiling", "absenteeHeld", ...remit].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly) || !UUID.test(values.item) || !UUID.test(key)) return { refused: "Точката от дневния ред не е посочена.", values, key: randomUUID() };
  if (form.get("final") !== "on") return { refused: "Потвърдете, че приключвате точката — след това по нея не се гласува.", values, key };
  const spending = spendingOf(values.spendingPurpose, values.spendingCeiling);
  if ("refused" in spending) return { refused: spending.refused, values, key };
  const remission = remissionMarkOf(remitRowsOf(text));
  if ("refused" in remission) return { refused: remission.refused, values, key };
  const marks = { ...(spending.mark && { spending: spending.mark }), ...(remission.mark && { remission: remission.mark }), ...(values.absenteeHeld === "yes" && { absenteeHeld: true }) };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly, itemId: values.item }, header: { "Idempotency-Key": key } },
      ...((spending.mark || remission.mark || values.absenteeHeld === "yes") && { body: marks }),
    }),
  );
  if (!answer?.data) {
    // the item may be closed before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: notHeld(answer) ?? undoneBy(answer, "приключите точката"), values, key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "приключите точката") : unknownOutcome("приключването на точката"), values, key };
  }
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}`);
}

export type BallotState = { refused?: string; entered?: boolean; values?: Record<string, string>; key?: string };

/**
 * Entering an absent owner's ballot on an item tagged for them, from their handwritten-signed declaration (Rule:
 * PM-GA-017, PM-GA-018, PM-SEC-001) — the api's act: the declaration's reference, the SHA-256 of its scan and the day
 * it was received. Whether this person runs the assembly, whether the item is tagged and closed, whether the day is in
 * the 7-day window, whether the owner was represented at the sitting or already has a ballot, and each unit's weight
 * are all the api's. The rows it entered are not shown: who reads ballots is open (#298) — the form says only that it
 * was entered. A refusal is shown in its words, the form kept.
 * Rule: PM-SYS-014 — the ballot carries an Idempotency-Key minted once per form, as the vote does: a refusal entered
 * nothing, so the form comes back under a new key; an answer lost keeps the key, so the same form sent again is the same
 * ballot, never a second. A page reloaded mints a new key.
 */
// Rule: PM-GA-017
// Rule: PM-GA-018
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function enterBallot(_: BallotState, form: FormData): Promise<BallotState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "item", "ownerPartyId", "choice", "documentRef", "documentSha256", "receivedOn"].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly) || !UUID.test(values.item) || !UUID.test(key)) return { refused: "Точката от дневния ред не е посочена.", values, key: randomUUID() };
  if (!UUID.test(values.ownerPartyId)) return { refused: "Посочете идентификатора на собственика, чиято бюлетина вписвате.", values, key };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly, itemId: values.item }, header: { "Idempotency-Key": key } },
      body: {
        ownerPartyId: values.ownerPartyId, choice: values.choice, signature: "HANDWRITTEN",   // a QES ballot goes through qesActions.ts (PM-GA-018)
        documentRef: values.documentRef, documentSha256: values.documentSha256.toLowerCase(), receivedOn: values.receivedOn,
      },
    }),
  );
  if (!answer?.data) {
    // the ballot may be entered before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: notHeld(answer) ?? undoneBy(answer, "впишете бюлетината"), values, key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "впишете бюлетината") : unknownOutcome("вписването на бюлетината"), values, key };
  }
  return { entered: true, key: randomUUID() };
}

export type MergeState = { refused?: string; key?: string };

/**
 * Merging the absent owners' ballots into an item's tally (Rule: PM-VOTE-013, PM-GA-017, PM-SEC-001) — the api's act,
 * with no body: it tallies the votes in effect and every ballot, and stores a decision superseding the provisional one.
 * Whether this person runs the assembly, whether the item is tagged and closed and whether day 7 is over are all the
 * api's. The one thing asked here is that the person confirms it: the merge is entered once. A refusal is shown in its
 * words.
 */
// Rule: PM-VOTE-013
// Rule: PM-GA-017
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function mergeBallots(_: MergeState, form: FormData): Promise<MergeState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entrance, assembly, item, key] = ["entrance", "assembly", "item", "key"].map(text);
  if (!UUID.test(entrance) || !UUID.test(assembly) || !UUID.test(item) || !UUID.test(key)) return { refused: "Точката от дневния ред не е посочена.", key: randomUUID() };
  if (form.get("final") !== "on") return { refused: "Потвърдете сливането — то се вписва веднъж и заменя предварителното решение.", key };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-merge", {
      params: { path: { entranceId: entrance, assemblyId: assembly, itemId: item }, header: { "Idempotency-Key": key } },
    }),
  );
  if (!answer?.data) {
    // the merge may be entered before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: notHeld(answer) ?? undoneBy(answer, "слеете неприсъствените бюлетини"), key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "слеете неприсъствените бюлетини") : unknownOutcome("сливането на бюлетините"), key };
  }
  redirect(`${await screen()}?entrance=${entrance}&assembly=${assembly}`);
}

export type ProtocolState = { refused?: string; values?: Record<string, string>; key?: string; posted?: Schemas["ProtocolPostingView"] };

/**
 * Entering the day the assembly's protocol was posted, and where (Rule: PM-GA-020, PM-GA-023, PM-SEC-001) — the api's
 * act: the posting is the notice that the minutes were drawn up, and the time to seek annulment of its decisions runs
 * from it. Whether this person runs the assembly, whether a sitting opened, whether the day is from the sitting's to
 * today and whether it is already entered are all the api's; so is the last day to seek annulment. Asked here: a day, a
 * place, and that the person confirms them: the posting is entered once. A refusal is shown in its words, the form
 * kept. The posting the api answers with goes back to the form, and the page reads it again from the api.
 */
// Rule: PM-GA-020
// Rule: PM-GA-023
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function postProtocol(_: ProtocolState, form: FormData): Promise<ProtocolState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "postedOn", "place"].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly) || !UUID.test(key)) return { refused: "Събранието не е посочено.", values, key: randomUUID() };
  const posting = postingOf({ postedOn: values.postedOn, place: values.place });
  if ("refused" in posting) return { refused: posting.refused, values, key };
  if (form.get("final") !== "on") return { refused: "Потвърдете деня и мястото — обявяването се вписва веднъж.", values, key };

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly }, header: { "Idempotency-Key": key } },
      body: posting,
    }),
  );
  if (!answer?.data) {
    // the posting may be entered before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: undoneBy(answer, "впишете обявяването на протокола"), values, key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "впишете обявяването на протокола") : unknownOutcome("вписването на обявяването"), values, key };
  }
  revalidatePath("/entrance/assembly");                                    // the posting and the decisions are read again
  return { posted: answer.data };
}

export type ProxyState = { refused?: string; values?: Record<string, string>; key?: string };

/**
 * A proxy appointed for the assembly, or recorded from a written authorisation (Rule: PM-GA-009, PM-GA-010, PM-GA-011,
 * PM-SEC-001) — the api's act, asked with the signed-in person's bearer. With no principal named the signed-in person appoints
 * their own; naming one records the document handed over, and the SHA-256 of the file attached goes with it (the file itself
 * is not kept by this call). Who may, whether the agent is who the kind says, whether the form suffices and how many one person
 * may represent are the api's; a refusal is shown in its words, the fields kept — the file is chosen again.
 * Rule: PM-SYS-014 — the proxy carries an Idempotency-Key minted once per form, as a vote does: a refusal registered
 * nothing, so the form comes back under a new key; an answer lost, or a 5xx, keeps the key, so the same form sent again is
 * the same proxy, never a second. A page reloaded mints a new key.
 */
// Rule: PM-GA-009
// Rule: PM-GA-010
// Rule: PM-GA-011
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function appointProxy(_: ProxyState, form: FormData): Promise<ProxyState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "agentKind", "agentPartyId", "form", "scope", "items", "principalPartyId", "barRegistration"].map((n) => [n, text(n)]));
  const key = text("key");
  if (!UUID.test(values.entrance) || !UUID.test(values.assembly)) return { refused: "Събранието не е посочено.", values, key: UUID.test(key) ? key : randomUUID() };
  if (!UUID.test(key)) return { refused: "Формата е изтекла — опитайте отново.", values, key: randomUUID() };
  const body = proxyOf({ agentKind: values.agentKind, agent: values.agentPartyId, form: values.form, scope: values.scope, items: values.items, principal: values.principalPartyId, bar: values.barRegistration });
  if ("refused" in body) return { refused: body.refused, values, key };
  const document = form.get("authorisation");
  const authorisationHash = document instanceof File && document.size > 0 ? createHash("sha256").update(Buffer.from(await document.arrayBuffer())).digest("hex") : undefined;

  const answer = await reach(() =>
    api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies", {
      params: { path: { entranceId: values.entrance, assemblyId: values.assembly }, header: { "Idempotency-Key": key } },
      body: { ...body, ...(authorisationHash && { authorisationHash }) },
    }),
  );
  // no answer: the proxy may be registered — and a principal has one per assembly; the same form, sent again, carries the same key
  if (!answer) return { refused: unknownOutcome("вписването на пълномощното"), values, key };
  if (!answer.data) return { refused: proxyRefused(answer), values, key: answer.response.status < 500 ? randomUUID() : key };
  redirect(`${await screen()}?entrance=${values.entrance}&assembly=${values.assembly}`);
}

export type ExpulsionState = { refused?: string; values?: Record<string, string>; key?: string };

/**
 * One step of a passed expulsion's execution (Rule: PM-DEBT-005, PM-SEC-001) — the api's act: the written warning under
 * чл. 45 ал. 2 ЗС with its stored document, or the court filing with that warning attached. Whether the decision is a
 * passed expulsion, whether this person runs its assembly, the order and the days are all the api's; a 409 on the order
 * is said in plain words, the form kept. The filing is not sent while no warning is on record.
 */
// Rule: PM-DEBT-005
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function recordExpulsionStep(_: ExpulsionState, form: FormData): Promise<ExpulsionState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "decision", "step", "givenOn", "document", "filedOn", "court", "caseReference"].map((n) => [n, text(n)]));
  const key = text("key");
  const { entrance, assembly, decision, step } = values;
  if (![entrance, assembly, decision, key].every((v) => UUID.test(v))) return { refused: "Решението не е посочено.", values, key: randomUUID() };
  const path = { entranceId: entrance, decisionId: decision };
  const header = { "Idempotency-Key": key };
  let answer;
  if (step === "warning") {
    const body = warningOf({ givenOn: values.givenOn, document: values.document });
    if ("refused" in body) return { ...body, values, key };
    answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion/warning", { params: { path, header }, body }));
  } else {
    const body = filingOf({ filedOn: values.filedOn, court: values.court, caseReference: values.caseReference }, form.get("warned") === "on");
    if ("refused" in body) return { ...body, values, key };
    answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion/filing", { params: { path, header }, body }));
  }
  const act = step === "warning" ? "впишете писменото предупреждение" : "впишете исковата молба";
  if (!answer?.data) {
    // entered before its answer was lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: expulsionRefused(refused(answer), act), values, key: randomUUID() }
      : { refused: answer ? expulsionRefused(refused(answer), act) : unknownOutcome(step === "warning" ? "вписването на предупреждението" : "вписването на исковата молба"), values, key };
  }
  redirect(`${await screen()}?entrance=${entrance}&assembly=${assembly}`);
}

export type NoticeSendState = { refused?: string; values?: Record<string, string>; key?: string; sent?: boolean };

/**
 * Recording that a posted notice was also sent electronically (WEB-102) — beside its posting act, never instead of it:
 * the assembly's notice or protocol, or a paper decision's protocol ([decision] given). Whether the notice is posted,
 * whether the send is not before it, who may record it and how many recipients at least are all the api's; a refusal
 * is shown in its words, the form kept. Rule: PM-SYS-014 — one Idempotency-Key per form: kept when the answer is lost
 * or a 5xx, renewed after a refusal and after a send recorded.
 */
// Rule: PM-PMC-018
// Rule: PM-SYS-007
// Rule: PM-SEC-001
// Rule: PM-SYS-014
export async function recordNoticeSend(_: NoticeSendState, form: FormData): Promise<NoticeSendState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const values = Object.fromEntries(["entrance", "assembly", "decision", "notice", "channel", "sentAt", "recipientCount"].map((n) => [n, text(n)]));
  const key = text("key");
  const paper = UUID.test(values.decision);
  if (!UUID.test(values.entrance) || !(paper || UUID.test(values.assembly)) || !UUID.test(key)) return { refused: "Поканата не е посочена.", values, key: randomUUID() };
  const send = sendOf({ notice: values.notice, channel: values.channel, sentAt: values.sentAt, recipientCount: values.recipientCount });
  if ("refused" in send) return { refused: send.refused, values, key };

  const header = { "Idempotency-Key": key };
  const answer = await reach(() => paper
    ? api.POST("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/notice-sends", {
        params: { path: { entranceId: values.entrance, paperDecisionId: values.decision }, header }, body: send,
      })
    : api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-sends", {
        params: { path: { entranceId: values.entrance, assemblyId: values.assembly }, header }, body: send,
      }));
  if (!answer?.data) {
    // the send may be recorded before its answer is lost, or behind a 5xx: the same form, sent again, carries the same key
    return answer && answer.response.status < 500
      ? { refused: undoneBy(answer, "впишете изпращането"), values, key: randomUUID() }
      : { refused: answer ? undoneBy(answer, "впишете изпращането") : unknownOutcome("вписването на изпращането"), values, key };
  }
  revalidatePath(paper ? "/entrance/paper-decisions" : "/entrance/assembly");   // the history is read again
  return { sent: true, key: randomUUID() };
}

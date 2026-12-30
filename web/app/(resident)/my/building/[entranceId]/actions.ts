"use server";

import { randomUUID } from "node:crypto";
import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { ANSWER_COOKIE, ANSWER_SECONDS, convenedSaid, encodeSaid, myProxy, petitionHref, type Said } from "@/lib/myParticipation";
import { conveningOf, conveningRefused, openRefused, petitionIdOf, signingRefused, subjectOf } from "@/lib/petition";
import { proxyRefused } from "@/lib/proxy";
import { unknownOutcome } from "@/lib/refusal";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/** The answer to the page it was asked on, in a cookie gone within the minute, and the page loaded afresh: a reload does not act twice. */
async function answer(said: Said, to: string = said.page): Promise<never> {
  const m = signInMode();
  const secure = m.kind === "signIn" && m.signIn.webUrl.startsWith("https://");
  (await cookies()).set(ANSWER_COOKIE, encodeSaid(said), { httpOnly: true, secure, sameSite: "lax", path: "/my/building", maxAge: ANSWER_SECONDS });
  redirect(to);
}

/**
 * Rule: PM-GA-003 — the signed-in owner opens a petition to convene, and signs it by opening; whether they are an owner
 * is the API's, a refusal said in its words on the entrance's page. Opened, its page shows how it stands.
 */
// Rule: PM-GA-003, PM-SYS-015
export async function openPetition(form: FormData): Promise<void> {
  const entranceId = text(form, "entrance");
  if (!UUID.test(entranceId)) redirect("/my");
  const page = `/my/building/${entranceId}`;
  const body = subjectOf(text(form, "subject"));
  if ("refused" in body) return answer({ page, refused: body.refused });
  const r = await api.POST("/api/assembly/entrances/{entranceId}/petitions", { params: { path: { entranceId } }, body }).catch(() => null);
  // no answer: the petition may be open — sent again it would be opened twice
  if (!r) return answer({ page, refused: unknownOutcome("откриването на петицията") });
  if (!r.data) return answer({ page, refused: openRefused(r) });
  const to = petitionHref(entranceId, r.data.id)!;
  return answer({ page: to, done: "Петицията е открита и подписана от вас." }, to);
}

/** Rule: PM-GA-003 — the signed-in owner signs, for themself, once: the API's rule, a refusal in its words. */
// Rule: PM-GA-003, PM-SYS-015
export async function signPetition(form: FormData): Promise<void> {
  const [entranceId, petitionId] = [text(form, "entrance"), petitionIdOf(text(form, "petition"))];
  if (!UUID.test(entranceId) || !petitionId) redirect("/my");
  const page = petitionHref(entranceId, petitionId)!;
  const r = await api.POST("/api/assembly/entrances/{entranceId}/petitions/{petitionId}/signatures", { params: { path: { entranceId, petitionId } } }).catch(() => null);
  if (!r) return answer({ page, refused: unknownOutcome("подписването") });
  return answer(r.data ? { page, done: "Подписахте петицията." } : { page, refused: signingRefused(r) });
}

/**
 * Rule: PM-GA-003 — a signatory convenes on their unlocked petition: how the demand went unmet, the day it was served,
 * where and when. The term, the signature and the threshold are judged by the API, a refusal said in its words.
 */
// Rule: PM-GA-003, PM-SYS-015
export async function conveneOnPetition(form: FormData): Promise<void> {
  const [entranceId, petitionId] = [text(form, "entrance"), petitionIdOf(text(form, "petition"))];
  if (!UUID.test(entranceId) || !petitionId) redirect("/my");
  const page = petitionHref(entranceId, petitionId)!;
  const body = conveningOf({ demandUnmet: text(form, "demandUnmet"), demandServedOn: text(form, "demandServedOn"), mode: text(form, "mode"),
    place: text(form, "place"), scheduledAt: text(form, "scheduledAt"), urgent: form.get("urgent") === "on", urgencyReason: text(form, "urgencyReason") });
  if ("refused" in body) return answer({ page, refused: body.refused });
  const r = await api.POST("/api/assembly/entrances/{entranceId}/petitions/{petitionId}/assembly", { params: { path: { entranceId, petitionId } }, body }).catch(() => null);
  // no answer: the assembly may be convened — and it is convened once
  if (!r) return answer({ page, refused: unknownOutcome("свикването") });
  return answer(r.data ? { page, done: convenedSaid(r.data) } : { page, refused: conveningRefused(r) });
}

/**
 * Rule: PM-GA-009 — the resident appoints their own proxy for an assembly, signed in as its principal. Sent under the
 * key the page minted, so the same form sent again registers nothing more. Who may be the agent, the form, and how many
 * one person may represent are the API's — its refusal in its words, the limit it names among them.
 */
// Rule: PM-GA-009, PM-SYS-015
export async function appointMyProxy(form: FormData): Promise<void> {
  const [entranceId, assemblyId, key] = [text(form, "entrance"), text(form, "assembly"), text(form, "key")];
  if (!UUID.test(entranceId) || !UUID.test(assemblyId)) redirect("/my");
  const page = `/my/building/${entranceId}/assembly/${assemblyId}`;
  const body = myProxy({ agentKind: text(form, "agentKind"), agent: text(form, "agent"), form: text(form, "form"), scope: text(form, "scope"), items: text(form, "items"), bar: text(form, "bar") });
  if ("refused" in body) return answer({ page, refused: body.refused });
  const r = await api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies", {
    params: { path: { entranceId, assemblyId }, header: { "Idempotency-Key": UUID.test(key) ? key : randomUUID() } },
    body,
  }).catch(() => null);
  // no answer: the proxy may be registered — the page shows the outcome unknown, and a fresh form
  if (!r) return answer({ page, refused: unknownOutcome("вписването на пълномощното") });
  return answer(r.data ? { page, done: "Пълномощното е вписано." } : { page, refused: proxyRefused(r) });
}

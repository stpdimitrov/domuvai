"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { ANSWER_SECONDS, encodeSaid, type Said } from "@/lib/myParticipation";
import { ANSWER_COOKIE, myProtocolHref } from "@/lib/myProtocol";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * The signed-in person signs the protocol for themself (WEB-152): no signer and no capacity is sent. The API's answer
 * rides back in a short-lived cookie (no client script, PM-SYS-015), and a reload does not sign again.
 */
// Rule: PM-DOC-003, PM-SYS-015
export async function signProtocol(form: FormData): Promise<void> {
  const [entranceId, documentId] = [text(form, "entrance"), text(form, "document")];
  const page = myProtocolHref(entranceId, documentId);
  if (!page) redirect("/my");
  const r = await api.POST("/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}/signatures", { params: { path: { entranceId, documentId } } }).catch(() => null);
  const said: Said = !r ? { page, refused: unknownOutcome("подписването на протокола") }
    : r.data ? { page, done: "Подписахте протокола." }
    : { page, refused: undoneBy(r, "подпишете протокола") };
  const m = signInMode();
  const secure = m.kind === "signIn" && m.signIn.webUrl.startsWith("https://");
  (await cookies()).set(ANSWER_COOKIE, encodeSaid(said), { httpOnly: true, secure, sameSite: "lax", path: "/my/protocols", maxAge: ANSWER_SECONDS });
  redirect(page);
}

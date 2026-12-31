"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { filingRefused } from "@/lib/declaration";
import { ANSWER_COOKIE, ANSWER_SECONDS, encodeAnswer, ownDeclaration, type Answer } from "@/lib/myDeclaration";
import { unknownOutcome } from "@/lib/refusal";

const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * A resident files their own declaration (WEB-110). Rule: PM-BOOK-009, PM-BOOK-003 — the signed-in person files for
 * the unit, for themself: no declarant is sent, so the API takes the sign-in as the declarant and decides whether they
 * hold the unit; a refusal comes back in its words. Rule: PM-BOOK-004 — no date and no template go with it: the system
 * dates it and files it on the template in force. The entrance is the one the API listed the unit under, looked up
 * again here — never a field of the form. The answer rides back to the page in a short-lived cookie (no client
 * script, PM-SYS-015), and the page is loaded afresh, so a reload does not file twice.
 */
// Rule: PM-BOOK-009, PM-BOOK-003, PM-BOOK-004, PM-SYS-015
export async function fileMine(form: FormData): Promise<void> {
  const unit = text(form, "unit");
  const page = `/my/declaration/${encodeURIComponent(unit)}`;
  const answer = await say(unit, form);
  const m = signInMode();
  const secure = m.kind === "signIn" && m.signIn.webUrl.startsWith("https://");
  (await cookies()).set(ANSWER_COOKIE, encodeAnswer(answer), { httpOnly: true, secure, sameSite: "lax", path: "/my/declaration", maxAge: ANSWER_SECONDS });
  redirect(page);
}

async function say(unit: string, form: FormData): Promise<Answer> {
  const body = ownDeclaration(unit, text(form, "kind"));
  if ("refused" in body) return { unit, refused: body.refused };
  const mine = await api.GET("/api/registry/me/units", {}).catch(() => null);
  const row = mine?.data?.find((r) => r.unitId === body.unitId && (r.titleRole === "OWN" || r.titleRole === "USR"));
  if (!row) return { unit, refused: "Обектът не е сред вашите — декларацията не е подадена." };
  const r = await api
    .POST("/api/registry/entrances/{entranceId}/book/declarations", { params: { path: { entranceId: row.entranceId } }, body })
    .catch(() => null);
  // no answer: the declaration may be filed — sent again it would be filed twice
  if (!r) return { unit, refused: unknownOutcome("подаването на декларацията") };
  return r.data
    ? { unit, filed: { id: r.data.id, filedOn: r.data.filedOn, templateVersion: r.data.templateVersion, state: r.data.state } }
    : { unit, refused: filingRefused(r) };
}

"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { BAD_AMOUNT, centsOf, encodePayment, outcomeUnknown, PAYMENT_COOKIE, PAYMENT_SECONDS, type PaymentAnswer } from "@/lib/myPayment";
import { refused, undone, unknownOutcome } from "@/lib/refusal";

const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * A resident starts a test payment (WEB-174). Rule: PM-SEC-001, PM-SEC-002 — who may is the API's to decide; the entrance
 * is the one the API lists the unit under, looked up here, never a field of the form. Rule: PM-FUND-004 — only the amount
 * is sent; the destination is the API's. The Idempotency-Key is the one the form was rendered with, so a double submit
 * initiates once. The page is loaded afresh with the answer in a short-lived cookie (no client script, PM-SYS-015).
 */
// Rule: PM-SEC-001, PM-SEC-002, PM-FUND-004, PM-FEE-016
export async function payMine(form: FormData): Promise<void> {
  const unit = text(form, "unit");
  const answer = await say(unit, text(form, "key"), text(form, "amount"));
  const m = signInMode();
  const secure = m.kind === "signIn" && m.signIn.webUrl.startsWith("https://");
  (await cookies()).set(PAYMENT_COOKIE, encodePayment(answer), { httpOnly: true, secure, sameSite: "lax", path: "/my/statement", maxAge: PAYMENT_SECONDS });
  redirect(`/my/statement/${encodeURIComponent(unit)}`);
}

async function say(unit: string, key: string, amount: string): Promise<PaymentAnswer> {
  const amountMinor = centsOf(amount);
  if (amountMinor === null) return { unit, refused: BAD_AMOUNT };
  const mine = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (!mine?.data) return { unit, refused: "Обектите ви не са налични — нищо не е изпратено. Опитайте отново по-късно.", key, amount };
  const row = mine.data.find((r) => r.unitId === unit);
  if (!row) return { unit, refused: "Обектът не е сред вашите — нищо не е изпратено." };
  const r = await api
    .POST("/api/rail/entrances/{entranceId}/units/{unitId}/payment-intents", {
      params: { path: { entranceId: row.entranceId, unitId: unit }, header: { "Idempotency-Key": key } },
      body: { amountMinor },
    })
    .catch(() => null);
  if (r?.data) return { unit, initiated: r.data };
  if (!r || outcomeUnknown(r.response.status)) return { unit, refused: unknownOutcome("заявяването на плащането"), key, amount };
  return { unit, refused: undone(refused(r), "платите за този обект") };
}

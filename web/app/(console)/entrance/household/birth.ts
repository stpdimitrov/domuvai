"use server";

import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { birthMonthOf } from "@/lib/lastScreens";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * A resident's month of birth entered in the book (WEB-150). Rule: PM-FEE-005 — only the month is sent; who counts for a
 * charge is the API's. Rule: PM-BOOK-005, PM-SEC-001 — who may enter the book is the API's, its refusal in its words.
 */
// Rule: PM-FEE-005, PM-BOOK-005, PM-SEC-001
export async function born(_: FormState, form: FormData): Promise<FormState> {
  const input = { entrance: text(form, "entrance"), unit: text(form, "unit"), resident: text(form, "resident"), bornIn: text(form, "bornIn") };
  const [entranceId, unitId, memberId] = [input.entrance, input.unit, input.resident];
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  if (!UUID.test(unitId)) return { input, refused: "Изберете обект." };
  if (!UUID.test(memberId)) return { input, refused: "Номерът на живущия не е във вида, в който го дава системата при вписването." };
  const body = birthMonthOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/registry/entrances/{entranceId}/units/{unitId}/household/{memberId}/birth-month",
    { params: { path: { entranceId, unitId, memberId } }, body }));
  if (!answer) return { input, refused: unknownOutcome("записването на месеца на раждане") };
  return answer.data ? { said: "Месецът на раждане е вписан в книгата." } : { input, refused: undoneBy(answer, "вписвате месец на раждане") };
}

"use server";

import { revalidatePath } from "next/cache";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { agreementOf, agreementRefused, ROWS, tierOf, tierRefused } from "@/lib/firmContract";
import { unknownOutcome } from "@/lib/refusal";

/** What a form here holds after a submission: the API's refusal in its words, the form as typed, or what the API did. */
export type FirmState = { refused?: string; values?: Record<string, string>; done?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const fields = (form: FormData, names: string[]) =>
  Object.fromEntries(names.map((n) => [n, typeof form.get(n) === "string" ? (form.get(n) as string).trim() : ""]));
const PAGE = "/entrance/firm-contract";
const ROW_FIELDS = Array.from({ length: ROWS }, (_, i) => ["service", "kind", "class", "target", "amount", "unit"].map((n) => n + i)).flat();

/** Rule: PM-SEC-006 — the firm's data role and agreement, recorded on the firm's mandate; who may is the API's. */
// Rule: PM-SEC-006
export async function recordAgreement(_: FirmState, form: FormData): Promise<FirmState> {
  const values = fields(form, ["entrance", "mandate", "role", "document"]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = agreementOf({ mandate: values.mandate, role: values.role, document: values.document });
  if ("refused" in typed) return { values, refused: typed.refused };
  const { mandateId, ...body } = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/data-agreement", {
    params: { path: { entranceId: values.entrance, mandateId } }, body,
  }));
  // no answer: the record may be stored — look before sending again
  if (!answer) return { values, refused: unknownOutcome("вписването на договора") };
  if (!answer.data) return { values, refused: agreementRefused(answer) };
  revalidatePath(PAGE);
  return { done: "Договорът за личните данни е вписан." };
}

/** Rule: PM-PMC-012 — the service tier the firm's mandate names, in force from a day; a change is a new tier from a later day. */
// Rule: PM-PMC-012
export async function recordTier(_: FirmState, form: FormData): Promise<FirmState> {
  const values = fields(form, ["entrance", "mandate", "from", "tier", ...ROW_FIELDS]);
  if (!UUID.test(values.entrance)) return { values, refused: "Входът не е посочен." };
  const typed = tierOf(values);
  if ("refused" in typed) return { values, refused: typed.refused };
  const { mandateId, ...body } = typed;
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/mandates/{mandateId}/service-tiers", {
    params: { path: { entranceId: values.entrance, mandateId } }, body,
  }));
  if (!answer) return { values, refused: unknownOutcome("вписването на нивото на обслужване") };
  if (!answer.data) return { values, refused: tierRefused(answer) };
  revalidatePath(PAGE);
  return { done: `Нивото „${answer.data.tier}“ е вписано.` };
}

"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { invoiceOf, issueRefused } from "@/lib/firmInvoices";
import { unansweredBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

/**
 * Rule: PM-PMC-009 — issues an invoice in the series of the firm that manages the chosen entrance. The firm is read from
 * the entrance's mandate, never taken from the form. The Idempotency-Key is the page's: a refusal stored nothing, and a
 * retry after a lost answer with the same key returns the invoice already issued.
 */
// Rule: PM-PMC-009
export async function issueInvoice(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const body = invoiceOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const contract = await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/firm-contract", { params: { path: { entranceId: body.entranceId } } }));
  if (!contract?.data) return { input, refused: unansweredBy(contract, "договора с фирмата") };
  const firmId = contract.data.partyId;
  if (!firmId) return { input, refused: "Входът няма действащ договор с фирмата — фактура не е издадена." };
  const answer = await reach(() => api.POST("/api/money/firms/{firmId}/invoices", {
    params: { path: { firmId }, header: { "Idempotency-Key": input.key ?? "" } }, body,
  }));
  if (!answer?.data) return { input, refused: answer ? issueRefused(answer) : unknownOutcome("издаването на фактурата") };
  redirect(`/invoices?done=${answer.data.number}`);
}

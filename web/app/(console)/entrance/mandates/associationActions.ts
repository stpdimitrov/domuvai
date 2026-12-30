"use server";

import { redirect } from "next/navigation";
import type { FormState } from "@/app/(console)/ActForm";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { declarationOf } from "@/lib/associationActivity";
import { reach } from "@/lib/console";
import { foundingStepOf } from "@/lib/obligations";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { citedDocument } from "../documents";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const fields = (form: FormData, names: string[]) => Object.fromEntries(names.map((n) => [n, String(form.get(n) ?? "").trim()]));

/**
 * A step of the association's filing with its evidence (WEB-148). Rule: PM-GOV-012 — the order of the steps, the days they
 * may fall on and who may record them are the API's; its refusal is shown in its words, the form kept.
 */
// Rule: PM-GOV-012
export async function fileStep(_: FormState, form: FormData): Promise<FormState> {
  const input = fields(form, ["entrance", "step", "happenedOn", "document"]);
  if (!UUID.test(input.entrance)) return { input, refused: "Входът не е посочен." };
  const cited = await citedDocument(input.entrance, input, form, { kind: "FILING" }, "/entrance/mandates");
  if ("refused" in cited) return { input, refused: cited.refused };
  input.document = cited.id;
  const answer = await reach(() => api.POST("/api/compliance/entrances/{entranceId}/founding-filings", { params: { path: { entranceId: input.entrance } }, body: foundingStepOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "запишете стъпката") : unknownOutcome("записването на стъпката") };
  redirect(`/entrance/mandates?entrance=${input.entrance}&filed=1`);
}

/** The agreement's document, drawn by the API from the stored agreement (WEB-148), in Bulgarian. */
// Rule: PM-GOV-013, PM-SYS-003
export async function generateAgreement(_: FormState, form: FormData): Promise<FormState> {
  const input = fields(form, ["entrance"]);
  if (!UUID.test(input.entrance)) return { input, refused: "Входът не е посочен." };
  const answer = await reach(() => api.POST("/api/identity/entrances/{entranceId}/association/document", { params: { path: { entranceId: input.entrance } }, body: {} }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "съставите документа") : unknownOutcome("съставянето на документа") };
  redirect(`/entrance/mandates?entrance=${input.entrance}&document=${answer.data.documentId}&stored=${answer.data.stored ? 1 : 0}`);
}

/**
 * The board's answer for an ended year (WEB-161). Rule: PM-REG-012 — whether the year has ended, whether it is answered
 * already and who may answer are the API's; its 400 (a second answer too) or 403 is shown in its words, the form kept.
 */
// Rule: PM-REG-012
export async function declareActivity(_: FormState, form: FormData): Promise<FormState> {
  const input = fields(form, ["entrance", "year", "answer", "document"]);
  if (!UUID.test(input.entrance)) return { input, refused: "Входът не е посочен." };
  const year = declarationOf(input);   // before any file is stored
  if ("refused" in year) return { input, refused: year.refused };
  const cited = await citedDocument(input.entrance, input, form, { kind: "FILING" }, "/entrance/mandates");
  if ("refused" in cited) return { input, refused: cited.refused };
  input.document = cited.id;
  const body = declarationOf(input) as components["schemas"]["DeclareActivity"];   // the year was accepted above
  const answer = await reach(() => api.POST("/api/compliance/entrances/{entranceId}/association-activity", { params: { path: { entranceId: input.entrance } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "запишете отговора") : unknownOutcome("записването на отговора") };
  redirect(`/entrance/mandates?entrance=${input.entrance}&declared=${answer.data.year}`);
}
